package org.giraffemail.xcode.intellij.editor

import com.intellij.openapi.editor.EditorLinePainter
import com.intellij.openapi.editor.LineExtensionInfo
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import org.giraffemail.xcode.intellij.lang.ProofFileType
import org.giraffemail.xcode.intellij.settings.ProofSettingsState
import java.awt.Color
import java.awt.Font

/**
 * Renders end-of-line goal state annotations (e.g. `⊢ a + c == b + c` or
 * `✓ goals accomplished`) inline in `.proof` editors using IntelliJ's
 * [EditorLinePainter] API (works in both Community and Ultimate editions).
 */
class ProofEditorLinePainter : EditorLinePainter() {

    override fun getLineExtensions(
        project: Project,
        file: VirtualFile,
        lineNumber: Int
    ): Collection<LineExtensionInfo>? {
        if (file.fileType != ProofFileType.INSTANCE) return null
        if (!ProofSettingsState.getInstance().showGoalAnnotations) return null

        val analysis = ProofGoalService.getInstance(project).getAnalysis(file) ?: return null

        val goal = analysis.goalsByLine[lineNumber]
        if (goal != null) {
            val attrs = if (goal.accomplished) ACCOMPLISHED_ATTRS else GOAL_ATTRS
            return listOf(LineExtensionInfo("   ${goal.inlineText}", attrs))
        }

        val statusMsg = analysis.statusMessage
        if (statusMsg != null && analysis.statusLine == lineNumber) {
            return listOf(LineExtensionInfo("   // $statusMsg", STATUS_ATTRS))
        }

        return null
    }

    companion object {
        private val GOAL_ATTRS = TextAttributes(
            JBColor(Color(0x4E65B8), Color(0x8FA3E8)),
            null,
            null,
            null,
            Font.ITALIC
        )

        private val ACCOMPLISHED_ATTRS = TextAttributes(
            JBColor(Color(0x2E7D32), Color(0x6AAB73)),
            null,
            null,
            null,
            Font.ITALIC
        )

        private val STATUS_ATTRS = TextAttributes(
            JBColor.GRAY,
            null,
            null,
            null,
            Font.ITALIC
        )
    }
}
