import org.gradle.internal.os.OperatingSystem
import org.jetbrains.intellij.platform.gradle.tasks.RunIdeTask
import java.net.URI

plugins {
    kotlin("jvm")
    id("org.jetbrains.intellij.platform") version "2.11.0"
}

group = "org.giraffemail.xcode"
version = "0.1.14"

kotlin {
    jvmToolchain(21)
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    implementation(project(":"))
    intellijPlatform {
        val localIdePath = providers.gradleProperty("localIdePath").orNull
        if (!localIdePath.isNullOrBlank()) {
            local(localIdePath)
        } else {
            intellijIdeaCommunity("2024.2.1")
        }
    }
    testImplementation("junit:junit:4.13.2")
}

intellijPlatform {
    pluginConfiguration {
        id = "org.giraffemail.xcode.proof"
        name = "Proof Language (xcode)"
        version = project.version.toString()
        description = """
            Language support for xcode's .proof tactic proof language:
            syntax highlighting and inline Lean 4 goal state annotations transpiled back into .proof syntax.
        """.trimIndent()
        ideaVersion {
            sinceBuild = "242"
            untilBuild = provider { null }
        }
    }
}

// --- Optional cached Lean 4 toolchain download task for local dev / runIde ---

val leanVersionProvider = providers.gradleProperty("leanVersion").orElse("4.36.0")

fun cachedLeanInstallDir(version: String): File =
    File(gradle.gradleUserHomeDir, "xcode-lean/lean-$version")

fun cachedLeanExecutable(version: String): File {
    val os = OperatingSystem.current()
    val exeName = if (os.isWindows) "lean.exe" else "lean"
    return File(cachedLeanInstallDir(version), "bin/$exeName")
}

val downloadLean = tasks.register("downloadLean") {
    group = "lean"
    description = "Downloads and caches an official Lean 4 toolchain in GRADLE_USER_HOME/xcode-lean for runIde and tests."

    doLast {
        val version = leanVersionProvider.get()
        val installDir = cachedLeanInstallDir(version)
        val leanExe = cachedLeanExecutable(version)
        if (leanExe.exists()) {
            logger.lifecycle("Lean $version already cached at ${leanExe.absolutePath}")
            return@doLast
        }

        val os = OperatingSystem.current()
        val arch = System.getProperty("os.arch").lowercase()
        val archiveName = when {
            os.isWindows -> "lean-$version-windows.zip"
            os.isMacOsX && (arch.contains("aarch64") || arch.contains("arm64")) -> "lean-$version-darwin_aarch64.tar.zst"
            os.isMacOsX -> "lean-$version-darwin.tar.zst"
            os.isLinux && (arch.contains("aarch64") || arch.contains("arm64")) -> "lean-$version-linux_aarch64.tar.zst"
            os.isLinux -> "lean-$version-linux.tar.zst"
            else -> throw GradleException("Unsupported OS/arch for automatic Lean download: $os / $arch")
        }

        val url = "https://github.com/leanprover/lean4/releases/download/v$version/$archiveName"
        val cacheRoot = File(gradle.gradleUserHomeDir, "xcode-lean")
        cacheRoot.mkdirs()
        val archiveFile = File(cacheRoot, archiveName)

        if (!archiveFile.exists()) {
            logger.lifecycle("Downloading Lean $version from $url ...")
            val tempFile = File(cacheRoot, "$archiveName.part")
            URI(url).toURL().openStream().use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (!tempFile.renameTo(archiveFile)) {
                tempFile.copyTo(archiveFile, overwrite = true)
                tempFile.delete()
            }
        }

        val stagingDir = File(cacheRoot, "staging-$version")
        stagingDir.deleteRecursively()
        stagingDir.mkdirs()

        logger.lifecycle("Extracting $archiveName ...")
        if (archiveName.endsWith(".zip")) {
            copy {
                from(zipTree(archiveFile))
                into(stagingDir)
            }
        } else {
            val exitCode = ProcessBuilder(
                "tar", "--zstd", "-xf", archiveFile.absolutePath, "-C", stagingDir.absolutePath
            ).inheritIO().start().waitFor()
            if (exitCode != 0) {
                throw GradleException("tar exited with code $exitCode while extracting $archiveName")
            }
        }

        // Release archives wrap files in a single top-level folder (e.g. lean-4.36.0-windows/).
        val unpackedRoot = stagingDir.listFiles()?.singleOrNull { it.isDirectory } ?: stagingDir
        installDir.deleteRecursively()
        if (!unpackedRoot.renameTo(installDir)) {
            unpackedRoot.copyRecursively(installDir, overwrite = true)
        }
        stagingDir.deleteRecursively()

        if (!leanExe.exists()) {
            throw GradleException("Lean archive extracted, but ${leanExe.absolutePath} was not found.")
        }
        logger.lifecycle("Lean $version ready at ${leanExe.absolutePath}")
    }
}

tasks.withType<RunIdeTask>().configureEach {
    doFirst {
        val leanExe = cachedLeanExecutable(leanVersionProvider.get())
        if (leanExe.exists()) {
            jvmArgs("-Dxcode.lean.path=${leanExe.absolutePath}")
        }
    }
}

tasks.test {
    doFirst {
        val leanExe = cachedLeanExecutable(leanVersionProvider.get())
        if (leanExe.exists()) {
            systemProperty("xcode.lean.path", leanExe.absolutePath)
        }
    }
}
