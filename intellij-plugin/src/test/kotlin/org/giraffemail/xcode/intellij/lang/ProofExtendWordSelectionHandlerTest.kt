package org.giraffemail.xcode.intellij.lang

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProofExtendWordSelectionHandlerTest {

    private fun selectionSteps(docWithCaret: String): List<String> {
        val caret = docWithCaret.indexOf('|')
        assertTrue("Test input must contain '|' caret marker", caret >= 0)
        val doc = docWithCaret.removeRange(caret, caret + 1)
        return ProofExtendWordSelectionHandler.computeSelectionRanges(doc, caret)
            .map { range -> doc.substring(range.startOffset, range.endOffset) }
    }

    @Test
    fun `expanding selection inside Proof brackets steps through call, inner expression, brackets, Proof cast, RHS, statement, and block`() {
        val doc = """
            proof Exercise08(): Proof[forall (x: Real) { x == x }] {
                let fact1 = all_n_gt_N as Proof[Real(al|l_n) >= Real(N)];
                solve by arithmetic [fact1];
            }
        """.trimIndent()

        val steps = selectionSteps(doc)
        assertEquals(
            listOf(
                "all_n",
                "(all_n)",
                "Real(all_n)",
                "Real(all_n) >= Real(N)",
                "[Real(all_n) >= Real(N)]",
                "Proof[Real(all_n) >= Real(N)]",
                "all_n_gt_N as Proof[Real(all_n) >= Real(N)]",
                "let fact1 = all_n_gt_N as Proof[Real(all_n) >= Real(N)]",
                "let fact1 = all_n_gt_N as Proof[Real(all_n) >= Real(N)];",
                "let fact1 = all_n_gt_N as Proof[Real(all_n) >= Real(N)];\n    solve by arithmetic [fact1];",
                "{\n    let fact1 = all_n_gt_N as Proof[Real(all_n) >= Real(N)];\n    solve by arithmetic [fact1];\n}",
                doc.removeRange(doc.indexOf('|'), doc.indexOf('|') + 1)
            ),
            steps
        )
    }

    @Test
    fun `expanding selection on operator inside Proof brackets immediately selects inner expression next`() {
        val doc = """
            proof P(): Proof[Real(a) >|= Real(b)] {
                solve by arithmetic;
            }
        """.trimIndent()

        val steps = selectionSteps(doc)
        assertEquals(">=", steps[0])
        assertEquals("Real(a) >= Real(b)", steps[1])
        assertEquals("[Real(a) >= Real(b)]", steps[2])
        assertEquals("Proof[Real(a) >= Real(b)]", steps[3])
    }

    @Test
    fun `expanding selection inside nested multiline quantifiers expands one quantifier level at a time`() {
        val doc = """
            proof Exercise08(): Proof[
                forall (x: Real) {
                    exists (N: Nat) {
                        forall (n: Nat) where (n >= N) {
                            Real(n|) >= x
                        }
                    }
                }
            ] {
                take x;
            }
        """.trimIndent()

        val steps = selectionSteps(doc)
        assertTrue(steps.contains("n"))
        assertTrue(steps.contains("Real(n)"))
        assertTrue(steps.contains("Real(n) >= x"))
        assertTrue(steps.contains("forall (n: Nat) where (n >= N) {\n                Real(n) >= x\n            }"))
        assertTrue(
            steps.contains(
                "exists (N: Nat) {\n            forall (n: Nat) where (n >= N) {\n                Real(n) >= x\n            }\n        }"
            )
        )
        assertTrue(steps.any { it.startsWith("Proof[") && it.endsWith("]") })
    }

    @Test
    fun `expanding selection handles dotted member calls and comma-separated lists`() {
        val doc = """
            proof P(a: Nat, b: Re|al): Proof[a == a] {
                goal.rewr|ite(ha);
            }
        """.trimIndent().replace("rewr|ite", "rewrite")

        val paramSteps = selectionSteps(doc)
        assertEquals("Real", paramSteps[0])
        assertEquals("b: Real", paramSteps[1])
        assertEquals("a: Nat, b: Real", paramSteps[2])
        assertEquals("(a: Nat, b: Real)", paramSteps[3])
        assertEquals("P(a: Nat, b: Real)", paramSteps[4])

        val callDoc = """
            proof P(): Proof[1 == 1] {
                goal.rewr|ite(ha);
            }
        """.trimIndent()
        val callSteps = selectionSteps(callDoc)
        assertEquals("rewrite", callSteps[0])
        assertEquals("goal.rewrite", callSteps[1])
        assertEquals("goal.rewrite(ha)", callSteps[2])
        assertEquals("goal.rewrite(ha);", callSteps[3])
    }

    @Test
    fun `expanding selection ignores brackets inside comments and still works with incomplete code`() {
        val doc = """
            // unmatched [ in comment
            proof P(): Proof[Real(n) >= 0] {
                let fact1 = h as Proof[Real(n|) >= 0
        """.trimIndent()

        val steps = selectionSteps(doc)
        assertEquals("n", steps[0])
        assertEquals("(n)", steps[1])
        assertEquals("Real(n)", steps[2])
    }

    @Test
    fun `expanding selection from prefix identifier selects full call or Proof brackets`() {
        val doc = """
            proof P(): Proof[1 == 1] {
                let h = x as Pro|of[Re|al(a) >= 0];
            }
        """.trimIndent().replace("Re|al", "Real")

        val proofSteps = selectionSteps(doc)
        assertEquals("Proof", proofSteps[0])
        assertEquals("Proof[Real(a) >= 0]", proofSteps[1])
        assertEquals("x as Proof[Real(a) >= 0]", proofSteps[2])

        val nestedCallDoc = """
            proof P(): Proof[1 == 1] {
                goal.rewrite(abs_of_pos(one_div_pos.mp|r(xPos)));
            }
        """.trimIndent()
        val callSteps = selectionSteps(nestedCallDoc)
        assertEquals("mpr", callSteps[0])
        assertEquals("one_div_pos.mpr", callSteps[1])
        assertEquals("one_div_pos.mpr(xPos)", callSteps[2])
        assertEquals("(one_div_pos.mpr(xPos))", callSteps[3])
        assertEquals("abs_of_pos(one_div_pos.mpr(xPos))", callSteps[4])
    }
}
