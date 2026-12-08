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
                let eps: Real;
                let epsPos: Proof[eps > 0];
                witness N = ceil(1 / eps) + 1
                let n: Nat
                let hn: Proof[n >= N]
                goal.rewrite(ha)
                goal.fieldSimplify()
                let bound: Proof[1 / eps < Real(N)] = ceilBound(1 / eps)
                let scaled: Proof[eps * Real(n) >= eps * Real(N)] = mulMono(cast(hn), epsPos.le)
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
        assertEquals(11, proof.body.size)
        assertIs<GoalTransformNode>(proof.body[0])
        assertIs<IntroNode>(proof.body[1])
        assertIs<IntroNode>(proof.body[2])
        assertIs<WitnessNode>(proof.body[3])
        assertIs<IntroNode>(proof.body[4])
        assertIs<IntroNode>(proof.body[5])
        assertIs<GoalTransformNode>(proof.body[6])
        assertIs<GoalTransformNode>(proof.body[7])
        assertIs<AssertNode>(proof.body[8])
        assertIs<AssertNode>(proof.body[9])
        assertIs<SolveNode>(proof.body[10])
    }

    @Test
    fun `test let intro keeps distinct Nat Real and Proposition types`() {
        val proof = parseProof(SAMPLE)
        val epsIntro = assertIs<IntroNode>(proof.body[1])
        assertEquals("eps", epsIntro.name)
        assertEquals(CanonicalTypes.Real, epsIntro.typeInfo)
        assertEquals(null, epsIntro.proposition)

        val epsPosIntro = assertIs<IntroNode>(proof.body[2])
        assertEquals("epsPos", epsPosIntro.name)
        assertEquals(CanonicalTypes.Proposition, epsPosIntro.typeInfo)
        assertIs<CompareNode>(epsPosIntro.proposition)

        val nIntro = assertIs<IntroNode>(proof.body[4])
        assertEquals("n", nIntro.name)
        assertEquals(CanonicalTypes.Natural, nIntro.typeInfo)
        assertEquals(null, nIntro.proposition)

        val hnIntro = assertIs<IntroNode>(proof.body[5])
        assertEquals("hn", hnIntro.name)
        assertEquals(CanonicalTypes.Proposition, hnIntro.typeInfo)
        assertIs<CompareNode>(hnIntro.proposition)
    }

    @Test
    fun `test witness value is ceil expression`() {
        val proof = parseProof(SAMPLE)
        val witness = assertIs<WitnessNode>(proof.body[3])
        assertEquals("N", witness.name)
        val sum = assertIs<BinaryOpNode>(witness.value)
        assertEquals("+", sum.op)
        assertIs<CallNode>(sum.left)
    }

    @Test
    fun `test let proof keeps explicit proof term`() {
        val proof = parseProof(SAMPLE)
        val scaled = assertIs<AssertNode>(proof.body[9])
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
    fun `test let proof with sorry parses as assert without proof`() {
        val proof = parseProof("proof Proof { let fact: Proof[x > 0] = sorry; }")
        assertEquals("Proof", proof.name)
        val assert = assertIs<AssertNode>(proof.body.single())
        assertEquals("fact", assert.name)
        assertIs<CompareNode>(assert.proposition)
        assertEquals(null, assert.proof)
    }

    @Test
    fun `test let proof shorthand omits proposition`() {
        val proof = parseProof(
            """
            proof Shorthand {
                let bound = ceilBound(1 / eps);
                let fact = sorry;
            }
            """.trimIndent()
        )
        assertEquals(2, proof.body.size)

        val bound = assertIs<AssertNode>(proof.body[0])
        assertEquals("bound", bound.name)
        assertEquals(null, bound.proposition)
        val proofCall = assertIs<CallNode>(bound.proof)
        assertEquals("ceilBound", assertIs<NameNode>(proofCall.func).id)

        val fact = assertIs<AssertNode>(proof.body[1])
        assertEquals("fact", fact.name)
        assertEquals(null, fact.proposition)
        assertEquals(null, fact.proof)
    }

    @Test
    fun `test solve keeps explicit fact list`() {
        val proof = parseProof(SAMPLE)
        val solve = assertIs<SolveNode>(proof.body[10])
        assertEquals("arithmetic", solve.solver)
        assertEquals(listOf("scaled", "bound"), solve.facts)
    }

    @Test
    fun `test goal transforms`() {
        val proof = parseProof(SAMPLE)
        val unfold = assertIs<GoalTransformNode>(proof.body[0])
        assertEquals("rewrite", unfold.transform)
        assertEquals(1, unfold.args.size)
        val rewrite = assertIs<GoalTransformNode>(proof.body[6])
        assertEquals("rewrite", rewrite.transform)
        assertEquals(1, rewrite.args.size)
        val fieldSimplify = assertIs<GoalTransformNode>(proof.body[7])
        assertEquals("fieldSimplify", fieldSimplify.transform)
        assertTrue(fieldSimplify.args.isEmpty())
    }
}
