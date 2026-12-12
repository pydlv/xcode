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

program: importDecl* defDecl* proofDef EOF;

importDecl: 'import' modulePath ';'? ;

modulePath: IDENTIFIER ('.' IDENTIFIER)* ;

defDecl
    : 'def' IDENTIFIER '(' proofParamList? ')' ':' typeExpr '=' expression ';'?
    ;

// Every proof declares its initial scope (parameters) and starting goal:
//   proof OneOverNLimZero(
//       a: (Nat) => Real,
//       ha: Proof[forall (n: Nat) { a(n) == 1 / Real(n) }]
//   ): Proof[SeqLim(a, 0)] { ... }
proofDef
    : 'proof' proofName '(' proofParamList? ')' ':' 'Proof' '[' expression ']' '{' proofStatement* '}'
    ;

proofName: IDENTIFIER | 'Proof';

proofParamList: proofParam (',' proofParam)* ','?;

proofParam
    : IDENTIFIER ':' 'Proof' '[' expression ']' # ProofParamProp
    | IDENTIFIER ':' typeExpr                   # ProofParamTyped
    ;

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
//   take N = ceil(1 / eps) + 1      (Lean: let N := ⌈1 / eps⌉₊ + 1 / use ⌈1 / eps⌉₊ + 1)
//   take N: Nat = ceil(1 / eps) + 1 (Lean: let N : ℕ := ⌈1 / eps⌉₊ + 1 / use ⌈1 / eps⌉₊ + 1)
//   take _ = ceil(1 / eps) + 1      (anonymous form recovered from bare Lean `use ...`)
takeStatement
    : 'take' IDENTIFIER ':' 'Proof' '[' expression ']' ';'? # ProofTakeIntro
    | 'take' IDENTIFIER ':' typeExpr '=' expression ';'?    # TypedTakeWitness
    | 'take' IDENTIFIER ':' typeExpr ';'?                   # TypedTakeIntro
    | 'take' IDENTIFIER '=' expression ';'?                 # TakeWitness
    | 'take' IDENTIFIER ';'?                                # PlainTakeIntro
    ;

// `let` defines a local value or proves a local fact without mutating the goal:
//   let (ceilX, ceilXBound) = ceil(x)                         (Lean: let ceilX : ℕ := ⌈x⌉₊ / have ceilXBound : ...)
//   let bound: Proof[1 / eps < Real(N)] = ceilBound(1 / eps)  (Lean: have bound : ... := ...)
//   let xPos: Proof[x > 0] = { solve by arithmetic [h1, h2] } (Lean: have xPos : ... := by { ... })
//   let xPos: Proof[x > 0] = solve by arithmetic              (Lean: have xPos : ... := by linarith)
//   let fact: Proof[x > 0] = sorry                            (Lean: have fact : ... := by sorry)
//   let fact = sorry                                          (Lean: have fact := by sorry)
//   let hnReal = Real[hn]                                     (Lean: have hnReal := hn; simp only [...] at hnReal; try push_cast at hnReal)
//   let invEps: Real = 1 / eps                                (Lean: let invEps : ℝ := 1 / eps)
//   let invEps = 1 / eps                                      (Lean: let invEps := 1 / eps)
//   let bound = ceilBound(1 / eps)                            (Lean: let bound := le_ceil(1 / eps))
letStatement
    : 'let' '(' IDENTIFIER ',' IDENTIFIER ')' '=' IDENTIFIER '(' expression ')' ';'? # DestructureLet
    | 'let' IDENTIFIER ':' 'Proof' '[' expression ']' '=' '{' proofStatement* '}' ';'? # ProofLetBlockAssert
    | 'let' IDENTIFIER ':' 'Proof' '[' expression ']' '=' solveStatement               # ProofLetSolveAssert
    | 'let' IDENTIFIER ':' 'Proof' '[' expression ']' '=' ('sorry' | expression) ';'?  # ProofLetAssert
    | 'let' IDENTIFIER ':' typeExpr '=' expression ';'?                                # TypedLetAssign
    | 'let' IDENTIFIER '=' IDENTIFIER '[' expression ']' ';'?                          # TypeLiftLet
    | 'let' IDENTIFIER '=' 'sorry' ';'?                                                # SorryLetAssert
    | 'let' IDENTIFIER '=' expression ';'?                                             # InferredLetAssign
    ;

// goal.rewrite(ha)   /   goal.fieldSimplify()
goalStatement: 'goal' '.' IDENTIFIER '(' arguments? ')' ';'? ;

// solve by arithmetic [scaled, bound]
solveStatement: 'solve' 'by' IDENTIFIER ('[' identifierList ']')? ';'? ;

typeExpr
    : '(' typeExpr (',' typeExpr)* ')' '=>' typeExpr # FunctionType
    | '(' typeExpr ')'                               # ParenType
    | IDENTIFIER                                     # NamedType
    ;

identifierList: IDENTIFIER (',' IDENTIFIER)*;

arguments: expression (',' expression)*;

expression
    : 'forall' '(' IDENTIFIER (':' typeExpr)? ')' ('where' '(' expression ')')? '{' expression '}' # ForallExpr
    | 'exists' '(' IDENTIFIER (':' typeExpr)? ')' '{' expression '}'                                # ExistsExpr
    | 'where' '(' expression ')' '{' expression '}'                                                 # Implication
    | infixExpr                                                                                     # InfixExpression
    ;

infixExpr
    : infixExpr '.' IDENTIFIER                                      # MemberAccess
    | infixExpr '(' arguments? ')'                                  # FunctionCall
    | infixExpr 'as' 'Proof' '[' expression ']'                     # ProofCast
    | infixExpr 'as' typeExpr                                       # TypeCast
    | infixExpr ('*' | '/') infixExpr                               # MulDiv
    | infixExpr ('+' | '-') infixExpr                               # AddSub
    | infixExpr ('>=' | '<=' | '>' | '<' | '==' | '!=') infixExpr   # Comparison
    | '(' expression ')'                                            # Paren
    | NUMBER                                                        # NumberLiteral
    | IDENTIFIER                                                    # Identifier
    ;

// Lexer rules (IDENTIFIER, NUMBER, STRING_LITERAL, whitespace and comments)
// are imported from CommonLexerRules.
