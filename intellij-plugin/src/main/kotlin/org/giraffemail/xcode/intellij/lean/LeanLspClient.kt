package org.giraffemail.xcode.intellij.lean

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

data class LeanDiagnostic(
    val line: Int,
    val startCharacter: Int,
    val endCharacter: Int,
    val severity: Int, // 1 = Error, 2 = Warning, 3 = Info, 4 = Hint
    val message: String
)

/**
 * Minimal Lean 4 LSP client supporting `initialize`, `didOpen`/`didChange`,
 * `$/lean/fileProgress`, `$/lean/plainGoal`, and `textDocument/publishDiagnostics`.
 */
class LeanLspClient private constructor(
    private val process: Process?,
    private val transport: JsonRpcTransport,
    private val rootUri: String
) : Closeable {

    private val documentVersions = ConcurrentHashMap<String, Int>()
    private val diagnosticsByUri = ConcurrentHashMap<String, List<LeanDiagnostic>>()
    private val progressWaiters = ConcurrentHashMap<String, CompletableFuture<Unit>>()
    private val initialized = CompletableFuture<Unit>()

    init {
        // Handshake is initiated via start() so constructor stays side-effect free.
    }

    private fun startHandshake() {
        val initParams = JsonObject().apply {
            addProperty("processId", ProcessHandle.current().pid())
            addProperty("rootUri", rootUri)
            add("capabilities", JsonObject().apply {
                add("textDocument", JsonObject().apply {
                    add("publishDiagnostics", JsonObject())
                    add("hover", JsonObject().apply {
                        add("contentFormat", JsonArray().apply {
                            add("markdown")
                            add("plaintext")
                        })
                    })
                })
            })
        }
        transport.sendRequest("initialize", initParams)
            .orTimeout(30, TimeUnit.SECONDS)
            .whenComplete { _, err ->
                if (err != null) {
                    initialized.completeExceptionally(err)
                } else {
                    transport.sendNotification("initialized", JsonObject())
                    initialized.complete(Unit)
                }
            }
    }

    fun isAlive(): Boolean = !transport.isClosed() && (process == null || process.isAlive)

    fun awaitInitialized(timeoutSeconds: Long = 30) {
        initialized.get(timeoutSeconds, TimeUnit.SECONDS)
    }

    /**
     * Synchronizes [leanCode] to the Lean server and waits for Lean to finish
     * elaborating the file (via `$/lean/fileProgress`, bounded by [waitMs]).
     */
    fun syncDocument(uri: String, leanCode: String, waitMs: Long = 120_000) {
        awaitInitialized()
        val key = normalizeUri(uri)
        val readyFuture = CompletableFuture<Unit>()
        progressWaiters[key] = readyFuture

        val previousVersion = documentVersions[key]
        if (previousVersion == null) {
            documentVersions[key] = 1
            val params = JsonObject().apply {
                add("textDocument", JsonObject().apply {
                    addProperty("uri", uri)
                    addProperty("languageId", "lean4")
                    addProperty("version", 1)
                    addProperty("text", leanCode)
                })
            }
            transport.sendNotification("textDocument/didOpen", params)
        } else {
            val nextVersion = previousVersion + 1
            documentVersions[key] = nextVersion
            val params = JsonObject().apply {
                add("textDocument", JsonObject().apply {
                    addProperty("uri", uri)
                    addProperty("version", nextVersion)
                })
                add("contentChanges", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("text", leanCode)
                    })
                })
            }
            transport.sendNotification("textDocument/didChange", params)
        }

        try {
            readyFuture.get(waitMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            // Proceed to query even if the server didn't emit $/lean/fileProgress
        } finally {
            progressWaiters.remove(key, readyFuture)
        }
    }

    /**
     * Queries Lean 4's custom `$/lean/plainGoal` method at 0-indexed ([line], [character]).
     *
     * Returns:
     * - `null` if Lean reports no tactic goal at this position
     * - `emptyList()` if Lean reports all goals are accomplished
     * - a non-empty list of Lean plain-goal strings otherwise
     */
    fun queryPlainGoal(uri: String, line: Int, character: Int, timeoutMs: Long = 15_000): List<String>? {
        awaitInitialized()
        val params = JsonObject().apply {
            add("textDocument", JsonObject().apply {
                addProperty("uri", uri)
            })
            add("position", JsonObject().apply {
                addProperty("line", line)
                addProperty("character", character)
            })
        }
        val response = transport.sendRequest("$/lean/plainGoal", params)
            .get(timeoutMs, TimeUnit.MILLISECONDS)
            ?: return null

        if (!response.isJsonObject) return null
        val goalsEl = response.asJsonObject.get("goals") ?: return null
        if (!goalsEl.isJsonArray) return null
        return goalsEl.asJsonArray.mapNotNull { el ->
            if (el.isJsonPrimitive) el.asString else null
        }
    }

    /**
     * Queries standard LSP `textDocument/hover` at 0-indexed ([line], [character])
     * and returns the raw Markdown / plaintext hover string, or `null` if none.
     */
    fun queryHover(uri: String, line: Int, character: Int, timeoutMs: Long = 3_000): String? {
        awaitInitialized()
        val params = JsonObject().apply {
            add("textDocument", JsonObject().apply {
                addProperty("uri", uri)
            })
            add("position", JsonObject().apply {
                addProperty("line", line)
                addProperty("character", character)
            })
        }
        val response = transport.sendRequest("textDocument/hover", params)
            .get(timeoutMs, TimeUnit.MILLISECONDS)
            ?: return null
        if (!response.isJsonObject) return null
        val contents = response.asJsonObject.get("contents") ?: return null
        return extractHoverText(contents)?.takeIf { it.isNotBlank() }
    }

    private fun extractHoverText(contents: JsonElement): String? {
        return when {
            contents.isJsonPrimitive -> contents.asString
            contents.isJsonObject -> {
                val obj = contents.asJsonObject
                val value = obj.get("value")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
                val language = obj.get("language")?.takeIf { it.isJsonPrimitive }?.asString
                if (language != null) "```$language\n$value\n```" else value
            }
            contents.isJsonArray -> {
                contents.asJsonArray.mapNotNull { extractHoverText(it) }
                    .joinToString("\n\n")
                    .ifBlank { null }
            }
            else -> null
        }
    }

    fun getDiagnostics(uri: String): List<LeanDiagnostic> = diagnosticsByUri[normalizeUri(uri)].orEmpty()

    internal fun normalizeUri(uri: String): String =
        uri.replaceFirst(Regex("^file:/(?!//)"), "file:///")
            .replace("%3A", ":", ignoreCase = true)
            .replace(Regex("^file:///([A-Za-z]):")) { match ->
                "file:///${match.groupValues[1].lowercase()}:"
            }

    private fun handleNotification(method: String, params: JsonElement?) {
        if (params == null || !params.isJsonObject) return
        val obj = params.asJsonObject
        when (method) {
            "$/lean/fileProgress" -> {
                val uri = obj.getAsJsonObject("textDocument")?.get("uri")?.asString ?: return
                val processing = obj.getAsJsonArray("processing")
                if (processing == null || processing.size() == 0) {
                    progressWaiters[normalizeUri(uri)]?.complete(Unit)
                }
            }
            "textDocument/publishDiagnostics" -> {
                val uri = obj.get("uri")?.asString ?: return
                val diags = obj.getAsJsonArray("diagnostics")?.mapNotNull { el ->
                    parseDiagnostic(el)
                }.orEmpty()
                diagnosticsByUri[normalizeUri(uri)] = diags
            }
        }
    }

    private fun parseDiagnostic(el: JsonElement): LeanDiagnostic? {
        if (!el.isJsonObject) return null
        val obj = el.asJsonObject
        val range = obj.getAsJsonObject("range") ?: return null
        val start = range.getAsJsonObject("start") ?: return null
        val end = range.getAsJsonObject("end") ?: start
        val message = obj.get("message")?.asString ?: return null
        return LeanDiagnostic(
            line = start.get("line")?.asInt ?: 0,
            startCharacter = start.get("character")?.asInt ?: 0,
            endCharacter = end.get("character")?.asInt ?: 0,
            severity = obj.get("severity")?.asInt ?: 1,
            message = message
        )
    }

    override fun close() {
        try {
            if (!transport.isClosed()) {
                transport.sendNotification("exit", null)
            }
        } catch (_: Exception) {
            // Best effort
        }
        transport.close()
        process?.destroyForcibly()
    }

    companion object {
        fun fileToLspUri(file: File): String = file.toPath().toAbsolutePath().normalize().toUri().toString()

        fun startProcess(serverCommand: LeanServerCommand): LeanLspClient {
            val pb = ProcessBuilder(serverCommand.command)
                .directory(serverCommand.workingDir)
            val process = pb.start()
            // Drain stderr asynchronously so the child process never deadlocks on a full stderr pipe.
            Thread({
                try {
                    process.errorStream.bufferedReader().useLines { lines ->
                        lines.forEach { _ -> }
                    }
                } catch (_: Exception) {}
            }, "xcode-lean-stderr-drain").apply {
                isDaemon = true
                start()
            }
            val rootUri = fileToLspUri(serverCommand.workingDir)
            return create(process, process.inputStream, process.outputStream, rootUri)
        }

        fun fromStreams(
            inputStream: InputStream,
            outputStream: OutputStream,
            rootUri: String = fileToLspUri(File(System.getProperty("user.home")))
        ): LeanLspClient = create(null, inputStream, outputStream, rootUri)

        private fun create(
            process: Process?,
            inputStream: InputStream,
            outputStream: OutputStream,
            rootUri: String
        ): LeanLspClient {
            lateinit var client: LeanLspClient
            val transport = JsonRpcTransport(
                inputStream = inputStream,
                outputStream = outputStream,
                onNotification = { method, params -> client.handleNotification(method, params) }
            )
            client = LeanLspClient(process, transport, rootUri)
            client.startHandshake()
            return client
        }
    }
}
