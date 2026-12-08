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

proofDef: 'proof' IDENTIFIER '{' proofStatement* '}';

proofStatement
    : introStatement
    | witnessStatement
    | assertStatement
    | goalStatement
    | solveStatement
    ;

// intro eps: Real where epsPos: eps > 0
// The plain form (intro eps epsPos) is what an intro recovered from Lean
// looks like: Lean's intro tactic erases the type and the hypothesis
// proposition, leaving only the names.
introStatement
    : 'intro' IDENTIFIER ':' typeName ('where' IDENTIFIER ':' expression)? ';'?
    | 'intro' IDENTIFIER IDENTIFIER? ';'?
    ;

// witness N = ceil(1 / eps) + 1
// The name is optional: Lean's `use` erases it, so a witness recovered from
// Lean is anonymous (witness = ...).
witnessStatement: 'witness' IDENTIFIER? '=' expression ';'? ;

// assert scaled: eps * Real(n) >= eps * Real(N) by mulMono(cast(hn), epsPos.le)
assertStatement: 'assert' IDENTIFIER ':' expression ('by' expression)? ';'? ;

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
