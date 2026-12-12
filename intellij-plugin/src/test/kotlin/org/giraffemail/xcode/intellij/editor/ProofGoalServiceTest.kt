package org.giraffemail.xcode.intellij.editor

import org.giraffemail.xcode.proofparser.FormattedGoal
import org.giraffemail.xcode.proofparser.ImplicitBindingSite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProofGoalServiceTest {

    @Test
    fun `suppresses goals accomplished when file has an error diagnostic`() {
        val goals = mapOf(
            24 to FormattedGoal("⊢ where (x > 1 / eps) { abs(1 / x - 0) < eps }", accomplished = false, transpiledToProof = true, rawLeanGoals = listOf("⊢ x > 1 / eps → |1 / x - 0| < eps")),
            25 to FormattedGoal("✓ goals accomplished", accomplished = true, transpiledToProof = true, rawLeanGoals = emptyList())
        )
        val diagnostics = listOf(
            ProofDiagnostic(line = 25, column = 0, severity = 1, message = "tactic 'use' failed")
        )

        val filtered = ProofGoalService.filterGoalsForDiagnostics(goals, diagnostics)
        assertTrue(filtered.containsKey(24))
        assertFalse(filtered.containsKey(25))
    }

    @Test
    fun `keeps goals accomplished when there are no errors or only warnings`() {
        val goals = mapOf(
            24 to FormattedGoal("⊢ abs(1 / x - 0) < eps", accomplished = false, transpiledToProof = true, rawLeanGoals = listOf("⊢ |1 / x - 0| < eps")),
            25 to FormattedGoal("✓ goals accomplished", accomplished = true, transpiledToProof = true, rawLeanGoals = emptyList())
        )
        val warningsOnly = listOf(
            ProofDiagnostic(line = 13, column = 0, severity = 2, message = "declaration uses 'sorry'")
        )

        assertEquals(goals, ProofGoalService.filterGoalsForDiagnostics(goals, emptyList()))
        assertEquals(goals, ProofGoalService.filterGoalsForDiagnostics(goals, warningsOnly))
    }

    @Test
    fun `computes inline type inlays for implicit take and let bindings`() {
        val sites = listOf(
            ImplicitBindingSite(name = "all_x", proofLine = 16, insertOffset = 120),
            ImplicitBindingSite(name = "all_x_pos", proofLine = 17, insertOffset = 142)
        )
        val goals = mapOf(
            16 to FormattedGoal(
                inlineText = "⊢ where (all_x > 0) { all_x == all_x }",
                rawLeanGoals = listOf("all_x : ℝ\n⊢ all_x > 0 → all_x = all_x"),
                transpiledToProof = true,
                accomplished = false
            ),
            17 to FormattedGoal(
                inlineText = "⊢ all_x == all_x",
                rawLeanGoals = listOf("all_x : ℝ\nall_x_pos : all_x > 0\n⊢ all_x = all_x"),
                transpiledToProof = true,
                accomplished = false
            )
        )

        val inlays = ProofGoalService.computeTypeInlays(sites, goals)
        assertEquals(
            listOf(
                ProofTypeInlayHint(name = "all_x", proofLine = 16, offset = 120, text = ": Real"),
                ProofTypeInlayHint(name = "all_x_pos", proofLine = 17, offset = 142, text = ": Proof[all_x > 0]")
            ),
            inlays
        )
    }

    @Test
    fun `keeps sub-goal proved inside completed let block while outer proof is unfinished`() {
        val goals = mapOf(
            23 to FormattedGoal("⊢ all_x - 3 > 0", rawLeanGoals = listOf("⊢ all_x - 3 > 0"), transpiledToProof = true, accomplished = false),
            24 to FormattedGoal("✓ sub-goal proved", rawLeanGoals = emptyList(), transpiledToProof = true, accomplished = true),
            25 to FormattedGoal("⊢ abs(all_x - 3) == all_x - 3", rawLeanGoals = listOf("⊢ |all_x - 3| = all_x - 3"), transpiledToProof = true, accomplished = false)
        )
        val subBlockRanges = mapOf(23 to 23..25, 24 to 23..25)
        val outerUnsolvedOnly = listOf(
            ProofDiagnostic(line = 18, column = 0, severity = 1, message = "unsolved goals\n⊢ abs(all_x - 3) == all_x - 3")
        )

        val kept = ProofGoalService.filterGoalsForDiagnostics(
            goalsByLine = goals,
            diagnostics = outerUnsolvedOnly,
            subBlockRangesByLine = subBlockRanges,
            headerProofLine = 18
        )
        assertTrue(kept.containsKey(24))
        assertTrue(kept.containsKey(25))

        // If an error occurs inside the sub-block itself, suppress the accomplished badge
        val innerError = outerUnsolvedOnly + ProofDiagnostic(line = 24, column = 0, severity = 1, message = "linarith failed")
        val suppressed = ProofGoalService.filterGoalsForDiagnostics(
            goalsByLine = goals,
            diagnostics = innerError,
            subBlockRangesByLine = subBlockRanges,
            headerProofLine = 18
        )
        assertFalse(suppressed.containsKey(24))
    }
}
