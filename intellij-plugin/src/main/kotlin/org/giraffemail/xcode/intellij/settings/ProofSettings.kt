package org.giraffemail.xcode.intellij.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.options.Configurable
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import org.giraffemail.xcode.intellij.lean.LeanToolchainLocator
import javax.swing.JComponent
import javax.swing.JPanel

@State(
    name = "XcodeProofSettings",
    storages = [Storage("xcodeProofSettings.xml")]
)
class ProofSettingsState : PersistentStateComponent<ProofSettingsState> {
    var leanExecutablePath: String = ""
    var lakeWorkspacePath: String = ""
    var useCoreLeanPreamble: Boolean = true
    var showGoalAnnotations: Boolean = true
    var showInlayTypeHints: Boolean = true

    override fun getState(): ProofSettingsState = this

    override fun loadState(state: ProofSettingsState) {
        this.leanExecutablePath = state.leanExecutablePath
        this.lakeWorkspacePath = state.lakeWorkspacePath
        this.useCoreLeanPreamble = state.useCoreLeanPreamble
        this.showGoalAnnotations = state.showGoalAnnotations
        this.showInlayTypeHints = state.showInlayTypeHints
    }

    companion object {
        fun getInstance(): ProofSettingsState =
            ApplicationManager.getApplication().getService(ProofSettingsState::class.java)
    }
}

class ProofSettingsConfigurable : Configurable {
    private var leanPathField: JBTextField? = null
    private var lakeWorkspaceField: JBTextField? = null
    private var preambleCheckBox: JBCheckBox? = null
    private var annotationsCheckBox: JBCheckBox? = null
    private var inlayHintsCheckBox: JBCheckBox? = null
    private var detectedLabel: JBLabel? = null
    private var panel: JPanel? = null

    override fun getDisplayName(): String = "Proof Language (xcode)"

    override fun createComponent(): JComponent {
        val pathField = JBTextField()
        pathField.emptyText.text = "Auto-detect (lake serve / xcode.lean.path / ~/.gradle/xcode-lean / ~/.elan/bin / PATH)"
        val workspaceField = JBTextField()
        workspaceField.emptyText.text = "Optional: folder with lakefile.toml / lakefile.lean (for import Mathlib)"
        val preambleBox = JBCheckBox("Prepend core Lean 4 compatibility preamble (ℕ/ℤ aliases) for files without imports")
        val annotationsBox = JBCheckBox("Show end-of-line goal state annotations")
        val inlayHintsBox = JBCheckBox("Show inline type hints for implicit take/let bindings")
        val detected = JBLabel()

        leanPathField = pathField
        lakeWorkspaceField = workspaceField
        preambleCheckBox = preambleBox
        annotationsCheckBox = annotationsBox
        inlayHintsCheckBox = inlayHintsBox
        detectedLabel = detected

        reset()

        val built = FormBuilder.createFormBuilder()
            .addLabeledComponent(JBLabel("Lean / Lake executable:"), pathField, 1, false)
            .addLabeledComponent(JBLabel("Lake workspace directory:"), workspaceField, 1, false)
            .addComponent(preambleBox, 1)
            .addComponent(annotationsBox, 1)
            .addComponent(inlayHintsBox, 1)
            .addLabeledComponent(JBLabel("Detected toolchain:"), detected, 4, false)
            .addComponentFillVertically(JPanel(), 0)
            .panel
        panel = built
        return built
    }

    override fun isModified(): Boolean {
        val state = ProofSettingsState.getInstance()
        return (leanPathField?.text?.trim() ?: "") != state.leanExecutablePath ||
            (lakeWorkspaceField?.text?.trim() ?: "") != state.lakeWorkspacePath ||
            (preambleCheckBox?.isSelected ?: true) != state.useCoreLeanPreamble ||
            (annotationsCheckBox?.isSelected ?: true) != state.showGoalAnnotations ||
            (inlayHintsCheckBox?.isSelected ?: true) != state.showInlayTypeHints
    }

    override fun apply() {
        val state = ProofSettingsState.getInstance()
        state.leanExecutablePath = leanPathField?.text?.trim() ?: ""
        state.lakeWorkspacePath = lakeWorkspaceField?.text?.trim() ?: ""
        state.useCoreLeanPreamble = preambleCheckBox?.isSelected ?: true
        state.showGoalAnnotations = annotationsCheckBox?.isSelected ?: true
        state.showInlayTypeHints = inlayHintsCheckBox?.isSelected ?: true
        refreshDetectedLabel()

        // Re-analyze any currently open `.proof` files with the updated toolchain settings
        com.intellij.openapi.project.ProjectManager.getInstance().openProjects.forEach { project ->
            if (project.isDisposed) return@forEach
            val service = org.giraffemail.xcode.intellij.editor.ProofGoalService.getInstance(project)
            val openProofFiles = com.intellij.openapi.application.ReadAction.compute<List<Pair<com.intellij.openapi.vfs.VirtualFile, String>>, RuntimeException> {
                if (project.isDisposed) return@compute emptyList()
                com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFiles
                    .filter { it.isValid && it.fileType == org.giraffemail.xcode.intellij.lang.ProofFileType.INSTANCE }
                    .mapNotNull { file ->
                        val text = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getDocument(file)?.text
                            ?: return@mapNotNull null
                        file to text
                    }
            }
            service.resetAndReanalyze(openProofFiles)
        }
    }

    override fun reset() {
        val state = ProofSettingsState.getInstance()
        leanPathField?.text = state.leanExecutablePath
        lakeWorkspaceField?.text = state.lakeWorkspacePath
        preambleCheckBox?.isSelected = state.useCoreLeanPreamble
        annotationsCheckBox?.isSelected = state.showGoalAnnotations
        inlayHintsCheckBox?.isSelected = state.showInlayTypeHints
        refreshDetectedLabel()
    }

    private fun refreshDetectedLabel() {
        val custom = leanPathField?.text?.trim().orEmpty()
        val lakeDir = lakeWorkspaceField?.text?.trim().orEmpty()
        val found = LeanToolchainLocator.locate(
            projectBaseDir = null,
            fileDir = null,
            customExecutablePath = custom,
            configuredLakeWorkspacePath = lakeDir
        )
        detectedLabel?.text = if (found != null) {
            "${found.command.joinToString(" ")} (cwd: ${found.workingDir.path})"
        } else {
            "Not found — run './gradlew :intellij-plugin:downloadLean' or install elan"
        }
    }

    override fun disposeUIResources() {
        panel = null
        leanPathField = null
        lakeWorkspaceField = null
        preambleCheckBox = null
        annotationsCheckBox = null
        detectedLabel = null
    }
}
