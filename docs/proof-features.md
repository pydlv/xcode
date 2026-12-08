# Proof Language and Lean Generation

xcode can transpile a small, ergonomic proof language (`.proof`) to a
Lean 4 tactic block, and parse the emitted Lean back: the two languages
round-trip over the subset described under "Round trip" below.

```bash
xcode -t lean samples/proof/OneOverNLimZero.proof
# writes samples/proof/OneOverNLimZero.lean
xcode -s lean -t proof samples/proof/OneOverNLimZero.lean
# writes samples/proof/OneOverNLimZero.proof (recovered form, see below)
```

The output is a tactic block meant to be pasted after `:= by` in a theorem
statement. The theorem statement itself (objects, assumptions such as `ha`)
lives outside the transpiler.

## Example

Source (`samples/proof/OneOverNLimZero.proof`):

```
proof OneOverNLimZero {
    goal.rewrite(SeqLim)
    let eps: Real
    let epsPos: Proof[eps > 0]
    witness N = ceil(1 / eps) + 1
    let n: Nat
    let hn: Proof[n >= N]
    goal.rewrite(ha)
    goal.fieldSimplify()
    let bound: Proof[1 / eps < Real(N)] = ceilBound(1 / eps)
    let scaled: Proof[eps * Real(n) >= eps * Real(N)] = mulMono(cast(hn), epsPos.le)
    solve by arithmetic [scaled, bound]
}
```

Generated Lean:

```
rewrite [SeqLim]
intro (eps : ℝ)
intro (epsPos : eps > 0)
use ⌈1 / eps⌉₊ + 1
intro (n : ℕ)
intro (hn : n ≥ N)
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
- **Data types vs. proofs are visually distinct.** Uninitialized `let`
  declarations introduce inputs from the goal (`let eps: Real` for data,
  `let epsPos: Proof[eps > 0]` for hypotheses, transpiling to Lean 4's
  parenthesized `intro (eps : ℝ)` and `intro (epsPos : eps > 0)`).
  Initialized `let name: Proof[...] = term` proves a local fact (`have name : ... := ...`).
  The `Proof[...]` annotation may be omitted (`let bound = ceilBound(1 / eps)`
  transpiles to `have bound := le_ceil(1 / eps)`) whenever Lean can infer the
  fact from the proof term.
- **Solver facts are explicit.** `solve by arithmetic [scaled, bound]`
  lists exactly the facts handed to `linarith`.
- **An unfinished proof (`= sorry`)** generates `:= by sorry` with a TODO
  comment.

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
| Lean spellings (tactic/lemma/operator names, cast notation) | the `LeanSyntax` table at the top of `LeanGenerator.kt` (the Lean parser inverts the same tables) |
| Lean grammar (which tactic blocks can be parsed back) | `src/commonMain/antlr/Lean.g4` |
| Lean -> AST | `src/commonMain/kotlin/org/giraffemail/xcode/leanparser/LeanParser.kt` |

`Nat` and `Real` are distinct types in the AST (`CanonicalTypes.Natural` /
`CanonicalTypes.Real`); they are *not* collapsed into `Number`, because the
Nat/Real distinction is exactly where Lean requires explicit casts.

## Round trip (Lean -> proof)

`LeanParser` covers the subset of Lean the generator emits:
typed/proposition/plain `intro` (`intro (eps : ℝ)`, `intro (epsPos : eps > 0)`,
`intro x`), `use`, `rewrite [...]`, `have ... := ...`, `linarith [...]`,
standalone `field_simp` / `norm_num` / `simp`, and the expression forms
(ceil `⌈x⌉₊`, typed casts `(↑x : ℝ)`, `(by exact_mod_cast h)`, member
access, calls, arithmetic, comparisons). Lemma aliases, operators and
solvers are respelled back through the inverse of the `LeanSyntax` tables
(`le_ceil` -> `ceilBound`, `≥` -> `>=`, `linarith` -> `arithmetic`, ...).
For any tactic block the generator emits, lean -> proof -> lean is the
identity (covered by `LeanParserTest`).

Typed `intro` binders (`intro (eps : ℝ)`, `intro (epsPos : eps > 0)`)
round-trip losslessly back to `let eps: Real` and `let epsPos: Proof[eps > 0]`.
Plain untyped `intro x` from hand-written Lean recovers as `let x`.

One piece of information is erased by Lean's own tactics and cannot be
recovered on the way back; everything else round-trips:

- `use <expr>` carries no witness name, so a recovered witness is anonymous
  (`witness = ...`).

Known ambiguity: standalone `norm_num` / `field_simp` parse back as goal
transforms, so `solve by numbers` / `solve by field` do not round-trip
(they come back as `goal.normalizeNumbers()` / `goal.fieldSimplify()`).

Parsing arbitrary Lean is out of scope: Lean's full syntax is
macro-extensible, and tactics or terms outside the emitted subset will not
parse. The proof name is recovered from the generator's header comment
when present, and defaults to `Proof`.
