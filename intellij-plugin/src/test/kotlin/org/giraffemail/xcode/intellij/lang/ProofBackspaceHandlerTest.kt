package org.giraffemail.xcode.intellij.lang

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ProofBackspaceHandlerTest {

    private fun applyBackspace(docWithCaret: String): String {
        val initialCaret = docWithCaret.indexOf('|')
        val docBefore = docWithCaret.removeRange(initialCaret, initialCaret + 1)
        val deletedChar = docBefore[initialCaret - 1]
        // Simulate IntelliJ deleting the single character before invoking charDeleted
        val docAfterChar = docBefore.removeRange(initialCaret - 1, initialCaret)
        val caret = initialCaret - 1

        val lineStart = docAfterChar.lastIndexOf('\n', caret - 1).let { if (it < 0) 0 else it + 1 }
        val lineEnd = docAfterChar.indexOf('\n', caret).let { if (it < 0) docAfterChar.length else it }
        val prevLineEnd = (lineStart - 1).coerceAtLeast(0)

        val edit = ProofBackspaceHandler.computeBackspaceEdit(
            deletedChar = deletedChar,
            beforeCaretOnLine = docAfterChar.substring(lineStart, caret),
            afterCaretOnLine = docAfterChar.substring(caret, lineEnd),
            prevLineEndOffset = prevLineEnd,
            caretOffset = caret,
            lineEndOffset = lineEnd
        )
        assertNotNull("Expected ProofBackspaceHandler to produce an edit", edit)
        val updated = docAfterChar.removeRange(edit!!.deleteStart, edit.deleteEnd)
        return updated.substring(0, edit.newCaretOffset) + "|" + updated.substring(edit.newCaretOffset)
    }

    @Test
    fun `pressing Backspace on empty indented line removes line and moves to previous line end`() {
        val result = applyBackspace("    take allN;\n    |\n}")
        assertEquals("    take allN;|\n}", result)
    }

    @Test
    fun `pressing Backspace at start of indented statement joins it to previous line end`() {
        val result = applyBackspace("    take allN;\n    |goal.rewrite(hf);")
        assertEquals("    take allN;|goal.rewrite(hf);", result)
    }

    @Test
    fun `pressing Backspace with single space indent removes line cleanly`() {
        val result = applyBackspace("    take allN;\n |\n}")
        assertEquals("    take allN;|\n}", result)
    }

    @Test
    fun `pressing Backspace on blank line with trailing spaces removes trailing spaces too`() {
        val result = applyBackspace("    take allN;\n    |  \n}")
        assertEquals("    take allN;|\n}", result)
    }

    @Test
    fun `pressing Backspace after code token delegates to default handler`() {
        val edit = ProofBackspaceHandler.computeBackspaceEdit(
            deletedChar = ' ',
            beforeCaretOnLine = "    take",
            afterCaretOnLine = "allN;",
            prevLineEndOffset = 10,
            caretOffset = 19,
            lineEndOffset = 24
        )
        assertNull(edit)
    }
}
