package org.giraffemail.xcode.cli

import java.io.File

actual object FileOperations {
    actual fun readFileContent(path: String): String = File(path).readText(Charsets.UTF_8)

    actual fun writeFileContent(path: String, content: String) {
        val file = File(path)
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
    }

    actual fun fileExists(path: String): Boolean = File(path).exists()
}
