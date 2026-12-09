package org.giraffemail.xcode.proofparser

import org.giraffemail.xcode.leanparser.LeanGenerator
import org.giraffemail.xcode.leanparser.LeanParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProofToLeanBridgeTest {

    @Test
    fun `transpile maps header and statements to exact Lean lines`() {
        val proof = """
            // Leading comment
            proof AddRightCongr(
                a: Nat,
                b: Nat,
                h: Proof[a == b]
            ): Proof[forall (c: Nat) { a + c == b + c }] {
                take c: Nat
                goal.rewrite(h)
                goal.simplify()
            }
        """.trimIndent()

        val result = ProofToLeanBridge.transpile(proof)

        // Generated Lean matches LeanGenerator byte-for-byte
        val expectedLean = LeanGenerator().generateWithNativeMetadata(
            ProofParser.parseWithNativeMetadata(proof, emptyList())
        ).code
        assertEquals(expectedLean, result.leanCode)

        // Header `{` is on 0-indexed line 5; statements on lines 6, 7, 8
        assertEquals(5, result.headerProofLine)
        assertEquals(4, result.lineMappings.size)

        // Header mapping: lines 0..4 in Lean (`theorem AddRightCongr\n    (a : ℕ)\n    (b : ℕ)\n    (h : a = b) :\n    ∀ c : ℕ, a + c = b + c := by`)
        assertTrue(result.lineMappings[0].isHeader)
        assertEquals(5, result.lineMappings[0].proofLine)
        assertEquals(0, result.lineMappings[0].leanStartLine)
        assertEquals(4, result.lineMappings[0].leanEndLine)
        assertTrue(result.leanCode.lines()[4].endsWith(":= by"))

        // take c: Nat -> line 5 (`  intro (c : ℕ)`)
        assertEquals(6, result.lineMappings[1].proofLine)
        assertEquals(5, result.lineMappings[1].leanStartLine)
        assertEquals(5, result.lineMappings[1].leanEndLine)

        // goal.rewrite(h) -> line 6 (`  rewrite [h]`)
        assertEquals(7, result.lineMappings[2].proofLine)
        assertEquals(6, result.lineMappings[2].leanStartLine)
        assertEquals(6, result.lineMappings[2].leanEndLine)

        // goal.simplify() -> line 7 (`  simp`)
        assertEquals(8, result.lineMappings[3].proofLine)
        assertEquals(7, result.lineMappings[3].leanStartLine)
        assertEquals(7, result.lineMappings[3].leanEndLine)

        // Reverse mapping maps Lean lines back to `.proof` lines
        assertEquals(6, result.leanLineToProofLine(5))
        assertEquals(7, result.leanLineToProofLine(6))
        assertEquals(8, result.leanLineToProofLine(7))
        assertEquals(5, result.leanLineToProofLine(0))
    }

    @Test
    fun `transpile shifts Lean line numbers by preamble length and handles multiline witness`() {
        val proof = """
            proof WitnessDemo(eps: Real): Proof[exists (N: Nat) { Real(N) > eps }] {
                take N = ceil(1 / eps) + 1
                solve by arithmetic
            }
        """.trimIndent()

        val result = ProofToLeanBridge.transpile(proof, preamble = ProofToLeanBridge.CORE_LEAN_PREAMBLE)

        assertEquals(2, result.preambleLineCount)
        assertTrue(result.leanCode.startsWith("abbrev ℕ := Nat\nabbrev ℤ := Int\n"))

        // Header spans Lean lines 2..4 (`theorem WitnessDemo\n    (eps : ℝ) :\n    ∃ N : ℕ, ... := by`)
        assertEquals(2, result.lineMappings[0].leanStartLine)
        assertEquals(4, result.lineMappings[0].leanEndLine)

        // Named witness emits 2 Lean lines (`let N := ...` and `use N`) on Lean lines 5..6
        assertEquals(1, result.lineMappings[1].proofLine)
        assertEquals(5, result.lineMappings[1].leanStartLine)
        assertEquals(6, result.lineMappings[1].leanEndLine)
        assertEquals(1, result.leanLineToProofLine(5))
        assertEquals(1, result.leanLineToProofLine(6))

        // `solve by arithmetic` is on Lean line 7
        assertEquals(2, result.lineMappings[2].proofLine)
        assertEquals(7, result.lineMappings[2].leanStartLine)
        assertEquals(7, result.lineMappings[2].leanEndLine)
    }

    @Test
    fun `transpile throws ProofSyntaxException with 0-indexed coordinates on invalid syntax`() {
        val badProof = "proof Broken(): Proof[1 == 1] {\n    not a valid statement\n}"
        val ex = assertFailsWith<ProofSyntaxException> {
            ProofToLeanBridge.transpile(badProof)
        }
        assertEquals(1, ex.line)
    }

    @Test
    fun `LeanParser parseExpression handles parenthesized quantifiers from Lean pretty printer`() {
        val expr = LeanParser.parseExpression("∀ (n : ℕ), n + 0 = n")
        assertNotNull(expr)
        assertEquals("forall (n: Nat) { n + 0 == n }", ProofGenerator().generateWithNativeMetadata(expr).code)

        val multiBinder = LeanParser.parseExpression("∀ (a b : ℕ), a + b = b + a")
        assertNotNull(multiBinder)
        assertEquals("forall (a: Nat) { forall (b: Nat) { a + b == b + a } }", ProofGenerator().generateWithNativeMetadata(multiBinder).code)
    }

    @Test
    fun `LeanParser parseExpression returns null quietly for unsupported Lean syntax`() {
        assertNull(LeanParser.parseExpression("P ∧ Q → Q ∧ P"))
        assertNull(LeanParser.parseExpression(""))
    }

    @Test
    fun `ProofGoalFormatter transpiles plain goals into Proof syntax`() {
        val formatted = ProofGoalFormatter.formatGoals(
            listOf("a b : ℕ\nh : a = b\n⊢ ∀ (c : ℕ), a + c = b + c")
        )
        assertEquals("⊢ forall (c: Nat) { a + c == b + c }", formatted.inlineText)
        assertTrue(formatted.transpiledToProof)
        assertFalse(formatted.accomplished)
    }

    @Test
    fun `ProofGoalFormatter handles accomplished goals and multiple goals`() {
        val done = ProofGoalFormatter.formatGoals(emptyList())
        assertEquals("✓ goals accomplished", done.inlineText)
        assertTrue(done.accomplished)

        val multi = ProofGoalFormatter.formatGoals(
            listOf("n : ℕ\n⊢ n + 0 = n", "n : ℕ\n⊢ 0 + n = n")
        )
        assertEquals("⊢ n + 0 == n (+1 more)", multi.inlineText)
        assertTrue(multi.transpiledToProof)
    }

    @Test
    fun `ProofGoalFormatter falls back gracefully to raw Lean target for unsupported constructs`() {
        val fallback = ProofGoalFormatter.formatGoals(
            listOf("P Q : Prop\n⊢ P ∧ Q → Q ∧ P")
        )
        assertEquals("⊢ P ∧ Q → Q ∧ P", fallback.inlineText)
        assertFalse(fallback.transpiledToProof)
        assertFalse(fallback.accomplished)
    }

    @Test
    fun `import def where and abs round-trip losslessly between Proof and Lean`() {
        val proof = """
            import Mathlib

            def SeqLim(a: (Nat) => Real, L: Real): Prop =
                forall (eps: Real) where (eps > 0) {
                    exists (N: Nat) {
                        forall (n: Nat) where (n >= N) {
                            abs(a(n) - L) < eps
                        }
                    }
                }

            proof OneOverNLimZero(
                a: (Nat) => Real,
                ha: Proof[forall (n: Nat) { a(n) == 1 / Real(n) }]
            ): Proof[SeqLim(a, 0)] {
                goal.rewrite(SeqLim)
            }
        """.trimIndent()

        val ast = ProofParser.parseWithNativeMetadata(proof, emptyList())
        val lean = LeanGenerator().generateWithNativeMetadata(ast).code
        val expectedLean = """
            import Mathlib

            def SeqLim (a : ℕ → ℝ) (L : ℝ) : Prop :=
              ∀ eps : ℝ, eps > 0 → ∃ N : ℕ, ∀ n : ℕ, n ≥ N → |a n - L| < eps

            theorem OneOverNLimZero
                (a : ℕ → ℝ)
                (ha : ∀ n : ℕ, a n = 1 / (↑n : ℝ)) :
                SeqLim a 0 := by
              rewrite [SeqLim]
        """.trimIndent()
        assertEquals(expectedLean, lean)

        // Round-trip Lean -> AST -> Proof
        val reparsedAst = LeanParser.parseWithNativeMetadata(lean, emptyList())
        val regeneratedProof = ProofGenerator().generateWithNativeMetadata(reparsedAst).code
        assertEquals(proof, regeneratedProof)

        // Bridge skips CORE_LEAN_PREAMBLE when imports are present so `import` stays on line 0
        val mapped = ProofToLeanBridge.transpile(proof, preamble = ProofToLeanBridge.CORE_LEAN_PREAMBLE)
        assertEquals(0, mapped.preambleLineCount)
        assertEquals(expectedLean, mapped.leanCode)
        assertEquals(0, mapped.leanLineToProofLine(0)) // import line
        assertEquals(2, mapped.leanLineToProofLine(2)) // def line
    }

    @Test
    fun `ProofGoalFormatter transpiles Lean implication and abs goals back into Proof syntax`() {
        val goalWithAbs = ProofGoalFormatter.formatGoals(
            listOf("a : ℕ → ℝ\neps : ℝ\n⊢ |a n - 0| < eps")
        )
        assertEquals("⊢ abs(a(n) - 0) < eps", goalWithAbs.inlineText)
        assertTrue(goalWithAbs.transpiledToProof)

        val goalWithWhere = ProofGoalFormatter.formatGoals(
            listOf("⊢ ∀ (eps : ℝ), eps > 0 → ∃ (N : ℕ), ∀ (n : ℕ), n ≥ N → |a n - 0| < eps")
        )
        assertEquals(
            "⊢ forall (eps: Real) where (eps > 0) { exists (N: Nat) { forall (n: Nat) where (n >= N) { abs(a(n) - 0) < eps } } }",
            goalWithWhere.inlineText
        )
        assertTrue(goalWithWhere.transpiledToProof)

        val standaloneWhere = ProofGoalFormatter.formatGoals(
            listOf("⊢ eps > 0 → ∃ N, ∀ n ≥ N, |a n - 0| < eps")
        )
        assertEquals(
            "⊢ where (eps > 0) { exists (N) { forall (n) where (n >= N) { abs(a(n) - 0) < eps } } }",
            standaloneWhere.inlineText
        )
        assertTrue(standaloneWhere.transpiledToProof)
    }

    @Test
    fun `ProofGoalFormatter transpiles Mathlib bounded quantifiers and bare casts`() {
        val boundedGoal = ProofGoalFormatter.formatGoals(
            listOf("a : ℕ → ℝ\neps : ℝ\n⊢ ∃ N, ∀ n ≥ N, |a n - 0| < eps")
        )
        assertEquals(
            "⊢ exists (N) { forall (n) where (n >= N) { abs(a(n) - 0) < eps } }",
            boundedGoal.inlineText
        )
        assertTrue(boundedGoal.transpiledToProof)

        val bareCastGoal = ProofGoalFormatter.formatGoals(
            listOf("n : ℕ\neps : ℝ\n⊢ |1 / ↑n - 0| < eps")
        )
        assertEquals("⊢ abs(1 / cast(n) - 0) < eps", bareCastGoal.inlineText)
        assertTrue(bareCastGoal.transpiledToProof)
    }
}
