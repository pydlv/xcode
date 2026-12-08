grammar Proof;

import CommonLexerRules; // Import common lexer rules

// The "proof" surface language: an ergonomic, Kotlin/TypeScript-flavoured
// syntax for tactic-style proofs, designed to transpile to Lean.
//
// Design notes:
// - This grammar is intentionally the ONLY place most surface-syntax
//   decisions live. It produces the shared proof AST nodes (ProofNode,
//   IntroNode, WitnessNode, AssertNode, GoalTransformNode, SolveNode), so
//   revising the syntax should mean editing this file and ProofParser, and
//   nothing downstream (in particular not the Lean generator).
// - Casts and weakenings are explicit in this syntax (e.g. Real(n),
//   cast(hn), epsPos.le). Nothing is inserted automatically.

program: proofDef EOF;

proofDef: 'proof' proofName '{' proofStatement* '}';

proofName: IDENTIFIER | 'Proof';

proofStatement
    : takeStatement
    | letStatement
    | goalStatement
    | solveStatement
    ;

// `take` pops one binder or existential witness off the front of the goal:
//   take eps: Real                  (Lean: intro (eps : ℝ))
//   take epsPos: Proof[eps > 0]     (Lean: intro (epsPos : eps > 0))
//   take x                          (plain form recovered from untyped Lean `intro x`)
//   take N = ceil(1 / eps) + 1      (Lean: let N := ⌈1 / eps⌉₊ + 1 / use N)
//   take = ceil(1 / eps) + 1        (anonymous form recovered from bare Lean `use ...`)
takeStatement
    : 'take' IDENTIFIER ':' 'Proof' '[' expression ']' ';'? # ProofTakeIntro
    | 'take' IDENTIFIER ':' typeName ';'?                   # TypedTakeIntro
    | 'take' IDENTIFIER? '=' expression ';'?                # TakeWitness
    | 'take' IDENTIFIER ';'?                                # PlainTakeIntro
    ;

// `let` defines a local value or proves a local fact without mutating the goal:
//   let bound: Proof[1 / eps < Real(N)] = ceilBound(1 / eps)  (Lean: have bound : ... := ...)
//   let fact: Proof[x > 0] = sorry                            (Lean: have fact : ... := by sorry)
//   let fact = sorry                                          (Lean: have fact := by sorry)
//   let invEps: Real = 1 / eps                                (Lean: let invEps : ℝ := 1 / eps)
//   let invEps = 1 / eps                                      (Lean: let invEps := 1 / eps)
//   let bound = ceilBound(1 / eps)                            (Lean: let bound := le_ceil(1 / eps))
letStatement
    : 'let' IDENTIFIER ':' 'Proof' '[' expression ']' '=' ('sorry' | expression) ';'? # ProofLetAssert
    | 'let' IDENTIFIER ':' typeName '=' expression ';'?                               # TypedLetAssign
    | 'let' IDENTIFIER '=' 'sorry' ';'?                                               # SorryLetAssert
    | 'let' IDENTIFIER '=' expression ';'?                                            # InferredLetAssign
    ;

// goal.rewrite(ha)   /   goal.fieldSimplify()
goalStatement: 'goal' '.' IDENTIFIER '(' arguments? ')' ';'? ;

// solve by arithmetic [scaled, bound]
solveStatement: 'solve' 'by' IDENTIFIER ('[' identifierList ']')? ';'? ;

typeName: IDENTIFIER;

identifierList: IDENTIFIER (',' IDENTIFIER)*;

arguments: expression (',' expression)*;

expression
    : expression '.' IDENTIFIER                                # MemberAccess
    | expression '(' arguments? ')'                            # FunctionCall
    | expression ('*' | '/') expression                        # MulDiv
    | expression ('+' | '-') expression                        # AddSub
    | expression ('>=' | '<=' | '>' | '<' | '==' | '!=') expression # Comparison
    | '(' expression ')'                                       # Paren
    | NUMBER                                                   # NumberLiteral
    | IDENTIFIER                                               # Identifier
    ;

// Lexer rules (IDENTIFIER, NUMBER, STRING_LITERAL, whitespace and comments)
// are imported from CommonLexerRules.
