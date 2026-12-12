package org.giraffemail.xcode.proofparser

import kotlin.test.Test
import kotlin.test.assertEquals

class ProofGeneratorTest {

    @Test
    fun `test SeqLim proof round-trips through the AST`() {
        val source = """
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

        val ast = ProofParser.parseWithNativeMetadata(source, emptyList())
        val regenerated = ProofGenerator().generateWithNativeMetadata(ast).code
        assertEquals(source, regenerated)
    }

    @Test
    fun `test operator precedence and surface forms round-trip through ProofGenerator`() {
        val source = """
            proof EdgeCases(
                f: ((Nat) => Real) => Real
            ): Proof[exists (N: Nat) { N >= 0 }] {
                take x
                take z: Int
                take g: Group
                let invEps: Real = 1 / eps
                take _ = (a + b) * (c - (d - e))
                let h1: Proof[1 / (eps * n) <= a * (b / c)] = sorry
                let bound = ceilBound(1 / eps)
                let omitted = sorry
                solve by arithmetic
            }
        """.trimIndent()

        val ast = ProofParser.parseWithNativeMetadata(source, emptyList())
        val regenerated = ProofGenerator().generateWithNativeMetadata(ast).code
        assertEquals(source, regenerated)
    }

    @Test
    fun `test empty proof round-trips`() {
        val source = "proof Empty(): Proof[True] {}"
        val ast = ProofParser.parseWithNativeMetadata(source, emptyList())
        assertEquals(source, ProofGenerator().generateWithNativeMetadata(ast).code)
    }
}
