package org.giraffemail.xcode.intellij.editor

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.util.Alarm
import org.giraffemail.xcode.intellij.lean.LeanLspClient
import org.giraffemail.xcode.intellij.lean.LeanServerCommand
import org.giraffemail.xcode.intellij.lean.LeanToolchainLocator
import org.giraffemail.xcode.intellij.settings.ProofSettingsState
import org.giraffemail.xcode.proofparser.FormattedGoal
import org.giraffemail.xcode.proofparser.ProofGoalFormatter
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
    val diagnostics: List<ProofDiagnostic> = emptyList(),
    val statusLine: Int? = null,
    val statusMessage: String? = null
)

/**
 * Project-level coordinator that debounces edits to `.proof` files, transpiles
 * them into Lean 4 with source maps, queries Lean's `$/lean/plainGoal` for
 * every proof step, formats goals back into `.proof` syntax, and notifies open
 * editors to repaint inline annotations and diagnostics.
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

    fun scheduleAnalysis(file: VirtualFile, text: String, delayMs: Int = 350) {
        if (project.isDisposed) return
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

        val preamble = if (settings.useCoreLeanPreamble && (serverCmd == null || !serverCmd.isLakeProject)) {
            ProofToLeanBridge.CORE_LEAN_PREAMBLE
        } else {
            ""
        }

        val mapped = try {
            ProofToLeanBridge.transpile(proofText, preamble = preamble)
        } catch (ex: ProofSyntaxException) {
            updateAnalysis(
                file,
                ProofFileAnalysis(
                    diagnostics = listOf(
                        ProofDiagnostic(
                            line = ex.line,
                            column = ex.column,
                            severity = 1,
                            message = ex.reason
                        )
                    )
                )
            )
            return
        }

        if (serverCmd == null) {
            updateAnalysis(
                file,
                ProofFileAnalysis(
                    statusLine = mapped.headerProofLine,
                    statusMessage = "Lean 4 not found — run :intellij-plugin:downloadLean or configure path in Settings"
                )
            )
            return
        }

        try {
            // Clear stale diagnostics from any previous toolchain while Lean elaborates
            if (analysisByPath[file.path]?.goalsByLine.isNullOrEmpty()) {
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
            for (mapping in mapped.lineMappings) {
                if (project.isDisposed) return
                val rawGoals = try {
                    client.queryPlainGoal(virtualLeanUri, mapping.leanEndLine, mapping.leanEndColumn)
                } catch (e: Exception) {
                    logger.debug("$/lean/plainGoal query failed at line ${mapping.leanEndLine}", e)
                    null
                }
                if (rawGoals != null) {
                    goalsByLine[mapping.proofLine] = ProofGoalFormatter.formatGoals(rawGoals)
                }
            }

            val leanDiagnostics = client.getDiagnostics(virtualLeanUri).map { diag ->
                ProofDiagnostic(
                    line = mapped.leanLineToProofLine(diag.line),
                    column = diag.startCharacter,
                    severity = diag.severity,
                    message = diag.message
                )
            }

            updateAnalysis(
                file,
                ProofFileAnalysis(
                    goalsByLine = goalsByLine,
                    diagnostics = leanDiagnostics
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
            com.intellij.openapi.application.ReadAction.run<RuntimeException> {
                if (project.isDisposed || !file.isValid) return@run
                val document = FileDocumentManager.getInstance().getDocument(file)
                if (document != null) {
                    EditorFactory.getInstance().getEditors(document, project).forEach { editor ->
                        editor.contentComponent.repaint()
                    }
                }
                val psiFile = PsiManager.getInstance(project).findFile(file)
                if (psiFile != null) {
                    DaemonCodeAnalyzer.getInstance(project).restart(psiFile)
                }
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
    }
}
