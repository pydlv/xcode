package org.giraffemail.xcode.intellij.lang

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ProofEnterHandlerTest {

    private fun applyEnter(docWithCaret: String): String {
        val caret = docWithCaret.indexOf('|')
        val doc = docWithCaret.removeRange(caret, caret + 1)
        val lineStart = doc.lastIndexOf('\n', caret - 1).let { if (it < 0) 0 else it + 1 }
        val lineEnd = doc.indexOf('\n', caret).let { if (it < 0) doc.length else it }
        val edit = ProofEnterHandler.computeEnterEdit(
            beforeCaretOnLine = doc.substring(lineStart, caret),
            afterCaretOnLine = doc.substring(caret, lineEnd),
            caretOffset = caret
        )
        assertNotNull("Expected ProofEnterHandler to produce an edit", edit)
        val updated = doc.substring(0, edit!!.replaceStart) + edit.replacement + doc.substring(edit.replaceEnd)
        return updated.substring(0, edit.newCaretOffset) + "|" + updated.substring(edit.newCaretOffset)
    }

    @Test
    fun `pressing Enter after opening brace indents next line by 4 spaces`() {
        val result = applyEnter("proof Demo(): Proof[True] {|\n}")
        assertEquals("proof Demo(): Proof[True] {\n    |\n}", result)
    }

    @Test
    fun `pressing Enter inside nested block preserves parent indent plus 4 spaces`() {
        val result = applyEnter("    forall (eps: Real) where (eps > 0) {|\n    }")
        assertEquals("    forall (eps: Real) where (eps > 0) {\n        |\n    }", result)
    }

    @Test
    fun `pressing Enter between empty braces splits and aligns closing brace`() {
        val result = applyEnter("    exists (N: Nat) {|}")
        assertEquals("    exists (N: Nat) {\n        |\n    }", result)
    }

    @Test
    fun `pressing Enter between spaced braces trims horizontal space before closing brace`() {
        val result = applyEnter("proof Demo(): Proof[True] {|  }")
        assertEquals("proof Demo(): Proof[True] {\n    |\n}", result)
    }

    @Test
    fun `pressing Enter on regular line delegates to default handler`() {
        val edit = ProofEnterHandler.computeEnterEdit(
            beforeCaretOnLine = "    take h: Proof[a == b]",
            afterCaretOnLine = "",
            caretOffset = 25
        )
        assertNull(edit)
    }
}
