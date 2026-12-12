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

    @Test
    fun `ProofDiagnosticFormatter suppresses Lean-only style linters`() {
        val introMerge = "Try this: intro (allB : ℕ) (aIs3 : a = 3)\n\n" +
            "Note: This linter can be disabled with `set_option linter.tacticAnalysis.introMerge false`"
        assertNull(ProofDiagnosticFormatter.formatMessage(introMerge, severity = 2))

        val longLine = "This line exceeds the 100 character limit, please shorten it!\n\n" +
            "Note: This linter can be disabled with `set_option linter.style.longLine false`"
        assertNull(ProofDiagnosticFormatter.formatMessage(longLine, severity = 2))
    }

    @Test
    fun `ProofDiagnosticFormatter translates Lean diagnostics into Proof syntax`() {
        val typeMismatch = """
            Type mismatch
              Nat.le_ceil (1 / eps)
            has type
              1 / eps ≤ ↑⌈1 / eps⌉₊
            but is expected to have type
              1 / eps < ↑N
        """.trimIndent()
        val formattedMismatch = ProofDiagnosticFormatter.formatMessage(typeMismatch, severity = 1)
        assertEquals(
            """
            Type mismatch
              ceilBound(1 / eps)
            has type
              1 / eps <= cast(ceil(1 / eps))
            but is expected to have type
              1 / eps < cast(N)
            """.trimIndent(),
            formattedMismatch
        )

        val linarithFailure = """
            linarith failed to find a contradiction
            a : ℕ → ℝ
            ha : ∀ (n : ℕ), a n = 1 / ↑n
            eps : ℝ
            ⊢ |1 / ↑n - 0| < eps
        """.trimIndent()
        val formattedLinarith = ProofDiagnosticFormatter.formatMessage(linarithFailure, severity = 1)
        assertEquals(
            """
            solve by arithmetic failed to find a contradiction
            a: (Nat) => Real
            ha: forall (n: Nat) { a(n) == 1 / cast(n) }
            eps: Real
            ⊢ abs(1 / cast(n) - 0) < eps
            """.trimIndent(),
            formattedLinarith
        )

        val tryThisSimp = "Try this: simp\n\nNote: This linter can be disabled with `set_option linter.unusedTactic false`"
        assertEquals("Try this: goal.simplify()", ProofDiagnosticFormatter.formatMessage(tryThisSimp, severity = 2))

        val fieldSimpMsg = "Tactic `field_simp` made no progress"
        assertEquals(
            "Tactic `goal.fieldSimplify()` made no progress",
            ProofDiagnosticFormatter.formatMessage(fieldSimpMsg, severity = 1)
        )
    }

    @Test
    fun `typed take witness round-trips between Proof and Lean`() {
        val proof = """
            import Mathlib.Tactic.Linarith

            proof Exercise03(): Proof[forall (n: Nat) { exists (k: Nat) { 2 * k == 2 * n + 4 } }] {
                take allN: Nat
                take someK: Nat = allN + 2
                solve by arithmetic
            }
        """.trimIndent()

        val ast = ProofParser.parseWithNativeMetadata(proof, emptyList())
        val lean = LeanGenerator().generateWithNativeMetadata(ast).code
        val expectedLean = """
            import Mathlib.Tactic.Linarith

            theorem Exercise03 : ∀ n : ℕ, ∃ k : ℕ, 2 * k = 2 * n + 4 := by
              intro (allN : ℕ)
              let someK : ℕ := allN + 2
              use allN + 2
              linarith
        """.trimIndent()
        assertEquals(expectedLean, lean)

        val reparsed = LeanParser.parseWithNativeMetadata(lean, emptyList())
        val roundTripped = ProofGenerator().generateWithNativeMetadata(reparsed).code
        assertEquals(proof, roundTripped)
    }

    @Test
    fun `tryRecoverTranspile recovers valid prefix when typing incomplete statement`() {
        val midTyping = """
            import Mathlib.Tactic.Linarith

            proof Exercise03(): Proof[forall (n: Nat) { exists (k: Nat) { 2 * k == 2 * n + 4 } }] {
                take allN: Nat;
                take someK =
            }
        """.trimIndent()

        val ex = assertFailsWith<ProofSyntaxException> {
            ProofToLeanBridge.transpile(midTyping)
        }
        val recovered = ProofToLeanBridge.tryRecoverTranspile(midTyping, ex.line)
        assertNotNull(recovered)
        assertEquals(4, recovered.blankedProofLine)
        // Line 3 (`take allN: Nat;`) keeps its exact original line number in the recovered mapping
        assertTrue(recovered.result.lineMappings.any { it.proofLine == 3 && !it.isHeader })
    }

    @Test
    fun `proofIdentifierToLeanPositions maps witness and parameter identifiers for hover`() {
        val proof = """
            import Mathlib.Tactic.Linarith

            proof Exercise03(): Proof[forall (n: Nat) { exists (k: Nat) { 2 * k == 2 * n + 4 } }] {
                take allN: Nat;
                take someK = allN + 4;
            }
        """.trimIndent()

        val mapped = ProofToLeanBridge.transpile(proof)
        val leanLines = mapped.leanCode.lines()

        // Line 4 (`take someK = allN + 4;`) generates `  let someK := allN + 4` and `  use allN + 4`
        val someKPositions = mapped.proofIdentifierToLeanPositions(proofLine = 4, identifier = "someK")
        assertEquals(1, someKPositions.size)
        assertEquals("someK", leanLines[someKPositions[0].line].substring(someKPositions[0].character, someKPositions[0].character + 5))

        val allNPositions = mapped.proofIdentifierToLeanPositions(proofLine = 4, identifier = "allN")
        assertEquals(2, allNPositions.size)
        assertEquals("allN", leanLines[allNPositions[0].line].substring(allNPositions[0].character, allNPositions[0].character + 4))

        val natPositions = mapped.proofIdentifierToLeanPositions(proofLine = 3, identifier = "Nat")
        assertEquals(1, natPositions.size)
        assertEquals("ℕ", leanLines[natPositions[0].line].substring(natPositions[0].character, natPositions[0].character + 1))
    }

    @Test
    fun `ProofHoverFormatter translates Lean hover markdown into Proof syntax and HTML`() {
        val witnessHover = "```lean\nsomeK : ℕ := allN + 4\n```"
        assertEquals("```proof\nsomeK: Nat = allN + 4\n```", ProofHoverFormatter.formatMarkdown(witnessHover))
        assertEquals("<pre><code>someK: Nat = allN + 4</code></pre>", ProofHoverFormatter.formatAsHtml(witnessHover))

        val hypHover = "```lean\naIs3 : a = 3\n```"
        assertEquals("```proof\naIs3: Proof[a == 3]\n```", ProofHoverFormatter.formatMarkdown(hypHover))

        val varHover = "```lean\nallN : ℕ\n```\n***\nNatural number `ℕ`."
        assertEquals(
            "<pre><code>allN: Nat</code></pre><hr/><p>Natural number <code>Nat</code>.</p>",
            ProofHoverFormatter.formatAsHtml(varHover)
        )
    }

    @Test
    fun `ProofDiagnosticFormatter adds binder tip when rewrite fails under forall`() {
        val raw = """
            Tactic `rewrite` failed: Did not find an occurrence of the pattern
              f ?n
            in the target expression
              ∀ (n : ℕ), IsEven (f n)

            f : ℕ → ℕ
            hf : ∀ (n : ℕ), f n = 2 * n + 6
            ⊢ ∀ (n : ℕ), IsEven (f n)
        """.trimIndent()
        val formatted = ProofDiagnosticFormatter.formatMessage(raw, severity = 1)
        assertNotNull(formatted)
        assertTrue(formatted.contains("Tactic `goal.rewrite(...)` failed"))
        assertTrue(formatted.contains("⊢ forall (n: Nat) { IsEven(f(n)) }"))
        assertTrue(formatted.contains("Tip: `goal.rewrite(...)` cannot reach inside a `forall`/`exists`/`where` block"))
    }

    @Test
    fun `proof cast with as Proof brackets round-trips losslessly between Proof and Lean`() {
        val proof = """
            import Mathlib.Algebra.Order.Archimedean.Real.Basic
            import Mathlib.Tactic.Linarith

            proof Exercise08(): Proof[forall (x: Real) { exists (N: Nat) { forall (n: Nat) where (n >= N) { Real(n) >= x } } }] {
                take allX
                take N = ceil(allX)
                take all_n
                take all_n_gt_N
                let fact1 = all_n_gt_N as Proof[Real(all_n) >= Real(N)]
                let fact2 = ceilBound(allX)
                solve by arithmetic [fact1, fact2]
            }
        """.trimIndent()

        val ast = ProofParser.parseWithNativeMetadata(proof, emptyList())
        val lean = LeanGenerator().generateWithNativeMetadata(ast).code
        val expectedLean = """
            import Mathlib.Algebra.Order.Archimedean.Real.Basic
            import Mathlib.Tactic.Linarith

            theorem Exercise08 : ∀ x : ℝ, ∃ N : ℕ, ∀ n : ℕ, n ≥ N → (↑n : ℝ) ≥ x := by
              intro allX
              let N := ⌈allX⌉₊
              use ⌈allX⌉₊
              intro all_n
              intro all_n_gt_N
              let fact1 := ((by exact_mod_cast all_n_gt_N) : (↑all_n : ℝ) ≥ (↑N : ℝ))
              let fact2 := Nat.le_ceil allX
              linarith [fact1, fact2]
        """.trimIndent()
        assertEquals(expectedLean, lean)

        val reparsed = LeanParser.parseWithNativeMetadata(lean, emptyList())
        val roundTripped = ProofGenerator().generateWithNativeMetadata(reparsed).code
        assertEquals(proof, roundTripped)
    }

    @Test
    fun `value cast with as Type transpiles to Lean numeric cast`() {
        val proof = """
            import Mathlib.Basic.Real.Basic
            import Mathlib.Tactic.Linarith

            proof CastDemo(
                n: Nat,
                x: Real,
                h: Proof[n as Real >= x]
            ): Proof[n as Real >= x] {
                let hCopy = h as Proof[n as Real >= x]
                solve by arithmetic [hCopy]
            }
        """.trimIndent()

        val ast = ProofParser.parseWithNativeMetadata(proof, emptyList())
        val lean = LeanGenerator().generateWithNativeMetadata(ast).code
        val expectedLean = """
            import Mathlib.Basic.Real.Basic
            import Mathlib.Tactic.Linarith

            theorem CastDemo
                (n : ℕ)
                (x : ℝ)
                (h : (↑n : ℝ) ≥ x) :
                (↑n : ℝ) ≥ x := by
              let hCopy := ((by exact_mod_cast h) : (↑n : ℝ) ≥ x)
              linarith [hCopy]
        """.trimIndent()
        assertEquals(expectedLean, lean)

        // Proof -> AST -> Proof preserves `as Real` and `as Proof[...]`
        val regenerated = ProofGenerator().generateWithNativeMetadata(ast).code
        assertEquals(proof, regenerated)
    }

    @Test
    fun `tactic block let assertion transpiles to Lean have by block and round-trips losslessly`() {
        val proof = """
            import Mathlib.Algebra.Order.Archimedean.Real.Basic
            import Mathlib.Tactic.Linarith

            proof Exercise09(): Proof[forall (eps: Real) where (eps > 0) { forall (x: Real) where (x > 1 / eps) { x > 0 } }] {
                take all_eps
                take all_eps_pos
                take all_x
                take all_x_cond
                let all_x_pos: Proof[all_x > 0] = {
                    let inv_pos = one_div_pos.mpr(all_eps_pos)
                    solve by arithmetic [inv_pos, all_x_cond]
                }
                solve by arithmetic [all_x_pos]
            }
        """.trimIndent()

        val ast = ProofParser.parseWithNativeMetadata(proof, emptyList())
        val lean = LeanGenerator().generateWithNativeMetadata(ast).code
        val expectedLean = """
            import Mathlib.Algebra.Order.Archimedean.Real.Basic
            import Mathlib.Tactic.Linarith

            theorem Exercise09 : ∀ eps : ℝ, eps > 0 → ∀ x : ℝ, x > 1 / eps → x > 0 := by
              intro all_eps
              intro all_eps_pos
              intro all_x
              intro all_x_cond
              have all_x_pos : all_x > 0 := by {
                let inv_pos := one_div_pos.mpr all_eps_pos
                linarith [inv_pos, all_x_cond]
              }
              linarith [all_x_pos]
        """.trimIndent()
        assertEquals(expectedLean, lean)

        // Lean -> Proof round-trip preserves the tactic-block let cleanly
        val reparsed = LeanParser.parseWithNativeMetadata(lean, emptyList())
        val roundTripped = ProofGenerator().generateWithNativeMetadata(reparsed).code
        assertEquals(proof, roundTripped)

        // Bridge line mappings map the block header, inner tactics, and closing brace individually
        val mapped = ProofToLeanBridge.transpile(proof)
        assertEquals(expectedLean, mapped.leanCode)
        val blockOpenLine = proof.lines().indexOfFirst { it.contains("let all_x_pos:") }
        val innerLetLine = proof.lines().indexOfFirst { it.contains("let inv_pos =") }
        val innerSolveLine = proof.lines().indexOfFirst { it.contains("solve by arithmetic [inv_pos") }
        val blockCloseLine = innerSolveLine + 1
        val outerSolveLine = proof.lines().indexOfFirst { it.contains("solve by arithmetic [all_x_pos]") }

        val byProofLine = mapped.lineMappings.associateBy { it.proofLine }
        assertTrue(blockOpenLine in byProofLine)
        assertTrue(innerLetLine in byProofLine)
        assertTrue(innerSolveLine in byProofLine)
        assertTrue(blockCloseLine in byProofLine)
        assertTrue(outerSolveLine in byProofLine)

        // Inner statements belong to the sub-block range
        assertEquals(blockOpenLine..blockCloseLine, byProofLine[innerLetLine]!!.subBlockProofRange)
        assertEquals(blockOpenLine..blockCloseLine, byProofLine[innerSolveLine]!!.subBlockProofRange)

        // Closing brace queries the next Lean line at col 0 to restore the outer goal
        val closeMapping = byProofLine[blockCloseLine]!!
        assertEquals(closeMapping.leanEndLine + 1, closeMapping.goalQueryLine)
        assertEquals(0, closeMapping.goalQueryColumn)
        assertNull(closeMapping.subBlockProofRange)
    }

    @Test
    fun `implicit bindings record exact offsets and extract inferred type hints from Lean goal contexts`() {
        val proof = """
            proof Exercise10(): Proof[forall (x: Real) where (x > 0) { x == x }] {
                take all_x;
                take all_x_pos;
                take explicit_y: Real;
                let fact = ceilBound(all_x);
                let explicitCast = all_x_pos as Proof[all_x > 0];
                solve by arithmetic;
            }
        """.trimIndent()

        val mapped = ProofToLeanBridge.transpile(proof)
        val bindingNames = mapped.implicitBindings.map { it.name }
        // Only untyped `take all_x`, `take all_x_pos`, and non-cast `let fact` are collected
        assertEquals(listOf("all_x", "all_x_pos", "fact"), bindingNames)

        // Every insertOffset lands immediately after the binding identifier (before `;` or ` =`)
        for (site in mapped.implicitBindings) {
            val extracted = proof.substring(site.insertOffset - site.name.length, site.insertOffset)
            assertEquals(site.name, extracted)
        }

        // Extract `.proof` type hints from Lean's `$/lean/plainGoal` local contexts
        val goalAfterAllX = listOf("all_x : ℝ\n⊢ all_x > 0 → all_x = all_x")
        assertEquals(": Real", ProofGoalFormatter.extractBindingTypeHint(goalAfterAllX, "all_x"))

        val goalAfterAllXPos = listOf("all_x : ℝ\nall_x_pos : all_x > 0\n⊢ all_x = all_x")
        assertEquals(": Proof[all_x > 0]", ProofGoalFormatter.extractBindingTypeHint(goalAfterAllXPos, "all_x_pos"))

        val goalWithLetAndGrouped = listOf(
            "a b : ℕ\nN : ℕ := ⌈all_x⌉₊\nfact : all_x ≤ ↑⌈all_x⌉₊ := Nat.le_ceil all_x\n⊢ True"
        )
        assertEquals(": Nat", ProofGoalFormatter.extractBindingTypeHint(goalWithLetAndGrouped, "b"))
        assertEquals(": Nat", ProofGoalFormatter.extractBindingTypeHint(goalWithLetAndGrouped, "N"))
        assertEquals(
            ": Proof[all_x <= cast(ceil(all_x))]",
            ProofGoalFormatter.extractBindingTypeHint(goalWithLetAndGrouped, "fact")
        )

        // Skip unresolved Lean metavariables
        val goalWithMeta = listOf("h : ?m.42\n⊢ True")
        assertNull(ProofGoalFormatter.extractBindingTypeHint(goalWithMeta, "h"))
    }

    @Test
    fun `ceil destructuring and Real proof lift and inline solve let transpile and round-trip losslessly`() {
        val proof = """
            import Mathlib.Algebra.Order.Archimedean.Real.Basic
            import Mathlib.Tactic.Linarith

            proof Exercise12(): Proof[forall (x: Real) { exists (N: Nat) { forall (n: Nat) where (n >= N) { Real(n) > x } } }] {
                take x
                let (ceilX, ceilXBound) = ceil(x)
                take N = ceilX + 1
                take n
                take hn
                let hnReal = Real[hn]
                let step: Proof[Real(n) > x] = solve by arithmetic
                solve by arithmetic [step]
            }
        """.trimIndent()

        val ast = ProofParser.parseWithNativeMetadata(proof, emptyList())
        val lean = LeanGenerator().generateWithNativeMetadata(ast).code
        val expectedLean = """
            import Mathlib.Algebra.Order.Archimedean.Real.Basic
            import Mathlib.Tactic.Linarith

            theorem Exercise12 : ∀ x : ℝ, ∃ N : ℕ, ∀ n : ℕ, n ≥ N → (↑n : ℝ) > x := by
              intro x
              let ceilX : ℕ := ⌈x⌉₊
              have ceilXBound : x ≤ (↑ceilX : ℝ) := Nat.le_ceil x
              let N := ceilX + 1
              use ceilX + 1
              intro n
              intro hn
              have hnReal := hn
              simp only [ne_eq, ← Nat.cast_lt (α := ℝ), ← Nat.cast_le (α := ℝ), ← Nat.cast_inj (R := ℝ), ← Int.cast_lt (R := ℝ), ← Int.cast_le (R := ℝ), ← Int.cast_inj (α := ℝ)] at hnReal
              try push_cast at hnReal
              have step : (↑n : ℝ) > x := by linarith
              linarith [step]
        """.trimIndent()
        assertEquals(expectedLean, lean)

        // Lossless Lean -> Proof round-trip
        val reparsed = LeanParser.parseWithNativeMetadata(lean, emptyList())
        val roundTripped = ProofGenerator().generateWithNativeMetadata(reparsed).code
        assertEquals(proof, roundTripped)

        // Bridge collects implicit bindings for both ceil destructuring names and Real[...] lift
        val mapped = ProofToLeanBridge.transpile(proof)
        assertEquals(expectedLean, mapped.leanCode)
        val bindingNames = mapped.implicitBindings.map { it.name }
        assertEquals(listOf("x", "ceilX", "ceilXBound", "N", "n", "hn", "hnReal"), bindingNames)
        for (site in mapped.implicitBindings) {
            val extracted = proof.substring(site.insertOffset - site.name.length, site.insertOffset)
            assertEquals(site.name, extracted)
        }

        // Linter warnings emitted by generated Real[...] lift are suppressed
        assertNull(
            ProofDiagnosticFormatter.formatMessage(
                "This simp argument is unused:\n  ← Nat.cast_lt (α := ℝ)\n\nNote: This linter can be disabled with `set_option linter.unusedSimpArgs false`",
                severity = 2
            )
        )
        assertNull(
            ProofDiagnosticFormatter.formatMessage(
                "Unused tactic linter: `try` can be removed.\n\nNote: This linter can be disabled with `set_option linter.unusedTactic false`",
                severity = 2
            )
        )
    }
}
