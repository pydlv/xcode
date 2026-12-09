package org.giraffemail.xcode.intellij.editor

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.ExternalAnnotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import org.giraffemail.xcode.intellij.lang.ProofPsiFile
import org.giraffemail.xcode.proofparser.ProofSyntaxException
import org.giraffemail.xcode.proofparser.ProofToLeanBridge

/**
 * Surfaces both `.proof` syntax errors (immediately via ANTLR `ProofParser`)
 * and Lean 4 diagnostics (mapped back from `textDocument/publishDiagnostics`)
 * as editor squiggles.
 */
class ProofExternalAnnotator : ExternalAnnotator<ProofExternalAnnotator.Input, List<ProofDiagnostic>>() {

    data class Input(
        val project: Project,
        val file: VirtualFile,
        val text: String
    )

    override fun collectInformation(file: PsiFile): Input? {
        if (file !is ProofPsiFile) return null
        val vFile = file.virtualFile ?: return null
        return Input(file.project, vFile, file.text)
    }

    override fun doAnnotate(collectedInfo: Input?): List<ProofDiagnostic> {
        if (collectedInfo == null || collectedInfo.project.isDisposed) return emptyList()

        // Fast synchronous check for `.proof` syntax errors
        try {
            ProofToLeanBridge.transpile(collectedInfo.text)
        } catch (ex: ProofSyntaxException) {
            return listOf(
                ProofDiagnostic(
                    line = ex.line,
                    column = ex.column,
                    severity = 1,
                    message = ex.reason
                )
            )
        }

        // Return cached diagnostics from Lean 4 LSP (updated asynchronously by ProofGoalService)
        return ProofGoalService.getInstance(collectedInfo.project)
            .getAnalysis(collectedInfo.file)
            ?.diagnostics
            .orEmpty()
    }

    override fun apply(file: PsiFile, annotationResult: List<ProofDiagnostic>, holder: AnnotationHolder) {
        if (annotationResult.isEmpty()) return
        val document = FileDocumentManager.getInstance().getDocument(file.virtualFile ?: return) ?: return
        if (document.lineCount == 0) return

        for (diag in annotationResult) {
            val line = diag.line.coerceIn(0, document.lineCount - 1)
            val lineStart = document.getLineStartOffset(line)
            val lineEnd = document.getLineEndOffset(line)
            val range = if (lineStart < lineEnd) {
                val trimmedStart = skipLeadingWhitespace(document.charsSequence, lineStart, lineEnd)
                TextRange(trimmedStart, lineEnd)
            } else {
                TextRange(lineStart, lineStart)
            }

            val severity = when (diag.severity) {
                1 -> HighlightSeverity.ERROR
                2 -> HighlightSeverity.WARNING
                3 -> HighlightSeverity.WEAK_WARNING
                else -> HighlightSeverity.INFORMATION
            }

            holder.newAnnotation(severity, diag.message)
                .range(range)
                .create()
        }
    }

    private fun skipLeadingWhitespace(seq: CharSequence, start: Int, end: Int): Int {
        var i = start
        while (i < end && seq[i].isWhitespace()) i++
        return if (i < end) i else start
    }
}
