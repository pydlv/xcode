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

Each `.proof` file can optionally declare top-level `import` and `def`
declarations, followed by a typed `proof` header specifying its initial scope
(parameters) and starting goal, transpiling directly to a self-contained Lean 4
file with a `theorem ... := by` tactic body.

## Example

Source (`samples/proof/OneOverNLimZero.proof`):

```
import Mathlib.Algebra.Order.Archimedean.Real.Basic
import Mathlib.Tactic.Linarith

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
    take eps: Real
    take epsPos: Proof[eps > 0]
    take N = ceil(1 / eps) + 1
    take n: Nat
    take hn: Proof[n >= N]
    goal.rewrite(ha)
    let nPos: Proof[Real(n) > 0] = cast(Nat.lt_of_lt_of_le(Nat.succ_pos(ceil(1 / eps)), hn))
    let ceilLe: Proof[1 / eps <= Real(ceil(1 / eps))] = ceilBound(1 / eps)
    let ceilLtN: Proof[Real(ceil(1 / eps)) < Real(N)] = cast(Nat.lt_succ_self(ceil(1 / eps)))
    let bound: Proof[1 / eps < Real(N)] = lt_of_le_of_lt(ceilLe, ceilLtN)
    let hnReal: Proof[Real(n) >= Real(N)] = cast(hn)
    goal.rewrite(sub_zero)
    goal.rewrite(abs_of_pos(one_div_pos.mpr(nPos)))
    goal.rewrite(one_div_lt(nPos, epsPos))
    solve by arithmetic [bound, hnReal]
}
```

Generated Lean:

```lean
import Mathlib.Algebra.Order.Archimedean.Real.Basic
import Mathlib.Tactic.Linarith

def SeqLim (a : ℕ → ℝ) (L : ℝ) : Prop :=
  ∀ eps : ℝ, eps > 0 → ∃ N : ℕ, ∀ n : ℕ, n ≥ N → |a n - L| < eps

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
  have nPos : (↑n : ℝ) > 0 := (by exact_mod_cast Nat.lt_of_lt_of_le (Nat.succ_pos ⌈1 / eps⌉₊) hn)
  have ceilLe : 1 / eps ≤ (↑⌈1 / eps⌉₊ : ℝ) := Nat.le_ceil (1 / eps)
  have ceilLtN : (↑⌈1 / eps⌉₊ : ℝ) < (↑N : ℝ) := (by exact_mod_cast Nat.lt_succ_self ⌈1 / eps⌉₊)
  have bound : 1 / eps < (↑N : ℝ) := lt_of_le_of_lt ceilLe ceilLtN
  have hnReal : (↑n : ℝ) ≥ (↑N : ℝ) := (by exact_mod_cast hn)
  rewrite [sub_zero]
  rewrite [abs_of_pos (one_div_pos.mpr nPos)]
  rewrite [one_div_lt nPos epsPos]
  linarith [bound, hnReal]
```

## Design rules

- **Typed proof header.** Every `proof Name(params): Proof[goal] { ... }`
  explicitly types the starting scope (`a: (Nat) => Real`, `ha: Proof[...]`)
  and the starting goal (`Proof[SeqLim(a, 0)]`), transpiling directly to a
  Lean 4 `theorem` signature.
- **Casts and weakenings are explicit.** Numeric casts (`Real(n)` or `n as Real`),
  proof casts (`hn as Proof[Real(n) >= Real(N)]` or `cast(hn)`), and weakenings
  (`epsPos.le`) are written in the source; the transpiler only respells them into
  Lean notation (`(↑n : ℝ)`, `((by exact_mod_cast hn) : (↑n : ℝ) ≥ (↑N : ℝ))`,
  `(by exact_mod_cast hn)`, `epsPos.le`). Nothing is inserted automatically to
  make the output compile.
- **Goal-mutating `take` vs. local `let`.**
  - `take` always pops off the front of the goal: `take eps: Real` and
    `take epsPos: Proof[eps > 0]` peel `∀` / `→` (`intro (eps : ℝ)` and
    `intro (epsPos : eps > 0)`), while `take N = ceil(1 / eps) + 1` (or typed
    `take N: Nat = ...`) supplies a witness for `∃` (`let N := ⌈1 / eps⌉₊ + 1`
    followed by `use ⌈1 / eps⌉₊ + 1`, or bare `use ...` for anonymous `take _ = ...`).
  - `let` never mutates the goal: `let bound: Proof[...] = term` proves a
    local fact (`have bound : ... := ...`), `let xPos: Proof[x > 0] = { ... }`
    proves a local fact using a nested tactic block (`have xPos : ... := by { ... }`),
    `let xPos: Proof[x > 0] = solve by arithmetic` proves a one-line local fact
    (`have xPos : ... := by linarith`), `let (ceilX, ceilXBound) = ceil(x)`
    destructures a ceiling into its `Nat` value and `Proof[x <= Real(ceilX)]` bound,
    `let hnReal = Real[hn]` lifts a `Nat`/`Int` comparison proof into `Real`,
    `let invEps: Real = 1 / eps` defines a typed local value (`let invEps : ℝ := 1 / eps`),
    and untyped `let x = expr` emits Lean `let x := expr` (which works for both local
    data values and inferred proof facts, including inline casts like
    `let hnReal = hn as Proof[Real(n) >= Real(N)]`).
- **Solver facts are explicit.** `solve by arithmetic [bound, hnReal]`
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
curried application (`SeqLim a 0`, `Nat.le_ceil (1 / eps)`), and the expression
forms (ceil `⌈x⌉₊`, typed casts `(↑x : ℝ)`, `(by exact_mod_cast h)`, member
access, arithmetic, comparisons). Lemma aliases, operators and solvers are
respelled back through the inverse of the `LeanSyntax` tables
(`Nat.le_ceil` -> `ceilBound`, `≥` -> `>=`, `linarith` -> `arithmetic`, ...).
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
