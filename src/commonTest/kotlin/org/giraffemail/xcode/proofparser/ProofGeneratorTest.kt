package org.giraffemail.xcode.proofparser

import kotlin.test.Test
import kotlin.test.assertEquals

class ProofGeneratorTest {

    @Test
    fun `test SeqLim proof round-trips through the AST`() {
        val source = """
            proof OneOverNLimZero {
                goal.rewrite(SeqLim)
                intro eps: Real where epsPos: eps > 0
                witness N = ceil(1 / eps) + 1
                intro n: Nat where hn: n >= N
                goal.rewrite(ha)
                goal.fieldSimplify()
                assert bound: 1 / eps < Real(N) by ceilBound(1 / eps)
                assert scaled: eps * Real(n) >= eps * Real(N) by mulMono(cast(hn), epsPos.le)
                solve by arithmetic [scaled, bound]
            }
        """.trimIndent()

        val ast = ProofParser.parseWithNativeMetadata(source, emptyList())
        val regenerated = ProofGenerator().generateWithNativeMetadata(ast).code
        assertEquals(source, regenerated)
    }
}
