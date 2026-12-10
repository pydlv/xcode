package org.giraffemail.xcode.intellij.editor

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.util.Alarm
import org.giraffemail.xcode.intellij.lean.LeanLspClient
import org.giraffemail.xcode.intellij.lean.LeanServerCommand
import org.giraffemail.xcode.intellij.lean.LeanToolchainLocator
import org.giraffemail.xcode.intellij.settings.ProofSettingsState
import org.giraffemail.xcode.proofparser.FormattedGoal
import org.giraffemail.xcode.proofparser.ImplicitBindingSite
import org.giraffemail.xcode.proofparser.MappedLeanResult
import org.giraffemail.xcode.proofparser.ProofDiagnosticFormatter
import org.giraffemail.xcode.proofparser.ProofGoalFormatter
import org.giraffemail.xcode.proofparser.ProofHoverFormatter
import org.giraffemail.xcode.proofparser.ProofSyntaxException
import org.giraffemail.xcode.proofparser.ProofToLeanBridge
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class ProofDiagnostic(
    val line: Int,
    val column: Int,
    val severity: Int, // 1 = Error, 2 = Warning, 3 = Info, 4 = Hint
    val message: String
)

data class ProofFileAnalysis(
    val goalsByLine: Map<Int, FormattedGoal> = emptyMap(),
    val typeInlays: List<ProofTypeInlayHint> = emptyList(),
    val diagnostics: List<ProofDiagnostic> = emptyList(),
    val statusLine: Int? = null,
    val statusMessage: String? = null,
    val lastMapped: MappedLeanResult? = null,
    val virtualLeanUri: String? = null
)

/**
 * Project-level coordinator that debounces edits to `.proof` files, transpiles
 * them into Lean 4 with source maps, queries Lean's `$/lean/plainGoal` for
 * every proof step, serves `textDocument/hover` queries translated into `.proof`
 * syntax, and notifies open editors to repaint inline annotations and diagnostics.
 */
@Service(Service.Level.PROJECT)
class ProofGoalService(private val project: Project) : Disposable {

    private val logger = Logger.getInstance(ProofGoalService::class.java)
    private val alarm = Alarm(Alarm.ThreadToUse.POOLED_THREAD, this)
    private val analysisByPath = ConcurrentHashMap<String, ProofFileAnalysis>()

    private val clientLock = Any()
    private var activeCommand: LeanServerCommand? = null
    private var activeClient: LeanLspClient? = null

    fun getAnalysis(file: VirtualFile): ProofFileAnalysis? = analysisByPath[file.path]

    /**
     * Queries Lean 4 `textDocument/hover` for the given `.proof` identifier and
     * formats the result as `.proof`-syntax HTML for IntelliJ's hover popup.
     */
    fun queryHoverHtml(
        file: VirtualFile,
        proofLine: Int,
        identifier: String,
        occurrenceIndex: Int = 0
    ): String? {
        if (project.isDisposed || !file.isValid || !file.isInLocalFileSystem) return null
        val analysis = analysisByPath[file.path] ?: return null
        val mapped = analysis.lastMapped ?: return null
        val uri = analysis.virtualLeanUri ?: return null
        val client = synchronized(clientLock) {
            activeClient?.takeIf { it.isAlive() }
        } ?: return null

        val positions = mapped.proofIdentifierToLeanPositions(proofLine, identifier, occurrenceIndex)
        for (pos in positions) {
            val rawMarkdown = try {
                client.queryHover(uri, pos.line, pos.character, timeoutMs = 2_500)
            } catch (e: Exception) {
                logger.debug("textDocument/hover query failed at ${pos.line}:${pos.character}", e)
                null
            }
            if (rawMarkdown != null) {
                val html = ProofHoverFormatter.formatAsHtml(rawMarkdown)
                if (html != null) return html
            }
        }
        return null
    }

    fun scheduleAnalysis(file: VirtualFile, text: String, delayMs: Int = 350) {
        if (project.isDisposed || !file.isValid || !file.isInLocalFileSystem) return
        alarm.cancelAllRequests()
        alarm.addRequest({ analyzeFile(file, text) }, delayMs)
    }

    /**
     * Clears cached analyses, restarts the Lean LSP client on the next run, and
     * re-analyzes all open `.proof` files (e.g. after settings change).
     */
    fun resetAndReanalyze(openFiles: List<Pair<VirtualFile, String>>) {
        if (project.isDisposed) return
        alarm.cancelAllRequests()
        analysisByPath.clear()
        alarm.addRequest({
            resetClient()
            openFiles.forEach { (file, text) ->
                if (!project.isDisposed && file.isValid) {
                    analyzeFile(file, text)
                }
            }
        }, 50)
    }

    private fun analyzeFile(file: VirtualFile, proofText: String) {
        if (project.isDisposed) return
        val settings = ProofSettingsState.getInstance()
        val projectBaseDir = project.basePath?.let { File(it) }
        val fileDir = File(file.path).parentFile

        val serverCmd = LeanToolchainLocator.locate(
            projectBaseDir = projectBaseDir,
            fileDir = fileDir,
            customExecutablePath = settings.leanExecutablePath,
            configuredLakeWorkspacePath = settings.lakeWorkspacePath
        )

        val preamble = if (settings.useCoreLeanPreamble) {
            ProofToLeanBridge.CORE_LEAN_PREAMBLE
        } else {
            ""
        }

        val previous = analysisByPath[file.path]
        var syntaxDiagnostic: ProofDiagnostic? = null
        var maxRecoveredProofLine: Int? = null

        val mapped = try {
            ProofToLeanBridge.transpile(proofText, preamble = preamble)
        } catch (ex: ProofSyntaxException) {
            syntaxDiagnostic = ProofDiagnostic(
                line = ex.line,
                column = ex.column,
                severity = 1,
                message = ex.reason
            )
            val recovered = ProofToLeanBridge.tryRecoverTranspile(proofText, ex.line, preamble = preamble)
            if (recovered != null) {
                // Keep live Lean goals for all valid lines strictly above the incomplete line.
                maxRecoveredProofLine = recovered.blankedProofLine - 1
                recovered.result
            } else {
                // Could not recover a full parse — preserve previously computed goals above
                // the syntax error so inline hints don't vanish while typing mid-statement.
                val preservedGoals = filterGoalsForDiagnostics(
                    previous?.goalsByLine.orEmpty().filterKeys { it < ex.line },
                    listOf(syntaxDiagnostic)
                )
                val preservedInlays = previous?.typeInlays.orEmpty().filter { it.proofLine < ex.line }
                updateAnalysis(
                    file,
                    ProofFileAnalysis(
                        goalsByLine = preservedGoals,
                        typeInlays = preservedInlays,
                        diagnostics = listOf(syntaxDiagnostic),
                        lastMapped = previous?.lastMapped,
                        virtualLeanUri = previous?.virtualLeanUri
                    )
                )
                return
            }
        }

        if (serverCmd == null) {
            val preservedGoals = if (syntaxDiagnostic != null) {
                previous?.goalsByLine.orEmpty().filterKeys { it < syntaxDiagnostic.line }
            } else {
                emptyMap()
            }
            updateAnalysis(
                file,
                ProofFileAnalysis(
                    goalsByLine = preservedGoals,
                    diagnostics = listOfNotNull(syntaxDiagnostic),
                    statusLine = mapped.headerProofLine,
                    statusMessage = "Lean 4 not found — run :intellij-plugin:downloadLean or configure path in Settings"
                )
            )
            return
        }

        try {
            // Clear stale diagnostics from any previous toolchain while Lean elaborates
            if (previous?.goalsByLine.isNullOrEmpty()) {
                updateAnalysis(
                    file,
                    ProofFileAnalysis(
                        statusLine = mapped.headerProofLine,
                        statusMessage = "checking with Lean 4..."
                    )
                )
            }

            val client = getOrStartClient(serverCmd)
            val virtualLeanFile = if (serverCmd.isLakeProject) {
                // Anchor the virtual URI inside the Lake workspace so `lake setup-file`
                // resolves Mathlib imports even when the `.proof` file lives elsewhere.
                val safeName = file.path.hashCode().toUInt().toString(16) + "_" + file.name + ".lean"
                File(serverCmd.workingDir, ".xcode-virtual/$safeName")
            } else {
                File("${file.path}.lean")
            }
            val virtualLeanUri = LeanLspClient.fileToLspUri(virtualLeanFile)
            // Trailing newline avoids Mathlib's EOF `linter.style.whitespace` warning on the last tactic line.
            client.syncDocument(virtualLeanUri, mapped.leanCode + "\n")

            val goalsByLine = LinkedHashMap<Int, FormattedGoal>()
            val subBlockRangesByLine = LinkedHashMap<Int, IntRange>()
            for (mapping in mapped.lineMappings) {
                if (project.isDisposed) return
                if (maxRecoveredProofLine != null && mapping.proofLine > maxRecoveredProofLine) continue
                mapping.subBlockProofRange?.let { subBlockRangesByLine[mapping.proofLine] = it }
                val rawGoals = try {
                    client.queryPlainGoal(virtualLeanUri, mapping.goalQueryLine, mapping.goalQueryColumn)
                } catch (e: Exception) {
                    logger.debug("$/lean/plainGoal query failed at line ${mapping.goalQueryLine}", e)
                    null
                }
                if (rawGoals != null) {
                    val formatted = ProofGoalFormatter.formatGoals(rawGoals)
                    goalsByLine[mapping.proofLine] = if (mapping.subBlockProofRange != null && formatted.accomplished) {
                        formatted.copy(inlineText = "✓ sub-goal proved")
                    } else {
                        formatted
                    }
                }
            }

            val diagnostics = if (syntaxDiagnostic != null) {
                // When recovering from a mid-edit syntax error, report the syntax error
                // and any Lean errors strictly above the blanked line (avoiding noise from
                // the intentionally omitted incomplete statement).
                val cutoff = maxRecoveredProofLine ?: Int.MAX_VALUE
                val priorLeanDiags = client.getDiagnostics(virtualLeanUri).mapNotNull { diag ->
                    val proofLine = mapped.leanLineToProofLine(diag.line)
                    if (proofLine > cutoff) return@mapNotNull null
                    val formattedMsg = ProofDiagnosticFormatter
                        .formatMessage(diag.message, diag.severity)
                        ?: return@mapNotNull null
                    ProofDiagnostic(
                        line = proofLine,
                        column = diag.startCharacter,
                        severity = diag.severity,
                        message = formattedMsg
                    )
                }
                priorLeanDiags + syntaxDiagnostic
            } else {
                client.getDiagnostics(virtualLeanUri).mapNotNull { diag ->
                    val formattedMsg = ProofDiagnosticFormatter
                        .formatMessage(diag.message, diag.severity)
                        ?: return@mapNotNull null
                    ProofDiagnostic(
                        line = mapped.leanLineToProofLine(diag.line),
                        column = diag.startCharacter,
                        severity = diag.severity,
                        message = formattedMsg
                    )
                }
            }

            val typeInlays = computeTypeInlays(
                implicitBindings = mapped.implicitBindings,
                goalsByLine = goalsByLine,
                maxProofLine = maxRecoveredProofLine
            )

            updateAnalysis(
                file,
                ProofFileAnalysis(
                    goalsByLine = filterGoalsForDiagnostics(
                        goalsByLine = goalsByLine,
                        diagnostics = diagnostics,
                        subBlockRangesByLine = subBlockRangesByLine,
                        headerProofLine = mapped.headerProofLine
                    ),
                    typeInlays = typeInlays,
                    diagnostics = diagnostics,
                    lastMapped = mapped,
                    virtualLeanUri = virtualLeanUri
                )
            )
        } catch (e: Exception) {
            logger.warn("Lean 4 LSP analysis failed for ${file.path}", e)
            resetClient()
            updateAnalysis(
                file,
                ProofFileAnalysis(
                    statusLine = mapped.headerProofLine,
                    statusMessage = "Lean 4 server error: ${e.message ?: e::class.simpleName}"
                )
            )
        }
    }

    private fun getOrStartClient(command: LeanServerCommand): LeanLspClient {
        synchronized(clientLock) {
            val existing = activeClient
            if (existing != null && existing.isAlive() && activeCommand == command) {
                return existing
            }
            existing?.close()
            val started = LeanLspClient.startProcess(command)
            activeCommand = command
            activeClient = started
            return started
        }
    }

    private fun resetClient() {
        synchronized(clientLock) {
            activeClient?.close()
            activeClient = null
            activeCommand = null
        }
    }

    private fun updateAnalysis(file: VirtualFile, analysis: ProofFileAnalysis) {
        analysisByPath[file.path] = analysis
        ApplicationManager.getApplication().invokeLater {
            if (project.isDisposed || !file.isValid) return@invokeLater
            val document = FileDocumentManager.getInstance().getDocument(file)
            if (document != null) {
                val showInlays = ProofSettingsState.getInstance().showInlayTypeHints
                val targetInlays = if (showInlays) analysis.typeInlays else emptyList()
                EditorFactory.getInstance().getEditors(document, project).forEach { editor ->
                    syncTypeInlays(editor, targetInlays)
                    editor.contentComponent.repaint()
                }
            }
            com.intellij.openapi.application.ReadAction.run<RuntimeException> {
                if (project.isDisposed || !file.isValid) return@run
                val psiFile = PsiManager.getInstance(project).findFile(file)
                if (psiFile != null) {
                    DaemonCodeAnalyzer.getInstance(project).restart(psiFile)
                }
            }
        }
    }

    private fun syncTypeInlays(editor: Editor, inlays: List<ProofTypeInlayHint>) {
        if (editor.isDisposed) return
        val document = editor.document
        val docChars = document.charsSequence
        val docLength = document.textLength
        val inlayModel = editor.inlayModel

        inlayModel.execute(true) {
            inlayModel.getInlineElementsInRange(0, docLength, ProofTypeInlayRenderer::class.java)
                .forEach { Disposer.dispose(it) }

            for (hint in inlays) {
                if (hint.offset < hint.name.length || hint.offset > docLength) continue
                // Verify the identifier still ends at hint.offset in case the user kept typing
                val identStart = hint.offset - hint.name.length
                if (docChars.subSequence(identStart, hint.offset).toString() != hint.name) continue
                inlayModel.addInlineElement(hint.offset, true, ProofTypeInlayRenderer(hint.text))
            }
        }
    }

    override fun dispose() {
        alarm.cancelAllRequests()
        resetClient()
        analysisByPath.clear()
    }

    companion object {
        fun getInstance(project: Project): ProofGoalService =
            project.getService(ProofGoalService::class.java)

        /**
         * Resolves inline inferred type hints (`: Real`, `: Proof[all_x > 0]`)
         * for implicit `take`/`let` bindings using the Lean goal contexts
         * already queried for each proof line.
         */
        internal fun computeTypeInlays(
            implicitBindings: List<ImplicitBindingSite>,
            goalsByLine: Map<Int, FormattedGoal>,
            maxProofLine: Int? = null
        ): List<ProofTypeInlayHint> {
            return implicitBindings.mapNotNull { site ->
                if (maxProofLine != null && site.proofLine > maxProofLine) return@mapNotNull null
                val rawGoals = goalsByLine[site.proofLine]?.rawLeanGoals ?: return@mapNotNull null
                val hintText = ProofGoalFormatter.extractBindingTypeHint(rawGoals, site.name)
                    ?: return@mapNotNull null
                ProofTypeInlayHint(
                    name = site.name,
                    proofLine = site.proofLine,
                    offset = site.insertOffset,
                    text = hintText
                )
            }
        }

        /**
         * Drops `✓ goals accomplished` annotations whenever the file has any
         * error diagnostic (severity 1). Lean's `$/lean/plainGoal` returns an
         * empty goal list on failed tactic lines, which would otherwise render
         * a misleading green `✓ goals accomplished` alongside a red error.
         *
         * For inner `let ... = { ... }` mini-proof lines, keeps `✓ sub-goal proved`
         * as long as no error occurs inside (or before) that sub-block (ignoring
         * the outer proof header's `unsolved goals` diagnostic while the rest of
         * the outer proof is still being written).
         */
        internal fun filterGoalsForDiagnostics(
            goalsByLine: Map<Int, FormattedGoal>,
            diagnostics: List<ProofDiagnostic>,
            subBlockRangesByLine: Map<Int, IntRange> = emptyMap(),
            headerProofLine: Int? = null
        ): Map<Int, FormattedGoal> {
            val errors = diagnostics.filter { it.severity == 1 }
            if (errors.isEmpty()) return goalsByLine
            return goalsByLine.filter { (line, goal) ->
                if (!goal.accomplished) return@filter true
                val subRange = subBlockRangesByLine[line] ?: return@filter false
                errors.none { err ->
                    val isOuterUnsolvedHeader = headerProofLine != null &&
                        err.line == headerProofLine &&
                        err.message.contains("unsolved goals", ignoreCase = true)
                    !isOuterUnsolvedHeader && (err.line in subRange || err.line < subRange.first)
                }
            }
        }
    }
}
