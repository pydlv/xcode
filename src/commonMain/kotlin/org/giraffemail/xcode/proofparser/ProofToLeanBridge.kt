package org.giraffemail.xcode.proofparser

import org.antlr.v4.kotlinruntime.BaseErrorListener
import org.antlr.v4.kotlinruntime.CharStreams
import org.antlr.v4.kotlinruntime.CommonTokenStream
import org.antlr.v4.kotlinruntime.RecognitionException
import org.antlr.v4.kotlinruntime.Recognizer
import org.antlr.v4.kotlinruntime.tree.TerminalNode
import org.giraffemail.xcode.ast.ProofNode
import org.giraffemail.xcode.generated.ProofLexer
import org.giraffemail.xcode.generated.ProofParser as AntlrProofParser
import org.giraffemail.xcode.leanparser.LeanGenerator
import org.giraffemail.xcode.leanparser.LeanParser

/**
 * Maps a 0-indexed line in a `.proof` file to the corresponding 0-indexed line
 * range in the generated `.lean` document.
 */
data class ProofLineMapping(
    val proofLine: Int,
    val leanStartLine: Int,
    val leanEndLine: Int,
    val leanEndColumn: Int,
    val isHeader: Boolean = false
)

/**
 * Structured syntax error with 0-indexed line and column coordinates for IDE diagnostics.
 */
class ProofSyntaxException(
    val line: Int,
    val column: Int,
    val reason: String,
    cause: Throwable? = null
) : Exception("Proof syntax error at ${line + 1}:$column: $reason", cause)

/**
 * Result of transpiling a `.proof` file into Lean 4 along with line mappings
 * for LSP goal queries (`$/lean/plainGoal`) and diagnostic reverse-mapping.
 */
data class MappedLeanResult(
    val leanCode: String,
    val lineMappings: List<ProofLineMapping>,
    val headerProofLine: Int,
    val preambleLineCount: Int,
    val extraDiagnosticMappings: List<Pair<IntRange, Int>> = emptyList()
) {
    /**
     * Maps a 0-indexed line in the generated Lean document back to the closest
     * 0-indexed line in the `.proof` source file.
     */
    fun leanLineToProofLine(leanLine: Int): Int {
        val exact = lineMappings.firstOrNull { leanLine in it.leanStartLine..it.leanEndLine }
        if (exact != null) return exact.proofLine
        val extra = extraDiagnosticMappings.firstOrNull { leanLine in it.first }
        if (extra != null) return extra.second
        return headerProofLine
    }
}

/**
 * Formatted goal state ready for inline display in the `.proof` editor.
 */
data class FormattedGoal(
    val inlineText: String,
    val rawLeanGoals: List<String>,
    val transpiledToProof: Boolean,
    val accomplished: Boolean
)

/**
 * Bridges `.proof` source text and generated Lean 4 text with 0-indexed line
 * mappings so IDE integrations can query Lean's `$/lean/plainGoal` at each
 * proof step and map diagnostics back to `.proof` lines.
 */
object ProofToLeanBridge {

    /**
     * Minimal compatibility preamble for standalone core Lean 4 (when running
     * `lean --server` outside a Mathlib Lake project). Maps Unicode `ℕ`/`ℤ`
     * emitted by [LeanGenerator] to core Lean's `Nat`/`Int`.
     */
    const val CORE_LEAN_PREAMBLE = "abbrev ℕ := Nat\nabbrev ℤ := Int"

    /**
     * Parses [proofCode] and generates the corresponding Lean 4 theorem with
     * line mappings for the proof header (`{` -> `:= by`) and every statement
     * in the proof body.
     *
     * Throws [ProofSyntaxException] if [proofCode] has a syntax error.
     */
    fun transpile(proofCode: String, preamble: String = ""): MappedLeanResult {
        val lexer = ProofLexer(CharStreams.fromString(proofCode))
        val tokens = CommonTokenStream(lexer)
        val parser = AntlrProofParser(tokens).apply {
            removeErrorListeners()
            addErrorListener(object : BaseErrorListener() {
                override fun syntaxError(
                    recognizer: Recognizer<*, *>,
                    offendingSymbol: Any?,
                    line: Int,
                    charPositionInLine: Int,
                    msg: String,
                    e: RecognitionException?
                ) {
                    throw ProofSyntaxException(
                        line = (line - 1).coerceAtLeast(0),
                        column = charPositionInLine.coerceAtLeast(0),
                        reason = msg,
                        cause = e
                    )
                }
            })
        }

        val programCtx = parser.program()
        val astBuilder = ProofAstBuilder()
        val importDecls = programCtx.importDecl().mapNotNull { impCtx ->
            val node = astBuilder.visitImportDecl(impCtx) as? org.giraffemail.xcode.ast.ImportNode
                ?: return@mapNotNull null
            val proofLine = (impCtx.start?.line?.minus(1) ?: 0).coerceAtLeast(0)
            node to proofLine
        }
        val defDecls = programCtx.defDecl().mapNotNull { defCtx ->
            val node = astBuilder.visitDefDecl(defCtx) as? org.giraffemail.xcode.ast.DefNode
                ?: return@mapNotNull null
            val proofLine = (defCtx.start?.line?.minus(1) ?: 0).coerceAtLeast(0)
            node to proofLine
        }

        val proofDefCtx = programCtx.proofDef()
        val proofNode = astBuilder.visitProofDef(proofDefCtx) as? ProofNode
            ?: throw ProofSyntaxException(0, 0, "Invalid proof definition")

        // Find the 0-indexed line of `{` opening the proof body; fall back to start line.
        val openBraceLine = (0 until proofDefCtx.childCount)
            .mapNotNull { proofDefCtx.getChild(it) as? TerminalNode }
            .firstOrNull { it.text == "{" }
            ?.symbol?.line?.minus(1)
            ?: (proofDefCtx.start?.line?.minus(1) ?: 0)

        val statementProofLines = proofDefCtx.proofStatement().map { stmtCtx ->
            val endLine = stmtCtx.stop?.line ?: stmtCtx.start?.line ?: (openBraceLine + 1)
            (endLine - 1).coerceAtLeast(0)
        }

        val leanGenerator = LeanGenerator()
        val leanLines = mutableListOf<String>()
        val diagnosticLineMap = mutableListOf<Pair<IntRange, Int>>()

        // 1. Imports must always appear at the very top of a Lean 4 file.
        if (importDecls.isNotEmpty()) {
            importDecls.forEach { (impNode, proofLine) ->
                val startLean = leanLines.size
                leanLines.add(leanGenerator.generateWithNativeMetadata(impNode).code)
                diagnosticLineMap.add((startLean..startLean) to proofLine)
            }
            leanLines.add("")
        }

        // 2. Only emit the core-Lean compatibility preamble when there are no imports
        //    (e.g., `import Mathlib` already defines ℕ/ℤ and must precede declarations).
        val effectivePreamble = if (importDecls.isEmpty()) preamble else ""
        val preambleLines = if (effectivePreamble.isNotEmpty()) effectivePreamble.lines() else emptyList()
        leanLines.addAll(preambleLines)

        // 3. Emit top-level `def` declarations before the theorem.
        defDecls.forEach { (defNode, proofLine) ->
            val startLean = leanLines.size
            val defLines = leanGenerator.generateWithNativeMetadata(defNode).code.lines()
            leanLines.addAll(defLines)
            val endLean = leanLines.size - 1
            diagnosticLineMap.add((startLean..endLean) to proofLine)
            leanLines.add("")
        }

        // 4. Generate the theorem header using LeanGenerator on a body-less copy so
        //    formatting stays strictly in sync with LeanGenerator.visitProofNode.
        val headerOnlyLean = leanGenerator.generateWithNativeMetadata(proofNode.copy(body = emptyList())).code
        val headerStartLine = leanLines.size
        val headerLines = headerOnlyLean.lines()
        leanLines.addAll(headerLines)
        val headerEndLine = leanLines.size - 1

        val mappings = mutableListOf<ProofLineMapping>()
        mappings.add(
            ProofLineMapping(
                proofLine = openBraceLine,
                leanStartLine = headerStartLine,
                leanEndLine = headerEndLine,
                leanEndColumn = leanLines[headerEndLine].length,
                isHeader = true
            )
        )

        proofNode.body.forEachIndexed { index, stmt ->
            val proofLine = statementProofLines.getOrElse(index) { openBraceLine + index + 1 }
            val stmtLeanLines = leanGenerator.generateWithNativeMetadata(stmt).code.lines().map { "  $it" }
            val leanStart = leanLines.size
            leanLines.addAll(stmtLeanLines)
            val leanEnd = leanLines.size - 1
            mappings.add(
                ProofLineMapping(
                    proofLine = proofLine,
                    leanStartLine = leanStart,
                    leanEndLine = leanEnd,
                    leanEndColumn = leanLines[leanEnd].length,
                    isHeader = false
                )
            )
        }

        return MappedLeanResult(
            leanCode = leanLines.joinToString("\n"),
            lineMappings = mappings,
            headerProofLine = openBraceLine,
            preambleLineCount = preambleLines.size,
            extraDiagnosticMappings = diagnosticLineMap
        )
    }
}

/**
 * Formats Lean 4 `$/lean/plainGoal` strings into concise inline annotations,
 * transpiling the goal expression back into `.proof` syntax whenever possible.
 */
object ProofGoalFormatter {

    private val proofGenerator = ProofGenerator()

    /**
     * Formats the list of goal strings returned by Lean 4's `$/lean/plainGoal`.
     *
     * - An empty list means all goals at that position are closed.
     * - Non-empty goals extract the target expression after `⊢` and attempt to
     *   round-trip it through [LeanParser.parseExpression] -> [ProofGenerator],
     *   falling back to the raw Lean target if it contains unsupported syntax.
     */
    fun formatGoals(goals: List<String>): FormattedGoal {
        if (goals.isEmpty()) {
            return FormattedGoal(
                inlineText = "✓ goals accomplished",
                rawLeanGoals = emptyList(),
                transpiledToProof = true,
                accomplished = true
            )
        }

        val rawTarget = extractTarget(goals.first())
        val parsedExpr = LeanParser.parseExpression(rawTarget)
        val (renderedTarget, transpiled) = if (parsedExpr != null) {
            proofGenerator.generateWithNativeMetadata(parsedExpr).code to true
        } else {
            rawTarget to false
        }

        val suffix = if (goals.size > 1) " (+${goals.size - 1} more)" else ""
        return FormattedGoal(
            inlineText = "⊢ $renderedTarget$suffix",
            rawLeanGoals = goals,
            transpiledToProof = transpiled,
            accomplished = false
        )
    }

    /**
     * Extracts the target expression following `⊢` in a single Lean plain-goal
     * string, collapsing multiline pretty-printing into a single line.
     */
    fun extractTarget(singleGoal: String): String {
        val turnstileIdx = singleGoal.indexOf('⊢')
        val afterTurnstile = if (turnstileIdx >= 0) {
            singleGoal.substring(turnstileIdx + 1)
        } else {
            singleGoal
        }
        return afterTurnstile
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
    }
}
