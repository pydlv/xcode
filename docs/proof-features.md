# Proof Language and Lean Generation

xcode can transpile a small, ergonomic proof language (`.proof`) to a
Lean 4 tactic block. Lean is a **target-only** language: it can be
generated, but Lean source is not parsed.

```bash
xcode -t lean samples/proof/OneOverNLimZero.proof
# writes samples/proof/OneOverNLimZero.lean
```

The output is a tactic block meant to be pasted after `:= by` in a theorem
statement. The theorem statement itself (objects, assumptions such as `ha`)
lives outside the transpiler.

## Example

Source (`samples/proof/OneOverNLimZero.proof`):

```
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
```

Generated Lean:

```
rewrite [SeqLim]
intro eps epsPos
use ⌈1 / eps⌉₊ + 1
intro n hn
rewrite [ha]
field_simp
have bound : 1 / eps < (↑N : ℝ) := le_ceil(1 / eps)
have scaled : eps * (↑n : ℝ) ≥ eps * (↑N : ℝ) := mul_le_mul_of_nonneg_left((by exact_mod_cast hn), epsPos.le)
linarith [scaled, bound]
```

## Design rules

- **Casts and weakenings are explicit.** `Real(n)`, `cast(hn)` and
  `epsPos.le` are written in the source; the transpiler only respells them
  into Lean notation (`(↑n : ℝ)`, `(by exact_mod_cast hn)`, `epsPos.le`).
  Nothing is inserted automatically to make the output compile.
- **Solver facts are explicit.** `solve by arithmetic [scaled, bound]`
  lists exactly the facts handed to `linarith`.
- **An `assert` without `by`** generates `:= by sorry` with a TODO comment.

## Where things live (revising the syntax)

The surface syntax is deliberately concentrated in two places, so it can be
revised without touching the semantics or the Lean output:

| Concern | File |
|---|---|
| Grammar | `src/commonMain/antlr/Proof.g4` |
| Grammar -> AST | `src/commonMain/kotlin/org/giraffemail/xcode/proofparser/ProofParser.kt` |
| AST -> surface syntax (round-trip) | `src/commonMain/kotlin/org/giraffemail/xcode/proofparser/ProofGenerator.kt` |
| Shared proof AST nodes | `src/commonMain/kotlin/org/giraffemail/xcode/ast/AstNodes.kt` (`ProofNode`, `IntroNode`, `WitnessNode`, `AssertNode`, `GoalTransformNode`, `SolveNode`) |
| AST -> Lean | `src/commonMain/kotlin/org/giraffemail/xcode/leanparser/LeanGenerator.kt` |
| Lean spellings (tactic/lemma/operator names, cast notation) | the `LeanSyntax` table at the top of `LeanGenerator.kt` |

`Nat` and `Real` are distinct types in the AST (`CanonicalTypes.Natural` /
`CanonicalTypes.Real`); they are *not* collapsed into `Number`, because the
Nat/Real distinction is exactly where Lean requires explicit casts.
