package org.giraffemail.xcode.proofparser

import org.giraffemail.xcode.ast.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ProofParserTest {

    companion object {
        val SAMPLE = """
            proof OneOverNLimZero(
                a: (Nat) => Real,
                ha: Proof[forall (n: Nat) { a(n) == 1 / Real(n) }]
            ): Proof[SeqLim(a, 0)] {
                goal.rewrite(SeqLim)
                take eps: Real;
                take epsPos: Proof[eps > 0];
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

    private fun parseProof(code: String): ProofNode {
        val ast = ProofParser.parseWithNativeMetadata(code, emptyList())
        val module = assertIs<ModuleNode>(ast)
        return assertIs<ProofNode>(module.body.single())
    }

    @Test
    fun `test parsing proof signature name params goal and statement kinds`() {
        val proof = parseProof(SAMPLE)
        assertEquals("OneOverNLimZero", proof.name)
        assertEquals(2, proof.params.size)
        val aParam = proof.params[0]
        assertEquals("a", aParam.name)
        assertEquals(TypeDefinition.Function(CanonicalTypes.Natural, CanonicalTypes.Real), aParam.typeInfo)
        assertEquals(null, aParam.proposition)

        val haParam = proof.params[1]
        assertEquals("ha", haParam.name)
        assertEquals(CanonicalTypes.Proposition, haParam.typeInfo)
        val haQuant = assertIs<QuantifierNode>(haParam.proposition)
        assertEquals("forall", haQuant.quantifier)
        assertEquals("n", haQuant.variable)
        assertEquals(CanonicalTypes.Natural, haQuant.varType)
        assertIs<CompareNode>(haQuant.body)

        val goalCall = assertIs<CallNode>(proof.goal)
        assertEquals("SeqLim", assertIs<NameNode>(goalCall.func).id)
        assertEquals(2, goalCall.args.size)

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
    fun `test take intro keeps distinct Nat Real and Proposition types`() {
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
    fun `test take witness value is ceil expression`() {
        val proof = parseProof(SAMPLE)
        val witness = assertIs<WitnessNode>(proof.body[3])
        assertEquals("N", witness.name)
        val sum = assertIs<BinaryOpNode>(witness.value)
        assertEquals("+", sum.op)
        assertIs<CallNode>(sum.left)

        val anonProof = parseProof("proof Anon(): Proof[exists (N: Nat) { N > 0 }] { take _ = ceil(1 / eps) + 1 }")
        val anonWitness = assertIs<WitnessNode>(anonProof.body.single())
        assertEquals("", anonWitness.name)
        assertIs<BinaryOpNode>(anonWitness.value)
        val goalQuant = assertIs<QuantifierNode>(anonProof.goal)
        assertEquals("exists", goalQuant.quantifier)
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
        val proof = parseProof("proof Proof(x: Real): Proof[x > 0] { let fact: Proof[x > 0] = sorry; }")
        assertEquals("Proof", proof.name)
        val assert = assertIs<AssertNode>(proof.body.single())
        assertEquals("fact", assert.name)
        assertIs<CompareNode>(assert.proposition)
        assertEquals(null, assert.proof)
    }

    @Test
    fun `test local let value and shorthand bindings parse cleanly`() {
        val proof = parseProof(
            """
            proof LocalLets(eps: Real): Proof[eps > 0] {
                let invEps: Real = 1 / eps;
                let bound = ceilBound(1 / eps);
                let fact = sorry;
            }
            """.trimIndent()
        )
        assertEquals(3, proof.body.size)

        val invEps = assertIs<AssignNode>(proof.body[0])
        assertEquals("invEps", invEps.target.id)
        assertEquals(CanonicalTypes.Real, invEps.typeInfo)
        assertIs<BinaryOpNode>(invEps.value)

        val bound = assertIs<AssignNode>(proof.body[1])
        assertEquals("bound", bound.target.id)
        assertEquals(CanonicalTypes.Unknown, bound.typeInfo)
        val proofCall = assertIs<CallNode>(bound.value)
        assertEquals("ceilBound", assertIs<NameNode>(proofCall.func).id)

        val fact = assertIs<AssertNode>(proof.body[2])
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

    @Test
    fun `test proof without typed signature fails to parse`() {
        assertFailsWith<AstParseException> {
            parseProof("proof MissingHeader { take eps: Real }")
        }
    }
}
