package org.giraffemail.xcode.intellij.lean

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.giraffemail.xcode.proofparser.ProofGoalFormatter
import org.giraffemail.xcode.proofparser.ProofToLeanBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream

class JsonRpcAndLspClientTest {

    /**
     * Simulates a Lean 4 LSP server over in-memory pipes, including multi-byte
     * UTF-8 payloads (`⊢`, `∀`, `ℕ`, `ℝ`), `$/lean/fileProgress`,
     * `textDocument/publishDiagnostics`, and `$/lean/plainGoal`.
     */
    @Test
    fun `LeanLspClient round-trips Unicode goals and transpiles them back into Proof syntax`() {
        val clientToServerIn = PipedInputStream(64 * 1024)
        val clientToServerOut = PipedOutputStream(clientToServerIn)
        val serverToClientIn = PipedInputStream(64 * 1024)
        val serverToClientOut = PipedOutputStream(serverToClientIn)

        val proof = """
            proof AddRightCongr(
                a: Nat,
                b: Nat,
                h: Proof[a == b]
            ): Proof[forall (c: Nat) { a + c == b + c }] {
                take c: Nat
                goal.rewrite(h)
                goal.simplify()
            }
        """.trimIndent()

        val mapped = ProofToLeanBridge.transpile(proof, preamble = ProofToLeanBridge.CORE_LEAN_PREAMBLE)

        // Spin up a mock Lean LSP server on a daemon thread
        val serverThread = Thread({
            val reader = BufferedInputStream(clientToServerIn)
            while (true) {
                val msg = readLspMessage(reader) ?: break
                val method = msg.get("method")?.asString
                val id = msg.get("id")?.asInt

                when (method) {
                    "initialize" -> {
                        val resp = JsonObject().apply {
                            addProperty("jsonrpc", "2.0")
                            addProperty("id", id)
                            add("result", JsonObject().apply {
                                add("capabilities", JsonObject())
                            })
                        }
                        writeLspMessage(serverToClientOut, resp)
                    }
                    "textDocument/didOpen", "textDocument/didChange" -> {
                        val uri = msg.getAsJsonObject("params")
                            .getAsJsonObject("textDocument")
                            .get("uri").asString
                        // Send a diagnostic on the rewrite line to test reverse line mapping
                        val diagNotif = JsonObject().apply {
                            addProperty("jsonrpc", "2.0")
                            addProperty("method", "textDocument/publishDiagnostics")
                            add("params", JsonObject().apply {
                                addProperty("uri", uri)
                                add("diagnostics", JsonArray().apply {
                                    add(JsonObject().apply {
                                        add("range", JsonObject().apply {
                                            add("start", JsonObject().apply {
                                                addProperty("line", mapped.lineMappings[2].leanEndLine)
                                                addProperty("character", 2)
                                            })
                                            add("end", JsonObject().apply {
                                                addProperty("line", mapped.lineMappings[2].leanEndLine)
                                                addProperty("character", 12)
                                            })
                                        })
                                        addProperty("severity", 3)
                                        addProperty("message", "sample info diagnostic")
                                    })
                                })
                            })
                        }
                        writeLspMessage(serverToClientOut, diagNotif)

                        // Signal $/lean/fileProgress complete (empty processing array)
                        val progressNotif = JsonObject().apply {
                            addProperty("jsonrpc", "2.0")
                            addProperty("method", "$/lean/fileProgress")
                            add("params", JsonObject().apply {
                                add("textDocument", JsonObject().apply {
                                    addProperty("uri", uri)
                                    addProperty("version", 1)
                                })
                                add("processing", JsonArray())
                            })
                        }
                        writeLspMessage(serverToClientOut, progressNotif)
                    }
                    "$/lean/plainGoal" -> {
                        val line = msg.getAsJsonObject("params")
                            .getAsJsonObject("position")
                            .get("line").asInt
                        val goals = when (line) {
                            mapped.lineMappings[0].leanEndLine -> listOf("a b : ℕ\nh : a = b\n⊢ ∀ (c : ℕ), a + c = b + c")
                            mapped.lineMappings[1].leanEndLine -> listOf("a b c : ℕ\nh : a = b\n⊢ a + c = b + c")
                            mapped.lineMappings[2].leanEndLine -> listOf("a b c : ℕ\nh : a = b\n⊢ b + c = b + c")
                            mapped.lineMappings[3].leanEndLine -> emptyList()
                            else -> emptyList()
                        }
                        val resp = JsonObject().apply {
                            addProperty("jsonrpc", "2.0")
                            addProperty("id", id)
                            add("result", JsonObject().apply {
                                add("goals", JsonArray().apply { goals.forEach(::add) })
                            })
                        }
                        writeLspMessage(serverToClientOut, resp)
                    }
                    "exit" -> break
                }
            }
        }, "mock-lean-lsp").apply {
            isDaemon = true
            start()
        }

        LeanLspClient.fromStreams(serverToClientIn, clientToServerOut).use { client ->
            val uri = "file:///tmp/AddRightCongr.proof.lean"
            client.syncDocument(uri, mapped.leanCode)

            val formattedByProofLine = mapped.lineMappings.associate { mapping ->
                val goals = client.queryPlainGoal(uri, mapping.leanEndLine, mapping.leanEndColumn)
                assertNotNull(goals)
                mapping.proofLine to ProofGoalFormatter.formatGoals(goals!!)
            }

            assertEquals("⊢ forall (c: Nat) { a + c == b + c }", formattedByProofLine[4]?.inlineText)
            assertEquals("⊢ a + c == b + c", formattedByProofLine[5]?.inlineText)
            assertEquals("⊢ b + c == b + c", formattedByProofLine[6]?.inlineText)
            assertEquals("✓ goals accomplished", formattedByProofLine[7]?.inlineText)
            assertTrue(formattedByProofLine.values.all { it.transpiledToProof })

            val diags = client.getDiagnostics(uri)
            assertEquals(1, diags.size)
            assertEquals(6, mapped.leanLineToProofLine(diags[0].line))
            assertEquals("sample info diagnostic", diags[0].message)
        }

        serverThread.join(2_000)
    }

    @Test
    fun `fileToLspUri emits RFC 8089 file triple-slash URI`() {
        val uri = LeanLspClient.fileToLspUri(java.io.File("samples/proof/OneOverNLimZero.proof.lean"))
        assertTrue("Expected file:/// URI, got: $uri", uri.startsWith("file:///"))
    }

    @Test
    fun `LeanLspClient matches Windows URI casing and slash variants for fileProgress and diagnostics`() {
        val clientToServerIn = PipedInputStream(64 * 1024)
        val clientToServerOut = PipedOutputStream(clientToServerIn)
        val serverToClientIn = PipedInputStream(64 * 1024)
        val serverToClientOut = PipedOutputStream(serverToClientIn)

        val serverThread = Thread({
            val reader = BufferedInputStream(clientToServerIn)
            while (true) {
                val msg = readLspMessage(reader) ?: break
                val method = msg.get("method")?.asString
                val id = msg.get("id")?.asInt
                when (method) {
                    "initialize" -> {
                        val resp = JsonObject().apply {
                            addProperty("jsonrpc", "2.0")
                            addProperty("id", id)
                            add("result", JsonObject().apply { add("capabilities", JsonObject()) })
                        }
                        writeLspMessage(serverToClientOut, resp)
                    }
                    "textDocument/didOpen" -> {
                        // Simulate Windows LSP returning lowercase drive letter / single-slash file URI
                        val returnedUri = "file:/c%3A/Users/test/mathlib/.xcode-virtual/sample.lean"
                        val diagNotif = JsonObject().apply {
                            addProperty("jsonrpc", "2.0")
                            addProperty("method", "textDocument/publishDiagnostics")
                            add("params", JsonObject().apply {
                                addProperty("uri", returnedUri)
                                add("diagnostics", JsonArray().apply {
                                    add(JsonObject().apply {
                                        add("range", JsonObject().apply {
                                            add("start", JsonObject().apply {
                                                addProperty("line", 0)
                                                addProperty("character", 0)
                                            })
                                            add("end", JsonObject().apply {
                                                addProperty("line", 0)
                                                addProperty("character", 5)
                                            })
                                        })
                                        addProperty("severity", 1)
                                        addProperty("message", "matched across URI variants")
                                    })
                                })
                            })
                        }
                        writeLspMessage(serverToClientOut, diagNotif)

                        val progressNotif = JsonObject().apply {
                            addProperty("jsonrpc", "2.0")
                            addProperty("method", "$/lean/fileProgress")
                            add("params", JsonObject().apply {
                                add("textDocument", JsonObject().apply {
                                    addProperty("uri", returnedUri)
                                    addProperty("version", 1)
                                })
                                add("processing", JsonArray())
                            })
                        }
                        writeLspMessage(serverToClientOut, progressNotif)
                    }
                    "exit" -> break
                }
            }
        }, "mock-lean-uri-lsp").apply {
            isDaemon = true
            start()
        }

        LeanLspClient.fromStreams(serverToClientIn, clientToServerOut).use { client ->
            val sentUri = "file:///C:/Users/test/mathlib/.xcode-virtual/sample.lean"
            client.syncDocument(sentUri, "theorem t : True := trivial", waitMs = 5_000)
            val diags = client.getDiagnostics(sentUri)
            assertEquals(1, diags.size)
            assertEquals("matched across URI variants", diags[0].message)
        }

        serverThread.join(2_000)
    }

    @Test
    fun `LeanLspClient queries textDocument hover and extracts markdown content`() {
        val clientToServerIn = PipedInputStream(64 * 1024)
        val clientToServerOut = PipedOutputStream(clientToServerIn)
        val serverToClientIn = PipedInputStream(64 * 1024)
        val serverToClientOut = PipedOutputStream(serverToClientIn)

        val serverThread = Thread({
            val reader = BufferedInputStream(clientToServerIn)
            while (true) {
                val msg = readLspMessage(reader) ?: break
                val method = msg.get("method")?.asString
                val id = msg.get("id")?.asInt
                when (method) {
                    "initialize" -> {
                        val resp = JsonObject().apply {
                            addProperty("jsonrpc", "2.0")
                            addProperty("id", id)
                            add("result", JsonObject().apply { add("capabilities", JsonObject()) })
                        }
                        writeLspMessage(serverToClientOut, resp)
                    }
                    "textDocument/hover" -> {
                        val resp = JsonObject().apply {
                            addProperty("jsonrpc", "2.0")
                            addProperty("id", id)
                            add("result", JsonObject().apply {
                                add("contents", JsonObject().apply {
                                    addProperty("kind", "markdown")
                                    addProperty("value", "```lean\nsomeK : ℕ := allN + 4\n```")
                                })
                            })
                        }
                        writeLspMessage(serverToClientOut, resp)
                    }
                    "exit" -> break
                }
            }
        }, "mock-lean-hover-lsp").apply {
            isDaemon = true
            start()
        }

        LeanLspClient.fromStreams(serverToClientIn, clientToServerOut).use { client ->
            val markdown = client.queryHover("file:///tmp/Exercise03.proof.lean", line = 4, character = 6)
            assertEquals("```lean\nsomeK : ℕ := allN + 4\n```", markdown)
            val html = org.giraffemail.xcode.proofparser.ProofHoverFormatter.formatAsHtml(markdown!!)
            assertEquals("<pre><code>someK: Nat = allN + 4</code></pre>", html)
        }

        serverThread.join(2_000)
    }

    private fun writeLspMessage(out: OutputStream, obj: JsonObject) {
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        out.write("Content-Length: ${bytes.size}\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun readLspMessage(input: InputStream): JsonObject? {
        var contentLength: Int? = null
        while (true) {
            val sb = StringBuilder()
            var sawAny = false
            while (true) {
                val b = input.read()
                if (b == -1) return null
                sawAny = true
                if (b == '\n'.code) {
                    if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.setLength(sb.length - 1)
                    break
                }
                sb.append(b.toChar())
            }
            if (!sawAny) return null
            val line = sb.toString()
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = line.substringAfter(':').trim().toInt()
            }
        }
        val length = contentLength ?: return null
        val payload = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(payload, offset, length - offset)
            if (read == -1) return null
            offset += read
        }
        return JsonParser.parseString(String(payload, Charsets.UTF_8)).asJsonObject
    }
}
