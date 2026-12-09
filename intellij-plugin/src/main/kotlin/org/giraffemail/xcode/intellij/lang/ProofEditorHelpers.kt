package org.giraffemail.xcode.intellij.lang

import com.intellij.codeInsight.editorActions.BackspaceHandlerDelegate
import com.intellij.codeInsight.editorActions.enter.EnterHandlerDelegate
import com.intellij.codeInsight.editorActions.enter.EnterHandlerDelegateAdapter
import com.intellij.lang.BracePair
import com.intellij.lang.Commenter
import com.intellij.lang.PairedBraceMatcher
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiFile
import com.intellij.psi.tree.IElementType

class ProofBraceMatcher : PairedBraceMatcher {
    override fun getPairs(): Array<BracePair> = PAIRS
    override fun isPairedBracesAllowedBeforeType(lbraceType: IElementType, contextType: IElementType?): Boolean = true
    override fun getCodeConstructStart(file: PsiFile?, openingBraceOffset: Int): Int = openingBraceOffset

    companion object {
        private val PAIRS = arrayOf(
            BracePair(ProofTokenTypes.LPAREN, ProofTokenTypes.RPAREN, false),
            BracePair(ProofTokenTypes.LBRACKET, ProofTokenTypes.RBRACKET, false),
            BracePair(ProofTokenTypes.LBRACE, ProofTokenTypes.RBRACE, true)
        )
    }
}

class ProofCommenter : Commenter {
    override fun getLineCommentPrefix(): String = "//"
    override fun getBlockCommentPrefix(): String = "/*"
    override fun getBlockCommentSuffix(): String = "*/"
    override fun getCommentedBlockCommentPrefix(): String? = null
    override fun getCommentedBlockCommentSuffix(): String? = null
}

internal data class EnterIndentEdit(
    val replaceStart: Int,
    val replaceEnd: Int,
    val replacement: String,
    val newCaretOffset: Int
)

/**
 * Auto-indents when pressing Enter after `{` in `.proof` files (including
 * splitting `{|}` onto a properly indented block with the closing `}` aligned).
 */
class ProofEnterHandler : EnterHandlerDelegateAdapter() {

    override fun preprocessEnter(
        file: PsiFile,
        editor: Editor,
        caretOffset: Ref<Int>,
        caretAdvance: Ref<Int>,
        dataContext: DataContext,
        originalHandler: EditorActionHandler?
    ): EnterHandlerDelegate.Result {
        if (file !is ProofPsiFile) return EnterHandlerDelegate.Result.Continue
        val document = editor.document
        val offset = caretOffset.get()
        val lineNumber = document.getLineNumber(offset)
        val lineStart = document.getLineStartOffset(lineNumber)
        val lineEnd = document.getLineEndOffset(lineNumber)
        val beforeCaret = document.charsSequence.subSequence(lineStart, offset).toString()
        val afterCaret = document.charsSequence.subSequence(offset, lineEnd).toString()

        val edit = computeEnterEdit(beforeCaret, afterCaret, offset)
            ?: return EnterHandlerDelegate.Result.Continue

        document.replaceString(edit.replaceStart, edit.replaceEnd, edit.replacement)
        editor.caretModel.moveToOffset(edit.newCaretOffset)
        caretOffset.set(edit.newCaretOffset)
        return EnterHandlerDelegate.Result.Stop
    }

    companion object {
        private const val INDENT_STEP = "    "

        internal fun computeEnterEdit(
            beforeCaretOnLine: String,
            afterCaretOnLine: String,
            caretOffset: Int
        ): EnterIndentEdit? {
            if (!beforeCaretOnLine.trimEnd().endsWith("{")) return null
            val baseIndent = beforeCaretOnLine.takeWhile { it == ' ' || it == '\t' }
            val innerIndent = baseIndent + INDENT_STEP
            val trailingWsCount = afterCaretOnLine.takeWhile { it == ' ' || it == '\t' }.length
            val restAfterWs = afterCaretOnLine.substring(trailingWsCount)

            return if (restAfterWs.startsWith("}")) {
                val replacement = "\n$innerIndent\n$baseIndent"
                EnterIndentEdit(
                    replaceStart = caretOffset,
                    replaceEnd = caretOffset + trailingWsCount,
                    replacement = replacement,
                    newCaretOffset = caretOffset + 1 + innerIndent.length
                )
            } else {
                val replacement = "\n$innerIndent"
                EnterIndentEdit(
                    replaceStart = caretOffset,
                    replaceEnd = caretOffset + trailingWsCount,
                    replacement = replacement,
                    newCaretOffset = caretOffset + replacement.length
                )
            }
        }
    }
}

internal data class BackspaceIndentEdit(
    val deleteStart: Int,
    val deleteEnd: Int,
    val newCaretOffset: Int
)

/**
 * Smart Backspace for `.proof` files: pressing Backspace while positioned in
 * leading indentation removes the indentation and line break in one step,
 * moving the caret to the end of the previous line (matching IntelliJ's
 * standard smart-backspace behavior in Kotlin/Java editors).
 */
class ProofBackspaceHandler : BackspaceHandlerDelegate() {

    override fun beforeCharDeleted(c: Char, file: PsiFile, editor: Editor) {
        // Handled cleanly after the single character deletion in charDeleted.
    }

    override fun charDeleted(c: Char, file: PsiFile, editor: Editor): Boolean {
        if (file !is ProofPsiFile) return false
        if (c != ' ' && c != '\t') return false
        if (editor.selectionModel.hasSelection()) return false

        val document = editor.document
        val caretOffset = editor.caretModel.offset
        val lineNumber = document.getLineNumber(caretOffset)
        if (lineNumber <= 0) return false

        val lineStart = document.getLineStartOffset(lineNumber)
        val lineEnd = document.getLineEndOffset(lineNumber)
        val prevLineEnd = document.getLineEndOffset(lineNumber - 1)
        val beforeCaret = document.charsSequence.subSequence(lineStart, caretOffset).toString()
        val afterCaret = document.charsSequence.subSequence(caretOffset, lineEnd).toString()

        val edit = computeBackspaceEdit(
            deletedChar = c,
            beforeCaretOnLine = beforeCaret,
            afterCaretOnLine = afterCaret,
            prevLineEndOffset = prevLineEnd,
            caretOffset = caretOffset,
            lineEndOffset = lineEnd
        ) ?: return false

        document.deleteString(edit.deleteStart, edit.deleteEnd)
        editor.caretModel.moveToOffset(edit.newCaretOffset)
        return true
    }

    companion object {
        internal fun computeBackspaceEdit(
            deletedChar: Char,
            beforeCaretOnLine: String,
            afterCaretOnLine: String,
            prevLineEndOffset: Int,
            caretOffset: Int,
            lineEndOffset: Int
        ): BackspaceIndentEdit? {
            if (deletedChar != ' ' && deletedChar != '\t') return null
            if (beforeCaretOnLine.any { it != ' ' && it != '\t' }) return null

            // If the rest of the current line is also blank whitespace, delete the
            // entire blank line so no trailing spaces remain on the previous line.
            val deleteEnd = if (afterCaretOnLine.all { it == ' ' || it == '\t' }) {
                lineEndOffset
            } else {
                caretOffset
            }
            if (prevLineEndOffset >= deleteEnd) return null

            return BackspaceIndentEdit(
                deleteStart = prevLineEndOffset,
                deleteEnd = deleteEnd,
                newCaretOffset = prevLineEndOffset
            )
        }
    }
}
