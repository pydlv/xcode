package org.giraffemail.xcode.intellij.lean

import java.io.File

data class LeanServerCommand(
    val command: List<String>,
    val workingDir: File,
    val isLakeProject: Boolean,
    val displayPath: String
)

/**
 * Discovers a Lean 4 language server command (`lake serve` or `lean --server`)
 * using the following priority order:
 * 1. Explicit custom path from plugin settings
 * 2. System property `xcode.lean.path` (set automatically by Gradle `runIde` / `test`)
 * 3. Cached Gradle download under `~/.gradle/xcode-lean/lean-<version>/bin/lean[.exe]`
 * 4. `lake serve` from `~/.elan/bin` or `PATH` when inside a Lake workspace
 * 5. `lean --server` from `~/.elan/bin` or `PATH`
 */
object LeanToolchainLocator {

    private val isWindows: Boolean =
        System.getProperty("os.name", "").lowercase().contains("win")

    fun findLakeProjectRoot(startDir: File?): File? {
        var dir = startDir
        while (dir != null) {
            if (File(dir, "lakefile.lean").isFile || File(dir, "lakefile.toml").isFile) {
                return dir
            }
            dir = dir.parentFile
        }
        return null
    }

    fun locate(
        projectBaseDir: File?,
        fileDir: File?,
        customExecutablePath: String = "",
        configuredLakeWorkspacePath: String = ""
    ): LeanServerCommand? {
        val configuredLakeRoot = configuredLakeWorkspacePath
            .takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?.takeIf { it.isDirectory }
            ?.let { findLakeProjectRoot(it) ?: it }
        val lakeRoot = configuredLakeRoot ?: findLakeProjectRoot(fileDir) ?: findLakeProjectRoot(projectBaseDir)
        val workingDir = lakeRoot ?: fileDir ?: projectBaseDir ?: File(System.getProperty("user.home"))

        // 1. Explicit plugin setting
        if (customExecutablePath.isNotBlank()) {
            val file = File(customExecutablePath)
            if (file.isFile) {
                return buildCommand(file, workingDir, lakeRoot != null)
            }
        }

        // 2. Inside a configured or discovered Lake workspace: prefer `lake serve`
        if (lakeRoot != null) {
            val lakeExe = findOnElanOrPath("lake") ?: findSiblingLakeForCachedLean()
            if (lakeExe != null) {
                return LeanServerCommand(
                    command = listOf(lakeExe.absolutePath, "serve"),
                    workingDir = lakeRoot,
                    isLakeProject = true,
                    displayPath = lakeExe.absolutePath
                )
            }
        }

        // 3. System property (set by Gradle when cached Lean exists)
        val sysProp = System.getProperty("xcode.lean.path")?.trim().orEmpty()
        if (sysProp.isNotEmpty()) {
            val file = File(sysProp)
            if (file.isFile) {
                return buildCommand(file, workingDir, lakeRoot != null)
            }
        }

        // 4. Cached Gradle download in ~/.gradle/xcode-lean
        findCachedGradleLean()?.let { cachedExe ->
            return buildCommand(cachedExe, workingDir, lakeRoot != null)
        }

        // 5. Standalone `lean --server` from ~/.elan/bin or PATH
        findOnElanOrPath("lean")?.let { leanExe ->
            return LeanServerCommand(
                command = listOf(leanExe.absolutePath, "--server"),
                workingDir = workingDir,
                isLakeProject = lakeRoot != null,
                displayPath = leanExe.absolutePath
            )
        }

        return null
    }

    private fun findSiblingLakeForCachedLean(): File? {
        val lakeExeName = if (isWindows) "lake.exe" else "lake"
        val sysProp = System.getProperty("xcode.lean.path")?.trim().orEmpty()
        if (sysProp.isNotEmpty()) {
            val sibling = File(File(sysProp).parentFile, lakeExeName)
            if (sibling.isFile) return sibling
        }
        val cachedLean = findCachedGradleLean() ?: return null
        val sibling = File(cachedLean.parentFile, lakeExeName)
        return sibling.takeIf { it.isFile }
    }

    private fun buildCommand(exe: File, workingDir: File, isLakeProject: Boolean): LeanServerCommand {
        val baseName = exe.nameWithoutExtension.lowercase()
        val args = if (baseName == "lake") listOf(exe.absolutePath, "serve") else listOf(exe.absolutePath, "--server")
        return LeanServerCommand(
            command = args,
            workingDir = workingDir,
            isLakeProject = isLakeProject || baseName == "lake",
            displayPath = exe.absolutePath
        )
    }

    private fun findCachedGradleLean(): File? {
        val gradleHome = System.getenv("GRADLE_USER_HOME")
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?: File(System.getProperty("user.home"), ".gradle")
        val cacheRoot = File(gradleHome, "xcode-lean")
        if (!cacheRoot.isDirectory) return null

        val exeName = if (isWindows) "lean.exe" else "lean"
        return cacheRoot.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("lean-") }
            ?.sortedByDescending { it.name }
            ?.map { File(it, "bin/$exeName") }
            ?.firstOrNull { it.isFile }
    }

    private fun findOnElanOrPath(toolName: String): File? {
        val exeNames = if (isWindows) listOf("$toolName.exe", "$toolName.cmd", toolName) else listOf(toolName)

        // Check ~/.elan/bin first
        val elanBin = File(System.getProperty("user.home"), ".elan/bin")
        for (name in exeNames) {
            val candidate = File(elanBin, name)
            if (candidate.isFile) return candidate
        }

        // Check PATH
        val pathEnv = System.getenv("PATH") ?: return null
        for (dirStr in pathEnv.split(File.pathSeparatorChar)) {
            if (dirStr.isBlank()) continue
            val dir = File(dirStr)
            for (name in exeNames) {
                val candidate = File(dir, name)
                if (candidate.isFile) return candidate
            }
        }
        return null
    }
}
