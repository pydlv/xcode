package org.giraffemail.xcode.intellij.lean

import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight LSP JSON-RPC 2.0 transport with UTF-8 byte-exact `Content-Length`
 * framing over an arbitrary `InputStream` / `OutputStream` pair (e.g. stdio of
 * `lean --server` or `lake serve`).
 */
class JsonRpcTransport(
    inputStream: InputStream,
    private val outputStream: OutputStream,
    private val onNotification: (method: String, params: JsonElement?) -> Unit = { _, _ -> },
    private val onTransportClosed: (Throwable?) -> Unit = {}
) : Closeable {

    private val input = BufferedInputStream(inputStream)
    private val writeLock = Any()
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableFuture<JsonElement?>>()
    private val closed = AtomicBoolean(false)

    private val readerThread = Thread({ readLoop() }, "xcode-lean-lsp-reader").apply {
        isDaemon = true
        start()
    }

    fun isClosed(): Boolean = closed.get()

    fun sendRequest(method: String, params: JsonElement?): CompletableFuture<JsonElement?> {
        if (closed.get()) {
            return CompletableFuture.failedFuture(IllegalStateException("JSON-RPC transport is closed"))
        }
        val id = nextId.getAndIncrement()
        val future = CompletableFuture<JsonElement?>()
        pending[id] = future

        val message = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", id)
            addProperty("method", method)
            if (params != null) {
                add("params", params)
            }
        }
        try {
            writeMessage(message)
        } catch (e: Exception) {
            pending.remove(id)
            future.completeExceptionally(e)
        }
        return future
    }

    fun sendNotification(method: String, params: JsonElement?) {
        if (closed.get()) return
        val message = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("method", method)
            if (params != null) {
                add("params", params)
            }
        }
        writeMessage(message)
    }

    private fun writeMessage(message: JsonObject) {
        val bodyBytes = message.toString().toByteArray(Charsets.UTF_8)
        val headerBytes = "Content-Length: ${bodyBytes.size}\r\n\r\n".toByteArray(Charsets.US_ASCII)
        synchronized(writeLock) {
            outputStream.write(headerBytes)
            outputStream.write(bodyBytes)
            outputStream.flush()
        }
    }

    private fun readLoop() {
        var failure: Throwable? = null
        try {
            while (!closed.get()) {
                val contentLength = readContentLength() ?: break
                val payload = readExactBytes(contentLength)
                val jsonText = String(payload, Charsets.UTF_8)
                val element = JsonParser.parseString(jsonText)
                if (element.isJsonObject) {
                    handleIncoming(element.asJsonObject)
                }
            }
        } catch (t: Throwable) {
            if (!closed.get()) {
                failure = t
            }
        } finally {
            closeInternal(failure)
        }
    }

    private fun handleIncoming(obj: JsonObject) {
        val hasId = obj.has("id") && !obj.get("id").isJsonNull
        val hasMethod = obj.has("method") && obj.get("method").isJsonPrimitive

        when {
            // Response to our request
            hasId && !hasMethod -> {
                val id = obj.get("id").asInt
                val future = pending.remove(id) ?: return
                if (obj.has("error") && !obj.get("error").isJsonNull) {
                    future.completeExceptionally(RuntimeException("LSP error: ${obj.get("error")}"))
                } else {
                    val result = obj.get("result")
                    future.complete(if (result == null || result.isJsonNull) null else result)
                }
            }
            // Server-to-client request: reply politely with null so server never blocks
            hasId && hasMethod -> {
                val response = JsonObject().apply {
                    addProperty("jsonrpc", "2.0")
                    add("id", obj.get("id"))
                    add("result", JsonNull.INSTANCE)
                }
                try {
                    writeMessage(response)
                } catch (_: Exception) {
                    // Best effort
                }
            }
            // Notification
            hasMethod -> {
                val method = obj.get("method").asString
                val params = obj.get("params")
                try {
                    onNotification(method, params)
                } catch (_: Throwable) {
                    // Keep reader loop alive even if notification callback throws
                }
            }
        }
    }

    private fun readContentLength(): Int? {
        var contentLength: Int? = null
        while (true) {
            val line = readAsciiLine() ?: return null
            if (line.isEmpty()) {
                return contentLength
            }
            val colon = line.indexOf(':')
            if (colon > 0) {
                val name = line.substring(0, colon).trim()
                if (name.equals("Content-Length", ignoreCase = true)) {
                    contentLength = line.substring(colon + 1).trim().toIntOrNull()
                }
            }
        }
    }

    private fun readAsciiLine(): String? {
        val sb = StringBuilder()
        var sawAny = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (sawAny) sb.toString() else null
            }
            sawAny = true
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') {
                    sb.setLength(sb.length - 1)
                }
                return sb.toString()
            }
            sb.append(b.toChar())
        }
    }

    private fun readExactBytes(length: Int): ByteArray {
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read == -1) {
                throw EOFException("Unexpected EOF while reading JSON-RPC payload ($offset/$length bytes)")
            }
            offset += read
        }
        return buffer
    }

    override fun close() {
        closeInternal(null)
    }

    private fun closeInternal(failure: Throwable?) {
        if (!closed.compareAndSet(false, true)) return
        val error = failure ?: IllegalStateException("JSON-RPC transport closed")
        pending.values.forEach { it.completeExceptionally(error) }
        pending.clear()
        try {
            input.close()
        } catch (_: Exception) {}
        try {
            outputStream.close()
        } catch (_: Exception) {}
        onTransportClosed(failure)
    }
}
