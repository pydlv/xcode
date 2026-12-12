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
    val isHeader: Boolean = false,
    val goalQueryLine: Int = leanEndLine,
    val goalQueryColumn: Int = leanEndColumn,
    val subBlockProofRange: IntRange? = null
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
 * 0-indexed `(line, character)` coordinate inside a generated Lean 4 document.
 */
data class LeanPosition(
    val line: Int,
    val character: Int
)

/**
 * An implicit-typed binding in a `.proof` file (e.g. `take x`, `take N = ...`,
 * `let fact = ...`) where the IDE can render an inline inferred type hint
 * (such as `: Real` or `: Proof[x > 0]`) directly after the identifier.
 */
data class ImplicitBindingSite(
    val name: String,
    val proofLine: Int,
    val insertOffset: Int
)

/**
 * Result of transpiling a `.proof` file into Lean 4 along with line mappings
 * for LSP goal queries (`$/lean/plainGoal`), hover queries (`textDocument/hover`),
 * inline inferred type hints, and diagnostic reverse-mapping.
 */
data class MappedLeanResult(
    val leanCode: String,
    val lineMappings: List<ProofLineMapping>,
    val headerProofLine: Int,
    val preambleLineCount: Int,
    val extraDiagnosticMappings: List<Pair<IntRange, Int>> = emptyList(),
    val headerStartProofLine: Int = headerProofLine,
    val extraProofRanges: List<Pair<IntRange, IntRange>> = emptyList(),
    val implicitBindings: List<ImplicitBindingSite> = emptyList()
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

    /**
     * Maps a 0-indexed `.proof` line and identifier name to candidate 0-indexed
     * `(line, character)` positions in [leanCode] for LSP `textDocument/hover`,
     * ordered with the [occurrenceIndex]-th match first followed by fallbacks
     * within the same statement's generated Lean lines.
     */
    fun proofIdentifierToLeanPositions(
        proofLine: Int,
        identifier: String,
        occurrenceIndex: Int = 0
    ): List<LeanPosition> {
        if (identifier.isEmpty()) return emptyList()
        val leanRange = proofLineToLeanRange(proofLine) ?: return emptyList()
        val lines = leanCode.lines()
        val startLine = leanRange.first.coerceIn(0, (lines.size - 1).coerceAtLeast(0))
        val endLine = leanRange.last.coerceIn(0, (lines.size - 1).coerceAtLeast(0))
        if (lines.isEmpty() || startLine > endLine) return emptyList()

        val searchTokens = buildList {
            org.giraffemail.xcode.leanparser.LeanSyntax.castTargets[identifier]?.let { add(it) }
            org.giraffemail.xcode.leanparser.LeanSyntax.functionAliases[identifier]?.let { add(it) }
            org.giraffemail.xcode.leanparser.LeanSyntax.goalTransformAliases[identifier]?.let { add(it) }
            org.giraffemail.xcode.leanparser.LeanSyntax.solverAliases[identifier]?.let { add(it) }
            add(identifier)
        }.distinct()

        for (token in searchTokens) {
            val matches = findTokenPositions(lines, startLine..endLine, token)
            if (matches.isNotEmpty()) {
                val primaryIdx = occurrenceIndex.coerceIn(0, matches.size - 1)
                val ordered = mutableListOf(matches[primaryIdx])
                matches.forEachIndexed { idx, pos ->
                    if (idx != primaryIdx) ordered.add(pos)
                }
                return ordered
            }
        }
        return emptyList()
    }

    private fun proofLineToLeanRange(proofLine: Int): IntRange? {
        val stmt = lineMappings.firstOrNull { !it.isHeader && it.proofLine == proofLine }
        if (stmt != null) return stmt.leanStartLine..stmt.leanEndLine

        if (proofLine in headerStartProofLine..headerProofLine) {
            val header = lineMappings.firstOrNull { it.isHeader }
            if (header != null) return header.leanStartLine..header.leanEndLine
        }

        val extra = extraProofRanges.firstOrNull { proofLine in it.first }
        if (extra != null) return extra.second

        return null
    }

    private fun findTokenPositions(lines: List<String>, lineRange: IntRange, token: String): List<LeanPosition> {
        val isWordToken = token.all { it.isLetterOrDigit() || it == '_' || it == '.' }
        val results = mutableListOf<LeanPosition>()
        for (lineIdx in lineRange) {
            val text = lines[lineIdx]
            var searchFrom = 0
            while (searchFrom <= text.length - token.length) {
                val found = text.indexOf(token, searchFrom)
                if (found < 0) break
                val beforeOk = !isWordToken || found == 0 || !isIdentChar(text[found - 1])
                val afterIdx = found + token.length
                val afterOk = !isWordToken || afterIdx >= text.length || !isIdentChar(text[afterIdx])
                if (beforeOk && afterOk) {
                    results.add(LeanPosition(lineIdx, found))
                }
                searchFrom = found + 1
            }
        }
        return results
    }

    private fun isIdentChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '\''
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
            val startLine = (impCtx.start?.line?.minus(1) ?: 0).coerceAtLeast(0)
            val endLine = (impCtx.stop?.line?.minus(1) ?: startLine).coerceAtLeast(startLine)
            Triple(node, startLine, startLine..endLine)
        }
        val defDecls = programCtx.defDecl().mapNotNull { defCtx ->
            val node = astBuilder.visitDefDecl(defCtx) as? org.giraffemail.xcode.ast.DefNode
                ?: return@mapNotNull null
            val startLine = (defCtx.start?.line?.minus(1) ?: 0).coerceAtLeast(0)
            val endLine = (defCtx.stop?.line?.minus(1) ?: startLine).coerceAtLeast(startLine)
            Triple(node, startLine, startLine..endLine)
        }

        val proofDefCtx = programCtx.proofDef()
        val proofNode = try {
            astBuilder.visitProofDef(proofDefCtx) as? ProofNode
        } catch (ex: org.giraffemail.xcode.ast.AstParseException) {
            val errLine = (proofDefCtx.start?.line?.minus(1) ?: 0).coerceAtLeast(0)
            throw ProofSyntaxException(
                line = errLine,
                column = 0,
                reason = ex.message ?: "Invalid proof syntax",
                cause = ex
            )
        } ?: throw ProofSyntaxException(0, 0, "Invalid proof definition")

        val headerStartProofLine = (proofDefCtx.start?.line?.minus(1) ?: 0).coerceAtLeast(0)

        // Find the 0-indexed line of `{` opening the proof body; fall back to start line.
        val openBraceLine = (0 until proofDefCtx.childCount)
            .mapNotNull { proofDefCtx.getChild(it) as? TerminalNode }
            .firstOrNull { it.text == "{" }
            ?.symbol?.line?.minus(1)
            ?: headerStartProofLine

        val leanGenerator = LeanGenerator()
        val leanLines = mutableListOf<String>()
        val diagnosticLineMap = mutableListOf<Pair<IntRange, Int>>()
        val extraProofRanges = mutableListOf<Pair<IntRange, IntRange>>()
        val implicitBindings = mutableListOf<ImplicitBindingSite>()

        // 1. Imports must always appear at the very top of a Lean 4 file.
        if (importDecls.isNotEmpty()) {
            importDecls.forEach { (impNode, proofLine, proofRange) ->
                val startLean = leanLines.size
                leanLines.add(leanGenerator.generateWithNativeMetadata(impNode).code)
                diagnosticLineMap.add((startLean..startLean) to proofLine)
                extraProofRanges.add(proofRange to (startLean..startLean))
            }
            leanLines.add("")
        }

        // 2. Only emit the core-Lean compatibility preamble when there are no imports
        //    (e.g., `import Mathlib` already defines ℕ/ℤ and must precede declarations).
        val effectivePreamble = if (importDecls.isEmpty()) preamble else ""
        val preambleLines = if (effectivePreamble.isNotEmpty()) effectivePreamble.lines() else emptyList()
        leanLines.addAll(preambleLines)

        // 3. Emit top-level `def` declarations before the theorem.
        defDecls.forEach { (defNode, proofLine, proofRange) ->
            val startLean = leanLines.size
            val defLines = leanGenerator.generateWithNativeMetadata(defNode).code.lines()
            leanLines.addAll(defLines)
            val endLean = leanLines.size - 1
            diagnosticLineMap.add((startLean..endLean) to proofLine)
            extraProofRanges.add(proofRange to (startLean..endLean))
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

        fun collectImplicitBinding(
            stmtCtx: AntlrProofParser.ProofStatementContext,
            stmt: org.giraffemail.xcode.ast.StatementNode,
            proofLine: Int
        ) {
            val takeCtx = stmtCtx.takeStatement()
            if (takeCtx is AntlrProofParser.PlainTakeIntroContext) {
                val idToken = takeCtx.IDENTIFIER()?.symbol ?: return
                implicitBindings.add(
                    ImplicitBindingSite(
                        name = idToken.text ?: return,
                        proofLine = proofLine,
                        insertOffset = idToken.stopIndex + 1
                    )
                )
                return
            }
            if (takeCtx is AntlrProofParser.TakeWitnessContext) {
                val idToken = takeCtx.IDENTIFIER()?.symbol ?: return
                val name = idToken.text ?: return
                if (name != "_") {
                    implicitBindings.add(
                        ImplicitBindingSite(
                            name = name,
                            proofLine = proofLine,
                            insertOffset = idToken.stopIndex + 1
                        )
                    )
                }
                return
            }
            val letCtx = stmtCtx.letStatement()
            if (letCtx is AntlrProofParser.DestructureLetContext) {
                val ids = letCtx.IDENTIFIER()
                ids.getOrNull(0)?.symbol?.let { valToken ->
                    implicitBindings.add(
                        ImplicitBindingSite(
                            name = valToken.text ?: return@let,
                            proofLine = proofLine,
                            insertOffset = valToken.stopIndex + 1
                        )
                    )
                }
                ids.getOrNull(1)?.symbol?.let { boundToken ->
                    implicitBindings.add(
                        ImplicitBindingSite(
                            name = boundToken.text ?: return@let,
                            proofLine = proofLine,
                            insertOffset = boundToken.stopIndex + 1
                        )
                    )
                }
                return
            }
            if (letCtx is AntlrProofParser.TypeLiftLetContext) {
                val idToken = letCtx.IDENTIFIER().getOrNull(0)?.symbol ?: return
                implicitBindings.add(
                    ImplicitBindingSite(
                        name = idToken.text ?: return,
                        proofLine = proofLine,
                        insertOffset = idToken.stopIndex + 1
                    )
                )
                return
            }
            if (letCtx is AntlrProofParser.InferredLetAssignContext) {
                // Skip when RHS is an explicit `... as Proof[...]` / `... as Type` cast
                // since the target type is already visible on the same line.
                if (stmt is org.giraffemail.xcode.ast.AssignNode && stmt.value is org.giraffemail.xcode.ast.CastNode) {
                    return
                }
                val idToken = letCtx.IDENTIFIER()?.symbol ?: return
                implicitBindings.add(
                    ImplicitBindingSite(
                        name = idToken.text ?: return,
                        proofLine = proofLine,
                        insertOffset = idToken.stopIndex + 1
                    )
                )
            }
        }

        fun emitStatements(
            stmtCtxs: List<AntlrProofParser.ProofStatementContext>,
            stmts: List<org.giraffemail.xcode.ast.StatementNode>,
            indent: String,
            fallbackStartLine: Int,
            subBlockProofRange: IntRange? = null
        ) {
            stmts.forEachIndexed { index, stmt ->
                val stmtCtx = stmtCtxs.getOrNull(index)
                val blockCtx = stmtCtx?.letStatement() as? AntlrProofParser.ProofLetBlockAssertContext
                if (blockCtx != null && stmt is org.giraffemail.xcode.ast.AssertNode && stmt.tacticBody != null) {
                    val blockStartProofLine = ((0 until blockCtx.childCount)
                        .mapNotNull { blockCtx.getChild(it) as? TerminalNode }
                        .firstOrNull { it.text == "{" }
                        ?.symbol?.line?.minus(1)
                        ?: blockCtx.start?.line?.minus(1)
                        ?: (fallbackStartLine + index)).coerceAtLeast(0)
                    val blockEndProofLine = ((blockCtx.stop?.line ?: blockCtx.start?.line ?: (blockStartProofLine + 1)) - 1)
                        .coerceAtLeast(blockStartProofLine)
                    val innerBlockRange = blockStartProofLine..blockEndProofLine

                    val headerLeanLine = leanGenerator.generateWithNativeMetadata(
                        stmt.copy(tacticBody = emptyList())
                    ).code.lines().first()
                    val openLeanLineIdx = leanLines.size
                    leanLines.add("$indent$headerLeanLine")
                    if (blockStartProofLine != blockEndProofLine) {
                        mappings.add(
                            ProofLineMapping(
                                proofLine = blockStartProofLine,
                                leanStartLine = openLeanLineIdx,
                                leanEndLine = openLeanLineIdx,
                                leanEndColumn = leanLines[openLeanLineIdx].length,
                                isHeader = false,
                                subBlockProofRange = innerBlockRange
                            )
                        )
                    }

                    emitStatements(
                        stmtCtxs = blockCtx.proofStatement(),
                        stmts = stmt.tacticBody,
                        indent = "$indent  ",
                        fallbackStartLine = blockStartProofLine + 1,
                        subBlockProofRange = innerBlockRange
                    )

                    val closeLeanLineIdx = leanLines.size
                    leanLines.add("$indent}")
                    // Query `$/lean/plainGoal` on the line after `}` (col 0) so Lean reports the
                    // restored outer goal (with the newly proved `let` fact in scope) rather than
                    // the completed inner block's empty goal list.
                    mappings.add(
                        ProofLineMapping(
                            proofLine = blockEndProofLine,
                            leanStartLine = if (blockStartProofLine == blockEndProofLine) openLeanLineIdx else closeLeanLineIdx,
                            leanEndLine = closeLeanLineIdx,
                            leanEndColumn = leanLines[closeLeanLineIdx].length,
                            isHeader = false,
                            goalQueryLine = closeLeanLineIdx + 1,
                            goalQueryColumn = 0,
                            subBlockProofRange = subBlockProofRange
                        )
                    )
                } else {
                    val proofLine = ((stmtCtx?.stop?.line ?: stmtCtx?.start?.line)?.minus(1)
                        ?: (fallbackStartLine + index)).coerceAtLeast(0)
                    if (stmtCtx != null) {
                        collectImplicitBinding(stmtCtx, stmt, proofLine)
                    }
                    val stmtLeanLines = leanGenerator.generateWithNativeMetadata(stmt).code.lines().map { "$indent$it" }
                    val leanStart = leanLines.size
                    leanLines.addAll(stmtLeanLines)
                    val leanEnd = leanLines.size - 1
                    mappings.add(
                        ProofLineMapping(
                            proofLine = proofLine,
                            leanStartLine = leanStart,
                            leanEndLine = leanEnd,
                            leanEndColumn = leanLines[leanEnd].length,
                            isHeader = false,
                            subBlockProofRange = subBlockProofRange
                        )
                    )
                }
            }
        }

        emitStatements(
            stmtCtxs = proofDefCtx.proofStatement(),
            stmts = proofNode.body,
            indent = "  ",
            fallbackStartLine = openBraceLine + 1
        )

        return MappedLeanResult(
            leanCode = leanLines.joinToString("\n"),
            lineMappings = mappings,
            headerProofLine = openBraceLine,
            preambleLineCount = preambleLines.size,
            extraDiagnosticMappings = diagnosticLineMap,
            headerStartProofLine = headerStartProofLine,
            extraProofRanges = extraProofRanges,
            implicitBindings = implicitBindings
        )
    }

    /**
     * Result of recovering a valid partial transpile by blanking out a single
     * incomplete line while preserving 0-indexed line numbers for all other lines.
     */
    data class RecoveredTranspile(
        val result: MappedLeanResult,
        val blankedProofLine: Int
    )

    /**
     * Attempts to recover a valid [MappedLeanResult] when [proofCode] has a
     * syntax error at 0-indexed [errorLine] (for example, while the user is
     * mid-line typing the next statement).
     *
     * Tries blanking [errorLine] first, and if that fails (e.g. an incomplete
     * statement on the preceding line caused the parser to fail on `}`), tries
     * blanking the nearest preceding non-blank, non-comment line.
     */
    fun tryRecoverTranspile(
        proofCode: String,
        errorLine: Int,
        preamble: String = ""
    ): RecoveredTranspile? {
        val lines = proofCode.lines()
        if (lines.isEmpty()) return null

        val candidates = mutableListOf<Int>()
        if (errorLine in lines.indices) {
            candidates.add(errorLine)
        }
        var prev = (errorLine - 1).coerceAtMost(lines.lastIndex)
        while (prev >= 0) {
            val trimmed = lines[prev].trim()
            if (trimmed.isNotEmpty() && !trimmed.startsWith("//")) {
                candidates.add(prev)
                break
            }
            prev--
        }

        for (candidate in candidates) {
            if (lines[candidate].isBlank()) continue
            val patched = lines.toMutableList()
            patched[candidate] = ""
            try {
                val recovered = transpile(patched.joinToString("\n"), preamble = preamble)
                return RecoveredTranspile(recovered, candidate)
            } catch (_: ProofSyntaxException) {
                // Try next candidate
            }
        }
        return null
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

    private val contextEntryRegex = Regex("""^([A-Za-z_][A-Za-z0-9_✝']*(?:\s+[A-Za-z_][A-Za-z0-9_✝']*)*)\s*:(?!=)\s*(.*)$""")

    /**
     * Extracts the inferred `.proof` type annotation (e.g. `: Real`, `: Nat`,
     * `: Proof[all_x > 0]`) for [bindingName] from Lean's `$/lean/plainGoal`
     * local context above `⊢`, or `null` if unavailable.
     */
    fun extractBindingTypeHint(rawGoals: List<String>, bindingName: String): String? {
        val singleGoal = rawGoals.firstOrNull() ?: return null
        val turnstileIdx = singleGoal.indexOf('⊢')
        val contextSection = if (turnstileIdx >= 0) {
            singleGoal.substring(0, turnstileIdx)
        } else {
            return null
        }

        // Group multi-line Lean context entries (continuation lines start with whitespace).
        val entries = mutableListOf<String>()
        for (line in contextSection.lines()) {
            if (line.isBlank()) continue
            if ((line[0] == ' ' || line[0] == '\t') && entries.isNotEmpty()) {
                entries[entries.lastIndex] = entries.last() + " " + line.trim()
            } else {
                entries.add(line.trim())
            }
        }

        var matchedLeanType: String? = null
        for (entry in entries) {
            val match = contextEntryRegex.matchEntire(entry) ?: continue
            val names = match.groupValues[1].split(Regex("""\s+""")).map { it.replace("✝", "") }
            if (bindingName in names) {
                val rawRhs = match.groupValues[2].trim()
                val typeOnly = stripTopLevelLetValue(rawRhs).trim()
                if (typeOnly.isNotEmpty()) {
                    matchedLeanType = typeOnly
                }
            }
        }
        val leanType = matchedLeanType ?: return null
        if (leanType.contains("?m") || leanType.contains("sorry") ||
            leanType.startsWith("Sort") || leanType.startsWith("Type")
        ) {
            return null
        }

        val rendered = formatInferredType(leanType) ?: return null
        return truncateHint(rendered)
    }

    private fun stripTopLevelLetValue(rhs: String): String {
        var depth = 0
        var i = 0
        while (i < rhs.length - 1) {
            when (rhs[i]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> if (depth > 0) depth--
                ':' -> if (depth == 0 && rhs[i + 1] == '=') {
                    return rhs.substring(0, i)
                }
            }
            i++
        }
        return rhs
    }

    private fun formatInferredType(leanType: String): String? {
        val simple = ProofDiagnosticFormatter.translateSimpleType(leanType)
        if (simple != null) return ": $simple"

        val parsed = LeanParser.parseExpression(leanType)
        if (parsed != null) {
            val rendered = proofGenerator.generateWithNativeMetadata(parsed).code
            val isProposition = parsed is org.giraffemail.xcode.ast.CompareNode ||
                parsed is org.giraffemail.xcode.ast.QuantifierNode ||
                parsed is org.giraffemail.xcode.ast.ImpliesNode ||
                parsed is org.giraffemail.xcode.ast.CallNode
            return if (isProposition) ": Proof[$rendered]" else ": $rendered"
        }

        val fallback = ProofDiagnosticFormatter.replaceLeanTokensInProse(leanType).trim()
        if (fallback.isEmpty()) return null
        val looksLikeProp = fallback.contains("==") || fallback.contains(">=") || fallback.contains("<=") ||
            fallback.contains(">") || fallback.contains("<") || fallback.contains("!=") ||
            fallback.contains("∀") || fallback.contains("∃") || fallback.contains("→")
        return if (looksLikeProp) ": Proof[$fallback]" else ": $fallback"
    }

    private fun truncateHint(hint: String, maxLen: Int = 72): String {
        if (hint.length <= maxLen) return hint
        if (hint.startsWith(": Proof[") && hint.endsWith("]")) {
            val inner = hint.removePrefix(": Proof[").removeSuffix("]")
            val keep = (maxLen - ": Proof[…]".length).coerceAtLeast(12)
            return ": Proof[${inner.take(keep)}…]"
        }
        return hint.take(maxLen - 1) + "…"
    }
}

/**
 * Translates Lean 4 LSP diagnostics into `.proof`-friendly messages and filters
 * out Lean-only style linters caused by transpiled output (such as
 * `linter.tacticAnalysis.introMerge`, `linter.style.longLine`, and
 * `linter.style.whitespace`).
 */
object ProofDiagnosticFormatter {

    private val proofGenerator = ProofGenerator()

    private val suppressedLinterOptions = listOf(
        "linter.tacticAnalysis.introMerge",
        "linter.style.longLine",
        "linter.style.whitespace",
        "linter.style.commandStart",
        "linter.unusedSimpArgs"
    )

    private val linterDisableNoteRegex = Regex(
        """\n*Note: This linter can be disabled with `set_option [^`]+`"""
    )

    private val contextBindingRegex = Regex("""^([A-Za-z_][A-Za-z0-9_✝']*(?:\s+[A-Za-z_][A-Za-z0-9_✝']*)*)\s*:\s*(.+)$""")

    private val reverseFunctionAliases: Map<String, String> =
        org.giraffemail.xcode.leanparser.LeanSyntax.functionAliases.entries.associate { (k, v) -> v to k }

    /**
     * Returns a `.proof`-syntax diagnostic message, or `null` if the diagnostic
     * is an unactionable Lean-only style/formatting linter warning.
     */
    fun formatMessage(rawMessage: String, severity: Int = 1): String? {
        if (severity >= 2 && suppressedLinterOptions.any { rawMessage.contains(it) }) {
            return null
        }
        if (severity >= 2 &&
            rawMessage.contains("linter.unusedTactic") &&
            (rawMessage.contains("`try` can be removed") || rawMessage.contains("`push_cast at "))
        ) {
            return null
        }

        val cleaned = linterDisableNoteRegex.replace(rawMessage, "").trimEnd()
        if (cleaned.isEmpty()) return null

        val translated = cleaned.lines().joinToString("\n") { line ->
            translateLine(line)
        }
        val rewriteMissedPattern = translated.contains("Did not find an occurrence of the pattern") ||
            translated.contains("did not find instance of the pattern")
        val hasBinderTarget = translated.lines().any { line ->
            val t = line.trim()
            t.startsWith("⊢ forall ") || t.startsWith("⊢ exists ") || t.startsWith("⊢ where ")
        }
        return if (rewriteMissedPattern && hasBinderTarget) {
            "$translated\n\nTip: `goal.rewrite(...)` cannot reach inside a `forall`/`exists`/`where` block — use `take` to peel it first."
        } else {
            translated
        }
    }

    private fun translateLine(line: String): String {
        val leadingWs = line.takeWhile { it == ' ' || it == '\t' }
        val trimmed = line.substring(leadingWs.length)
        if (trimmed.isEmpty()) return line

        // 1. `Try this: <lean tactic>`
        if (trimmed.startsWith("Try this:")) {
            val suggestion = trimmed.removePrefix("Try this:").trim()
            val translated = translateTacticSnippet(suggestion)
                ?: translateExpressionOrNull(suggestion)
                ?: replaceLeanTokensInProse(suggestion)
            return "${leadingWs}Try this: $translated"
        }

        // 2. Goal target line: `⊢ <lean expr>`
        if (trimmed.startsWith("⊢")) {
            val target = trimmed.removePrefix("⊢").trim()
            val translated = translateExpressionOrNull(target) ?: replaceLeanTokensInProse(target)
            return "${leadingWs}⊢ $translated"
        }

        // 3. Context binding line inside goal dumps: `a : ℕ`, `eps : ℝ`, `ha : ∀ (n : ℕ), ...`
        val ctxMatch = contextBindingRegex.matchEntire(trimmed)
        if (ctxMatch != null && !isProseHeading(ctxMatch.groupValues[1])) {
            val names = ctxMatch.groupValues[1].replace("✝", "")
            val rhs = ctxMatch.groupValues[2].trim()
            val translatedRhs = translateTypeOrExpr(rhs)
            return "$leadingWs$names: $translatedRhs"
        }

        // 4. Indented Lean expression / type lines (e.g., under `has type` / `is expected to have type`)
        if (leadingWs.isNotEmpty()) {
            val parsedExpr = translateExpressionOrNull(trimmed)
            if (parsedExpr != null) {
                return "$leadingWs$parsedExpr"
            }
        }

        // 5. General prose line: translate Lean tactic names, aliases, and symbols
        return "$leadingWs${replaceLeanTokensInProse(trimmed)}"
    }

    private fun isProseHeading(left: String): Boolean {
        val lower = left.lowercase()
        return lower == "note" || lower == "hint" || lower == "error" || lower == "warning"
    }

    private fun translateTacticSnippet(snippet: String): String? {
        return try {
            val module = LeanParser.parseWithNativeMetadata(snippet, emptyList())
                as? org.giraffemail.xcode.ast.ModuleNode ?: return null
            val proof = module.body.singleOrNull() as? ProofNode ?: return null
            if (proof.body.isEmpty()) return null
            proof.body.joinToString("; ") { stmt ->
                proofGenerator.generateWithNativeMetadata(stmt).code
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun translateExpressionOrNull(text: String): String? {
        val expr = LeanParser.parseExpression(text) ?: return null
        return proofGenerator.generateWithNativeMetadata(expr).code
    }

    private fun translateTypeOrExpr(rhs: String): String {
        // Handle `type := value` local let bindings inside goal context
        val defIdx = rhs.indexOf(":=")
        if (defIdx > 0) {
            val typePart = rhs.substring(0, defIdx).trim()
            val valPart = rhs.substring(defIdx + 2).trim()
            val translatedType = translateTypeOrExpr(typePart)
            val translatedVal = translateExpressionOrNull(valPart) ?: replaceLeanTokensInProse(valPart)
            return "$translatedType = $translatedVal"
        }

        // Simple / function types like `ℕ`, `ℝ`, `ℕ → ℝ`
        val simpleType = translateSimpleType(rhs)
        if (simpleType != null) return simpleType

        return translateExpressionOrNull(rhs) ?: replaceLeanTokensInProse(rhs)
    }

    internal fun translateSimpleType(text: String): String? {
        return when (text) {
            "ℕ", "Nat" -> "Nat"
            "ℝ", "Real" -> "Real"
            "ℤ", "Int" -> "Int"
            "Prop" -> "Prop"
            "Bool" -> "Boolean"
            "String" -> "String"
            "ℕ → ℝ" -> "(Nat) => Real"
            "ℕ → ℕ", "Nat → Nat" -> "(Nat) => Nat"
            "ℝ → ℝ" -> "(Real) => Real"
            else -> null
        }
    }

    internal fun translateHoverCodeLine(line: String): String {
        val leadingWs = line.takeWhile { it == ' ' || it == '\t' }
        val trimmed = line.substring(leadingWs.length)
        if (trimmed.isEmpty()) return line

        // Handle declaration headers like `def SeqLim : ...`, `theorem Foo : ...`
        val declMatch = Regex("""^(def|theorem|lemma|axiom|abbrev|structure|inductive)\s+([^\s:]+)\s*:\s*(.+)$""")
            .matchEntire(trimmed)
        if (declMatch != null) {
            val kw = declMatch.groupValues[1]
            val rawName = declMatch.groupValues[2]
            val displayName = reverseFunctionAliases[rawName] ?: rawName
            val rhs = declMatch.groupValues[3].trim()
            val translatedRhs = translateTypeOrExpr(rhs)
            return "$leadingWs$kw $displayName: $translatedRhs"
        }

        // Handle local variable / hypothesis bindings: `someK : ℕ := allN + 4`, `aIs3 : a = 3`, `allN : ℕ`
        val ctxMatch = contextBindingRegex.matchEntire(trimmed)
        if (ctxMatch != null && !isProseHeading(ctxMatch.groupValues[1])) {
            val names = ctxMatch.groupValues[1].replace("✝", "")
            val rhs = ctxMatch.groupValues[2].trim()
            if (rhs.contains(":=")) {
                return "$leadingWs$names: ${translateTypeOrExpr(rhs)}"
            }
            val simple = translateSimpleType(rhs)
            if (simple != null) {
                return "$leadingWs$names: $simple"
            }
            val parsedExpr = LeanParser.parseExpression(rhs)
            if (parsedExpr != null) {
                val rendered = proofGenerator.generateWithNativeMetadata(parsedExpr).code
                val isPropExpr = parsedExpr is org.giraffemail.xcode.ast.CompareNode ||
                    parsedExpr is org.giraffemail.xcode.ast.QuantifierNode ||
                    parsedExpr is org.giraffemail.xcode.ast.ImpliesNode
                val formatted = if (isPropExpr) "Proof[$rendered]" else rendered
                return "$leadingWs$names: $formatted"
            }
            return "$leadingWs$names: ${replaceLeanTokensInProse(rhs)}"
        }

        return "$leadingWs${translateExpressionOrNull(trimmed) ?: replaceLeanTokensInProse(trimmed)}"
    }

    internal fun replaceLeanTokensInProse(text: String): String {
        var result = text
        // Backticked Lean tactics -> `.proof` equivalents
        result = result
            .replace("`linarith`", "`solve by arithmetic`")
            .replace("`field_simp`", "`goal.fieldSimplify()`")
            .replace("`norm_num`", "`goal.normalizeNumbers()`")
            .replace("`simp`", "`goal.simplify()`")
            .replace("`rewrite`", "`goal.rewrite(...)`")
            .replace(Regex("""\blinarith\b"""), "solve by arithmetic")
            .replace(Regex("""\bfield_simp\b"""), "goal.fieldSimplify()")
            .replace(Regex("""\bnorm_num\b"""), "goal.normalizeNumbers()")

        // Reverse-map Lean lemma aliases (`Nat.le_ceil` -> `ceilBound`, etc.)
        for ((leanName, proofName) in reverseFunctionAliases) {
            result = result.replace("`$leanName`", "`$proofName`")
        }

        // Translate remaining Lean symbols in prose
        result = result
            .replace("ℕ", "Nat")
            .replace("ℝ", "Real")
            .replace("ℤ", "Int")
            .replace("≥", ">=")
            .replace("≤", "<=")
            .replace("≠", "!=")

        return result
    }
}

/**
 * Translates Lean 4 LSP `textDocument/hover` Markdown responses into `.proof`
 * syntax (both plain Markdown and HTML for IntelliJ Quick Documentation popups).
 */
object ProofHoverFormatter {

    /**
     * Translates fenced Lean code blocks and prose inside [rawMarkdown] into
     * `.proof` syntax. Returns `null` if the resulting content is blank.
     */
    fun formatMarkdown(rawMarkdown: String): String? {
        val trimmed = rawMarkdown.trim()
        if (trimmed.isEmpty()) return null

        val outLines = mutableListOf<String>()
        var inCodeBlock = false
        for (line in trimmed.lines()) {
            val t = line.trim()
            if (t.startsWith("```")) {
                inCodeBlock = !inCodeBlock
                outLines.add(if (inCodeBlock) "```proof" else "```")
                continue
            }
            if (inCodeBlock) {
                outLines.add(ProofDiagnosticFormatter.translateHoverCodeLine(line))
            } else {
                outLines.add(ProofDiagnosticFormatter.replaceLeanTokensInProse(line))
            }
        }
        val result = outLines.joinToString("\n").trim()
        return result.ifEmpty { null }
    }

    /**
     * Renders translated `.proof` hover content as compact HTML suitable for
     * IntelliJ's `DocumentationProvider` hover popup.
     */
    fun formatAsHtml(rawMarkdown: String): String? {
        val md = formatMarkdown(rawMarkdown) ?: return null
        val sb = StringBuilder()
        var inCodeBlock = false
        val codeBuffer = mutableListOf<String>()
        val paraBuffer = mutableListOf<String>()

        fun flushPara() {
            if (paraBuffer.isEmpty()) return
            val text = paraBuffer.joinToString(" ").trim()
            paraBuffer.clear()
            if (text.isNotEmpty()) {
                sb.append("<p>").append(formatInlineMarkdown(text)).append("</p>")
            }
        }

        for (line in md.lines()) {
            val t = line.trim()
            if (t.startsWith("```")) {
                if (inCodeBlock) {
                    val code = escapeHtml(codeBuffer.joinToString("\n"))
                    codeBuffer.clear()
                    sb.append("<pre><code>").append(code).append("</code></pre>")
                    inCodeBlock = false
                } else {
                    flushPara()
                    inCodeBlock = true
                }
                continue
            }
            if (inCodeBlock) {
                codeBuffer.add(line)
            } else if (t == "***" || t == "---") {
                flushPara()
                sb.append("<hr/>")
            } else if (t.isEmpty()) {
                flushPara()
            } else {
                paraBuffer.add(t)
            }
        }
        if (inCodeBlock && codeBuffer.isNotEmpty()) {
            sb.append("<pre><code>").append(escapeHtml(codeBuffer.joinToString("\n"))).append("</code></pre>")
        }
        flushPara()

        val html = sb.toString().trim()
        return html.ifEmpty { null }
    }

    private fun formatInlineMarkdown(text: String): String {
        val escaped = escapeHtml(text)
        return Regex("`([^`]+)`").replace(escaped) { match ->
            "<code>${match.groupValues[1]}</code>"
        }
    }

    private fun escapeHtml(text: String): String =
        text.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
}
