package org.giraffemail.xcode.leanparser

import org.giraffemail.xcode.ast.*
import org.giraffemail.xcode.proofparser.ProofGenerator
import org.giraffemail.xcode.proofparser.ProofParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class LeanParserTest {

    companion object {
        val LEAN = """
            theorem OneOverNLimZero
                (a : ℕ → ℝ)
                (ha : ∀ n : ℕ, a n = 1 / (↑n : ℝ)) :
                SeqLim a 0 := by
              rewrite [SeqLim]
              intro (eps : ℝ)
              intro (epsPos : eps > 0)
              let N := ⌈1 / eps⌉₊ + 1
              use ⌈1 / eps⌉₊ + 1
              intro (n : ℕ)
              intro (hn : n ≥ N)
              rewrite [ha]
              field_simp
              have bound : 1 / eps < (↑N : ℝ) := Nat.le_ceil (1 / eps)
              have scaled : eps * (↑n : ℝ) ≥ eps * (↑N : ℝ) := mul_le_mul_of_nonneg_left (by exact_mod_cast hn) epsPos.le
              linarith [scaled, bound]
        """.trimIndent()

        // The same proof back in the surface syntax: theorem header, typed
        // intros, and named witnesses all round-trip losslessly.
        val RECOVERED_PROOF = """
            proof OneOverNLimZero(
                a: (Nat) => Real,
                ha: Proof[forall (n: Nat) { a(n) == 1 / Real(n) }]
            ): Proof[SeqLim(a, 0)] {
                goal.rewrite(SeqLim)
                take eps: Real
                take epsPos: Proof[eps > 0]
                take N = ceil(1 / eps) + 1
                take n: Nat
                take hn: Proof[n >= N]
                goal.rewrite(ha)
                goal.fieldSimplify()
                let bound: Proof[1 / eps < Real(N)] = ceilBound(1 / eps)
                let scaled: Proof[eps * Real(n) >= eps * Real(N)] = mulMono(cast(hn), epsPos.le)
                solve by arithmetic [scaled, bound]
            }
        """.trimIndent()
    }

    private fun parseLean(code: String): ProofNode {
        val ast = LeanParser.parseWithNativeMetadata(code, emptyList())
        val module = assertIs<ModuleNode>(ast)
        return assertIs<ProofNode>(module.body.single())
    }

    @Test
    fun `test parsing recovers theorem signature and statement kinds`() {
        val proof = parseLean(LEAN)
        assertEquals("OneOverNLimZero", proof.name)
        assertEquals(2, proof.params.size)
        assertEquals("a", proof.params[0].name)
        assertEquals(TypeDefinition.Function(CanonicalTypes.Natural, CanonicalTypes.Real), proof.params[0].typeInfo)
        assertEquals("ha", proof.params[1].name)
        assertIs<QuantifierNode>(proof.params[1].proposition)
        assertIs<CallNode>(proof.goal)

        assertEquals(11, proof.body.size)
        assertIs<GoalTransformNode>(proof.body[0])
        assertIs<IntroNode>(proof.body[1])
        assertIs<IntroNode>(proof.body[2])
        val witness = assertIs<WitnessNode>(proof.body[3])
        assertEquals("N", witness.name)
        assertIs<IntroNode>(proof.body[4])
        assertIs<IntroNode>(proof.body[5])
        assertIs<GoalTransformNode>(proof.body[6])
        assertIs<GoalTransformNode>(proof.body[7])
        assertIs<AssertNode>(proof.body[8])
        assertIs<AssertNode>(proof.body[9])
        assertIs<SolveNode>(proof.body[10])
    }

    @Test
    fun `test lean to proof produces recovered surface form`() {
        val ast = LeanParser.parseWithNativeMetadata(LEAN, emptyList())
        val regenerated = ProofGenerator().generateWithNativeMetadata(ast).code
        assertEquals(RECOVERED_PROOF, regenerated)
    }

    @Test
    fun `test lean to proof to lean is the identity`() {
        val leanAst = LeanParser.parseWithNativeMetadata(LEAN, emptyList())
        val proofCode = ProofGenerator().generateWithNativeMetadata(leanAst).code
        val proofAst = ProofParser.parseWithNativeMetadata(proofCode, emptyList())
        val regeneratedLean = LeanGenerator().generateWithNativeMetadata(proofAst).code
        assertEquals(LEAN, regeneratedLean)
    }

    @Test
    fun `test multi-binder and untyped intro lines parse cleanly`() {
        val lean = """
            intro (eps : ℝ) (epsPos : eps > 0)
            intro a b
        """.trimIndent()
        val proof = parseLean(lean)
        assertEquals("Proof", proof.name)
        assertEquals(4, proof.body.size)
        val eps = assertIs<IntroNode>(proof.body[0])
        assertEquals("eps", eps.name)
        assertEquals(CanonicalTypes.Real, eps.typeInfo)
        val epsPos = assertIs<IntroNode>(proof.body[1])
        assertEquals("epsPos", epsPos.name)
        assertEquals(CanonicalTypes.Proposition, epsPos.typeInfo)
        assertIs<CompareNode>(epsPos.proposition)
        assertEquals("a", assertIs<IntroNode>(proof.body[2]).name)
        assertEquals("b", assertIs<IntroNode>(proof.body[3]).name)
    }

    @Test
    fun `test by sorry and inferred have recover cleanly`() {
        val proof = parseLean(
            """
            theorem Proof : True := by
              have fact : x > 0 := by sorry -- TODO: no proof supplied in source
              have bound := Nat.le_ceil (1 / eps)
            """.trimIndent()
        )
        assertEquals("Proof", proof.name)
        assertEquals(2, proof.body.size)
        val fact = assertIs<AssertNode>(proof.body[0])
        assertEquals("fact", fact.name)
        assertNull(fact.proof)
        val bound = assertIs<AssertNode>(proof.body[1])
        assertEquals("bound", bound.name)
        assertNull(bound.proposition)
        assertEquals(
            "proof Proof(): Proof[True] {\n    let fact: Proof[x > 0] = sorry\n    let bound = ceilBound(1 / eps)\n}",
            ProofGenerator().generateWithNativeMetadata(ModuleNode(listOf(proof))).code
        )
    }

    @Test
    fun `test casts and aliases are respelled to surface forms`() {
        val proof = parseLean(LEAN)
        val scaled = assertIs<AssertNode>(proof.body[9])
        val proofCall = assertIs<CallNode>(scaled.proof)
        assertEquals("mulMono", assertIs<NameNode>(proofCall.func).id)
        assertEquals("cast", assertIs<NameNode>(assertIs<CallNode>(proofCall.args[0]).func).id)
        assertIs<MemberExpressionNode>(proofCall.args[1])
        val bound = assertIs<AssertNode>(proof.body[8])
        assertEquals("ceilBound", assertIs<NameNode>(assertIs<CallNode>(bound.proof).func).id)
    }

    @Test
    fun `test lean to proof to lean preserves parentheses casts operators local let and bare tactics`() {
        val lean = """
            theorem EdgeCases
                (f : (ℕ → ℝ) → ℝ) :
                ∃ N : ℕ, N ≥ 0 := by
              intro x
              intro (z : ℤ)
              intro (g : Group)
              let invEps : ℝ := 1 / eps
              let bound := Nat.le_ceil (1 / eps)
              use (a + b) * (c - (d - e))
              have h1 : 1 / (eps * n) ≤ (↑(n + 1) : ℝ) := by sorry -- TODO: no proof supplied in source
              have h2 : (↑k : ℕ) = (↑m : ℤ) := f (a * (b / c))
              have h3 : x ≠ y := h
              have omitted := by sorry -- TODO: no proof supplied in source
              norm_num
              simp
              linarith
        """.trimIndent()

        val expectedProof = """
            proof EdgeCases(
                f: ((Nat) => Real) => Real
            ): Proof[exists (N: Nat) { N >= 0 }] {
                take x
                take z: Int
                take g: Group
                let invEps: Real = 1 / eps
                let bound = ceilBound(1 / eps)
                take _ = (a + b) * (c - (d - e))
                let h1: Proof[1 / (eps * n) <= Real(n + 1)] = sorry
                let h2: Proof[Nat(k) == Int(m)] = f(a * (b / c))
                let h3: Proof[x != y] = h
                let omitted = sorry
                goal.normalizeNumbers()
                goal.simplify()
                solve by arithmetic
            }
        """.trimIndent()

        val leanAst = LeanParser.parseWithNativeMetadata(lean, emptyList())
        val proofCode = ProofGenerator().generateWithNativeMetadata(leanAst).code
        assertEquals(expectedProof, proofCode)
        val proofAst = ProofParser.parseWithNativeMetadata(proofCode, emptyList())
        val regeneratedLean = LeanGenerator().generateWithNativeMetadata(proofAst).code
        assertEquals(lean, regeneratedLean)
    }
}
