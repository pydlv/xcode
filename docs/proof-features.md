# Proof Language and Lean Generation

xcode can transpile a small, ergonomic proof language (`.proof`) to Lean 4
`theorem` declarations, and parse the emitted Lean back: the two languages
round-trip over the subset described under "Round trip" below.

```bash
xcode -t lean samples/proof/OneOverNLimZero.proof
# writes samples/proof/OneOverNLimZero.lean
xcode -s lean -t proof samples/proof/OneOverNLimZero.lean
# writes samples/proof/OneOverNLimZero.proof (round-trips losslessly)
```

Each `.proof` file declares its initial scope (parameters) and starting goal
as a typed function signature, transpiling directly to a Lean 4 `theorem`
with a `:= by` tactic body. External imports and definitions (such as
`SeqLim`) live outside the transpiler.

## Example

Source (`samples/proof/OneOverNLimZero.proof`):

```
proof OneOverNLimZero(
    a: (Nat) => Real,
    ha: Proof[forall n: Nat, a(n) == 1 / Real(n)]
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
```

Generated Lean:

```lean
theorem OneOverNLimZero
    (a : ℕ → ℝ)
    (ha : ∀ n : ℕ, a n = 1 / (↑n : ℝ)) :
    SeqLim a 0 := by
  rewrite [SeqLim]
  intro (eps : ℝ)
  intro (epsPos : eps > 0)
  let N := ⌈1 / eps⌉₊ + 1
  use N
  intro (n : ℕ)
  intro (hn : n ≥ N)
  rewrite [ha]
  field_simp
  have bound : 1 / eps < (↑N : ℝ) := le_ceil (1 / eps)
  have scaled : eps * (↑n : ℝ) ≥ eps * (↑N : ℝ) := mul_le_mul_of_nonneg_left (by exact_mod_cast hn) epsPos.le
  linarith [scaled, bound]
```

## Design rules

- **Typed proof header.** Every `proof Name(params): Proof[goal] { ... }`
  explicitly types the starting scope (`a: (Nat) => Real`, `ha: Proof[...]`)
  and the starting goal (`Proof[SeqLim(a, 0)]`), transpiling directly to a
  Lean 4 `theorem` signature.
- **Casts and weakenings are explicit.** `Real(n)`, `cast(hn)` and
  `epsPos.le` are written in the source; the transpiler only respells them
  into Lean notation (`(↑n : ℝ)`, `(by exact_mod_cast hn)`, `epsPos.le`).
  Nothing is inserted automatically to make the output compile.
- **Goal-mutating `take` vs. local `let`.**
  - `take` always pops off the front of the goal: `take eps: Real` and
    `take epsPos: Proof[eps > 0]` peel `∀` / `→` (`intro (eps : ℝ)` and
    `intro (epsPos : eps > 0)`), while `take N = ceil(1 / eps) + 1` supplies
    a witness for `∃` (`let N := ⌈1 / eps⌉₊ + 1` followed by `use N`, or bare
    `use ...` for anonymous `take _ = ...`).
  - `let` never mutates the goal: `let bound: Proof[...] = term` proves a
    local fact (`have bound : ... := ...`), `let invEps: Real = 1 / eps`
    defines a typed local value (`let invEps : ℝ := 1 / eps`), and untyped
    `let x = expr` emits Lean `let x := expr` (which works for both local
    data values and inferred proof facts).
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
| Shared proof AST nodes | `src/commonMain/kotlin/org/giraffemail/xcode/ast/AstNodes.kt` (`ProofNode`, `ProofParam`, `IntroNode`, `WitnessNode`, `AssertNode`, `GoalTransformNode`, `SolveNode`, `QuantifierNode`) |
| AST -> Lean | `src/commonMain/kotlin/org/giraffemail/xcode/leanparser/LeanGenerator.kt` |
| Lean spellings (tactic/lemma/operator names, cast notation) | the `LeanSyntax` table at the top of `LeanGenerator.kt` (the Lean parser inverts the same tables) |
| Lean grammar (which theorem / tactic blocks can be parsed back) | `src/commonMain/antlr/Lean.g4` |
| Lean -> AST | `src/commonMain/kotlin/org/giraffemail/xcode/leanparser/LeanParser.kt` |

`Nat` and `Real` are distinct types in the AST (`CanonicalTypes.Natural` /
`CanonicalTypes.Real`); they are *not* collapsed into `Number`, because the
Nat/Real distinction is exactly where Lean requires explicit casts.

## Round trip (Lean -> proof)

`LeanParser` covers both full `theorem Name (params) : goal := by ...`
declarations and standalone tactic blocks over the emitted Lean subset:
typed/proposition/plain `intro` (`intro (eps : ℝ)`, `intro (epsPos : eps > 0)`,
`intro x`), `let` (`let N := ...`, `let invEps : ℝ := ...`), `use`,
`rewrite [...]`, `have ... := ...`, `linarith [...]`, standalone `field_simp` /
`norm_num` / `simp`, quantifiers (`∀` / `∃`), function types (`ℕ → ℝ`),
curried application (`SeqLim a 0`, `le_ceil (1 / eps)`), and the expression
forms (ceil `⌈x⌉₊`, typed casts `(↑x : ℝ)`, `(by exact_mod_cast h)`, member
access, arithmetic, comparisons). Lemma aliases, operators and solvers are
respelled back through the inverse of the `LeanSyntax` tables
(`le_ceil` -> `ceilBound`, `≥` -> `>=`, `linarith` -> `arithmetic`, ...).
For any theorem the generator emits, `proof -> lean -> proof` and
`lean -> proof -> lean` are both the identity (covered by `LeanParserTest`
and `TranspilerCliTest`).

Typed `intro` binders (`intro (eps : ℝ)`, `intro (epsPos : eps > 0)`) and
named witnesses (`let N := ...` followed by `use N`) round-trip losslessly
back to `take eps: Real`, `take epsPos: Proof[eps > 0]`, and `take N = ...`.
Plain untyped `intro x` and bare `use <expr>` from hand-written Lean recover
as `take x` and `take _ = <expr>`.

Known ambiguity: standalone `norm_num` / `field_simp` parse back as goal
transforms, so `solve by numbers` / `solve by field` do not round-trip
(they come back as `goal.normalizeNumbers()` / `goal.fieldSimplify()`).

Parsing arbitrary Lean is out of scope: Lean's full syntax is
macro-extensible, and tactics or terms outside the emitted subset will not
parse. For standalone tactic blocks without a `theorem` header, the proof name
is recovered from the generator's header comment when present and defaults to
`Proof`.
