package org.giraffemail.xcode.intellij.editor

import com.intellij.lang.documentation.AbstractDocumentationProvider
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import org.giraffemail.xcode.intellij.lang.ProofTokenTypes

/**
 * Provides mouse-hover and Quick Documentation (`Ctrl+Q` / `F1`) tooltips for
 * `.proof` identifiers, types, and built-in functions by forwarding hover
 * queries to Lean 4's LSP `textDocument/hover` and formatting results back
 * into `.proof` syntax.
 */
class ProofDocumentationProvider : AbstractDocumentationProvider() {

    private data class HoverQuery(
        val project: Project,
        val file: VirtualFile,
        val proofLine: Int,
        val identifier: String,
        val occurrenceIndex: Int
    )

    override fun getCustomDocumentationElement(
        editor: Editor,
        file: PsiFile,
        contextElement: PsiElement?,
        targetOffset: Int
    ): PsiElement? {
        if (contextElement != null && isHoverableToken(contextElement)) {
            return contextElement
        }
        if (targetOffset > 0) {
            val prev = file.findElementAt(targetOffset - 1)
            if (prev != null && isHoverableToken(prev)) {
                return prev
            }
        }
        return null
    }

    override fun generateHoverDoc(element: PsiElement, originalElement: PsiElement?): String? =
        lookupHover(element)

    override fun generateDoc(element: PsiElement?, originalElement: PsiElement?): String? =
        element?.let { lookupHover(it) }

    private fun lookupHover(element: PsiElement): String? {
        val query = ReadAction.compute<HoverQuery?, RuntimeException> {
            if (!element.isValid || !isHoverableToken(element)) return@compute null
            val psiFile = element.containingFile ?: return@compute null
            val project = psiFile.project
            if (project.isDisposed) return@compute null
            val vFile = psiFile.virtualFile ?: return@compute null
            if (!vFile.isValid || !vFile.isInLocalFileSystem) return@compute null
            val document = PsiDocumentManager.getInstance(project).getDocument(psiFile) ?: return@compute null
            val startOffset = element.textRange?.startOffset ?: return@compute null
            if (startOffset < 0 || startOffset > document.textLength) return@compute null

            val proofLine = document.getLineNumber(startOffset)
            val lineStart = document.getLineStartOffset(proofLine)
            val identifier = element.text
            if (identifier.isNullOrBlank()) return@compute null

            val prefix = document.charsSequence.subSequence(lineStart, startOffset).toString()
            val occurrenceIndex = countWordOccurrences(prefix, identifier)
            HoverQuery(
                project = project,
                file = vFile,
                proofLine = proofLine,
                identifier = identifier,
                occurrenceIndex = occurrenceIndex
            )
        } ?: return null

        return ProofGoalService.getInstance(query.project).queryHoverHtml(
            file = query.file,
            proofLine = query.proofLine,
            identifier = query.identifier,
            occurrenceIndex = query.occurrenceIndex
        )
    }

    private fun isHoverableToken(element: PsiElement): Boolean {
        val type = element.node?.elementType ?: return false
        return type == ProofTokenTypes.IDENTIFIER ||
            type == ProofTokenTypes.BUILTIN_TYPE ||
            type == ProofTokenTypes.BUILTIN_FN
    }

    companion object {
        internal fun countWordOccurrences(prefix: String, identifier: String): Int {
            if (identifier.isEmpty() || prefix.length < identifier.length) return 0
            var count = 0
            var searchFrom = 0
            while (searchFrom <= prefix.length - identifier.length) {
                val idx = prefix.indexOf(identifier, searchFrom)
                if (idx < 0) break
                val beforeOk = idx == 0 || !isIdentChar(prefix[idx - 1])
                val afterIdx = idx + identifier.length
                val afterOk = afterIdx >= prefix.length || !isIdentChar(prefix[afterIdx])
                if (beforeOk && afterOk) count++
                searchFrom = idx + 1
            }
            return count
        }

        private fun isIdentChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '\''
    }
}
