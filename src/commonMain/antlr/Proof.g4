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
    : letStatement
    | witnessStatement
    | goalStatement
    | solveStatement
    ;

// Uninitialized `let` introduces an input variable or hypothesis (Lean `intro`):
//   let eps: Real
//   let epsPos: Proof[eps > 0]
//   let x                           (plain form recovered from untyped Lean `intro x`)
// Initialized `let` proves a local fact (Lean `have`):
//   let bound: Proof[1 / eps < Real(N)] = ceilBound(1 / eps)
//   let bound = ceilBound(1 / eps)  (shorthand; Lean infers the proof type)
//   let fact: Proof[x > 0] = sorry  (unfinished proof -> Lean `:= by sorry`)
//   let fact = sorry
letStatement
    : 'let' IDENTIFIER ':' 'Proof' '[' expression ']' '=' ('sorry' | expression) ';'? # ProofLetAssert
    | 'let' IDENTIFIER '=' ('sorry' | expression) ';'?                                # InferredLetAssert
    | 'let' IDENTIFIER ':' 'Proof' '[' expression ']' ';'?                            # ProofLetIntro
    | 'let' IDENTIFIER ':' typeName ';'?                                              # TypedLetIntro
    | 'let' IDENTIFIER ';'?                                                           # PlainLetIntro
    ;

// witness N = ceil(1 / eps) + 1
// The name is optional: Lean's `use` erases it, so a witness recovered from
// Lean is anonymous (witness = ...).
witnessStatement: 'witness' IDENTIFIER? '=' expression ';'? ;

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
