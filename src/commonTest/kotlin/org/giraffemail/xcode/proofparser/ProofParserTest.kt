package org.giraffemail.xcode.proofparser

import org.giraffemail.xcode.ast.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ProofParserTest {

    companion object {
        val SAMPLE = """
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
    }

    private fun parseProof(code: String): ProofNode {
        val ast = ProofParser.parseWithNativeMetadata(code, emptyList())
        val module = assertIs<ModuleNode>(ast)
        return assertIs<ProofNode>(module.body.single())
    }

    @Test
    fun `test parsing proof name and statement kinds`() {
        val proof = parseProof(SAMPLE)
        assertEquals("OneOverNLimZero", proof.name)
        assertEquals(9, proof.body.size)
        assertIs<GoalTransformNode>(proof.body[0])
        assertIs<IntroNode>(proof.body[1])
        assertIs<WitnessNode>(proof.body[2])
        assertIs<IntroNode>(proof.body[3])
        assertIs<GoalTransformNode>(proof.body[4])
        assertIs<GoalTransformNode>(proof.body[5])
        assertIs<AssertNode>(proof.body[6])
        assertIs<AssertNode>(proof.body[7])
        assertIs<SolveNode>(proof.body[8])
    }

    @Test
    fun `test intro keeps distinct Nat and Real types`() {
        val proof = parseProof(SAMPLE)
        val epsIntro = assertIs<IntroNode>(proof.body[1])
        assertEquals("eps", epsIntro.name)
        assertEquals(CanonicalTypes.Real, epsIntro.typeInfo)
        assertEquals("epsPos", epsIntro.hypothesisName)
        assertIs<CompareNode>(epsIntro.hypothesis)

        val nIntro = assertIs<IntroNode>(proof.body[3])
        assertEquals("n", nIntro.name)
        assertEquals(CanonicalTypes.Natural, nIntro.typeInfo)
        assertEquals("hn", nIntro.hypothesisName)
    }

    @Test
    fun `test witness value is ceil expression`() {
        val proof = parseProof(SAMPLE)
        val witness = assertIs<WitnessNode>(proof.body[2])
        assertEquals("N", witness.name)
        val sum = assertIs<BinaryOpNode>(witness.value)
        assertEquals("+", sum.op)
        assertIs<CallNode>(sum.left)
    }

    @Test
    fun `test assert keeps explicit proof term`() {
        val proof = parseProof(SAMPLE)
        val scaled = assertIs<AssertNode>(proof.body[7])
        assertEquals("scaled", scaled.name)
        assertIs<CompareNode>(scaled.proposition)
        val proofCall = assertIs<CallNode>(scaled.proof)
        val func = assertIs<NameNode>(proofCall.func)
        assertEquals("mulMono", func.id)
        assertEquals(2, proofCall.args.size)
        // First argument is the explicit cast, second the explicit weakening.
        assertIs<CallNode>(proofCall.args[0])
        assertIs<MemberExpressionNode>(proofCall.args[1])
    }

    @Test
    fun `test solve keeps explicit fact list`() {
        val proof = parseProof(SAMPLE)
        val solve = assertIs<SolveNode>(proof.body[8])
        assertEquals("arithmetic", solve.solver)
        assertEquals(listOf("scaled", "bound"), solve.facts)
    }

    @Test
    fun `test goal transforms`() {
        val proof = parseProof(SAMPLE)
        val unfold = assertIs<GoalTransformNode>(proof.body[0])
        assertEquals("rewrite", unfold.transform)
        assertEquals(1, unfold.args.size)
        val rewrite = assertIs<GoalTransformNode>(proof.body[4])
        assertEquals("rewrite", rewrite.transform)
        assertEquals(1, rewrite.args.size)
        val fieldSimplify = assertIs<GoalTransformNode>(proof.body[5])
        assertEquals("fieldSimplify", fieldSimplify.transform)
        assertTrue(fieldSimplify.args.isEmpty())
    }
}
