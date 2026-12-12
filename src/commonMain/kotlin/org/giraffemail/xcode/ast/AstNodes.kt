package org.giraffemail.xcode.ast

// --- Unified Type System ---
sealed interface TypeInfo

// --- Canonical Types for standardized metadata ---
enum class CanonicalTypes : TypeInfo {
    String,
    Number,
    Boolean,
    Void,
    Any,
    // Proof-oriented numeric types. These are kept distinct from Number on
    // purpose: in Lean, Nat and Real are different types and mixing them is
    // exactly where explicit casts are required. Collapsing them into Number
    // (as int/float/double are above) would erase that distinction.
    Natural,
    Real,
    // The type of a proposition / hypothesis in a proof.
    Proposition,
    Unknown;

    companion object {
        // Minimal fromString support for backward compatibility during transition
        fun fromString(type: String): CanonicalTypes = when (type.lowercase()) {
            "string" -> String
            "number", "int", "integer", "float", "double" -> Number
            "boolean", "bool" -> Boolean
            "void" -> Void
            "any" -> Any
            "nat", "natural" -> Natural
            "real" -> Real
            "prop", "proposition" -> Proposition
            else -> Unknown
        }
    }
}

// --- Enhanced Type Definition System for Complex Types ---
sealed class TypeDefinition : TypeInfo {
    data class Simple(val type: CanonicalTypes) : TypeDefinition()
    data class Tuple(val elementTypes: List<CanonicalTypes>) : TypeDefinition()
    data class Array(val elementType: CanonicalTypes, val isHomogeneous: Boolean = true) : TypeDefinition()
    data class Function(val paramType: TypeInfo, val returnType: TypeInfo) : TypeDefinition()
    data class Custom(val typeName: String) : TypeDefinition()
    data object Unknown : TypeDefinition()
    
    companion object {
        fun tuple(vararg types: CanonicalTypes): TypeDefinition = Tuple(types.toList())
        fun array(elementType: CanonicalTypes, homogeneous: Boolean = true): TypeDefinition = Array(elementType, homogeneous)
        fun function(paramType: TypeInfo, returnType: TypeInfo): TypeDefinition = Function(paramType, returnType)
        fun custom(typeName: String): TypeDefinition = Custom(typeName)
    }
}

// --- AST Data Classes ---
sealed interface AstNode
sealed interface StatementNode : AstNode
sealed interface ExpressionNode : AstNode

sealed interface NameContext
data object Load : NameContext // Using data object for singleton, idiomatic for fixed contexts
data object Store : NameContext // For variable assignment targets
data object Param : NameContext // For function parameters
// Potentially others like Del could be added if needed for more complex parsing

data class ModuleNode(val body: List<StatementNode>) : AstNode // Can represent the whole program
data class ExprNode(val value: ExpressionNode) : StatementNode // In Python, an expression statement. JS also has expression statements.

// Function definition node for both Python and JavaScript
data class FunctionDefNode(
    val name: String,
    val args: List<NameNode>,
    val body: List<StatementNode>,
    val decoratorList: List<ExpressionNode> = emptyList(),
    val returnType: TypeInfo = CanonicalTypes.Void,
    val paramTypes: Map<String, TypeInfo> = emptyMap(),
    val individualParamMetadata: Map<String, Map<String, String>> = emptyMap() // param name -> additional metadata
) : StatementNode

// Class definition node for object-oriented languages
data class ClassDefNode(
    val name: String,
    val baseClasses: List<ExpressionNode> = emptyList(), // For inheritance/extends
    val body: List<StatementNode>, // Methods and other class members
    val decoratorList: List<ExpressionNode> = emptyList(),
    val typeInfo: TypeInfo = CanonicalTypes.Any, // Unified type information
    val methods: List<String> = emptyList() // Method names for metadata
) : StatementNode

// Assignment statement node (x = y)
data class AssignNode(
    val target: NameNode, // Target of assignment (left side)
    val value: ExpressionNode,  // Value being assigned (right side)
    val typeInfo: TypeInfo = CanonicalTypes.Unknown // Unified type information
) : StatementNode

// Call statement (when a function call is its own statement)
data class CallStatementNode(
    val call: CallNode
) : StatementNode

data class PrintNode(val expression: ExpressionNode) : StatementNode // For print and console.log statements

// Return statement node for function returns
data class ReturnNode(
    val value: ExpressionNode? = null // Optional return value - Python allows 'return' without value
) : StatementNode

// If statement node for conditional execution
data class IfNode(
    val test: ExpressionNode,           // The condition to test
    val body: List<StatementNode>,      // Statements to execute if condition is true
    val orelse: List<StatementNode> = emptyList()  // Statements to execute if condition is false (else clause)
) : StatementNode

// For loop node for iteration
data class ForLoopNode(
    val target: NameNode,                // The loop variable (e.g., 'i' in 'for i in items')
    val iter: ExpressionNode,            // The iterable expression (e.g., 'items' in 'for i in items') 
    val body: List<StatementNode>,       // Statements to execute in the loop body
    val orelse: List<StatementNode> = emptyList()  // Optional else clause (Python only)
) : StatementNode

// --- Proof Nodes ---
// These nodes model a tactic-style proof independently of any one surface
// syntax. The proof language's parser produces them, the Lean generator
// consumes them, and the proof language's own generator can render them back.
// If the surface syntax is revised later, only the parser/generator for that
// syntax should need to change; these nodes are the stable semantics.

// A parameter in a proof signature (initial scope: data or hypothesis):
//   `a: (Nat) => Real`                               -> ProofParam("a", Function(Natural, Real))
//   `ha: Proof[forall (n: Nat) { a(n) == 1 / Real(n) }]`  -> ProofParam("ha", Proposition, proposition = ...)
data class ProofParam(
    val name: String,
    val typeInfo: TypeInfo = CanonicalTypes.Unknown,
    val proposition: ExpressionNode? = null
)

// Top-level module import in a proof file:
//   `import Mathlib`  (Lean: `import Mathlib`)
data class ImportNode(
    val module: String
) : StatementNode

// Top-level definition in a proof file:
//   `def SeqLim(a: (Nat) => Real, L: Real): Prop = ...`
data class DefNode(
    val name: String,
    val params: List<ProofParam> = emptyList(),
    val returnType: TypeInfo = CanonicalTypes.Unknown,
    val body: ExpressionNode
) : StatementNode

// A whole named proof with typed initial scope (params) and initial goal:
//   `proof OneOverNLimZero(a: (Nat) => Real, ha: Proof[...]): Proof[SeqLim(a, 0)] { ... }`
data class ProofNode(
    val name: String,
    val params: List<ProofParam> = emptyList(),
    val goal: ExpressionNode? = null,
    val body: List<StatementNode>
) : StatementNode

// Bring a variable or hypothesis into scope from the front of the goal.
// Surface examples:
//   `take eps: Real`              -> IntroNode("eps", CanonicalTypes.Real)
//   `take epsPos: Proof[eps > 0]` -> IntroNode("epsPos", CanonicalTypes.Proposition, proposition = ...)
//   `take x` (untyped Lean intro) -> IntroNode("x", CanonicalTypes.Unknown)
data class IntroNode(
    val name: String,
    val typeInfo: TypeInfo = CanonicalTypes.Unknown,
    val proposition: ExpressionNode? = null
) : StatementNode

// Provide the witness for an existential goal.
// Surface examples: `take N = ceil(1 / eps) + 1`, `take k: Nat = n + 2`, or anonymous `take _ = ...`
data class WitnessNode(
    val name: String,
    val value: ExpressionNode,
    val typeInfo: TypeInfo = CanonicalTypes.Unknown
) : StatementNode

// Assert a named intermediate fact, with an optional proposition (when
// omitted, Lean infers the type from the proof term), optional proof term,
// or optional tactic block (`let h: Proof[P] = { ... }`).
// Surface examples:
//   `let scaled: Proof[eps * Real(n) >= eps * Real(N)] = mulMono(cast(hn), epsPos.le)`
//   `let xPos: Proof[x > 0] = { solve by arithmetic [h1, h2] }`
//   `let fact = sorry`
// Casts and weakenings (e.g. `.le`) are written explicitly in the source;
// no generator inserts them automatically.
data class AssertNode(
    val name: String,
    val proposition: ExpressionNode? = null,
    val proof: ExpressionNode? = null,
    val tacticBody: List<StatementNode>? = null,
    val inlineTactic: Boolean = false
) : StatementNode

// Destructure `ceil(x)` into its Nat value and its Real upper-bound proof:
//   `let (ceilX, ceilXBound) = ceil(x)`
data class CeilDestructureNode(
    val valueName: String,
    val boundName: String,
    val expression: ExpressionNode
) : StatementNode

// Lift a Nat/Int comparison proof into a target numeric type (e.g. Real):
//   `let hnReal = Real[hn]`
data class LiftProofNode(
    val name: String,
    val proof: ExpressionNode,
    val targetType: TypeInfo = CanonicalTypes.Real
) : StatementNode

// Apply a named transformation to the current goal.
// Surface examples: `goal.rewrite(ha)`, `goal.fieldSimplify()`
data class GoalTransformNode(
    val transform: String,
    val args: List<ExpressionNode> = emptyList()
) : StatementNode

// Close (or advance) the goal with a solver, optionally naming the facts it
// may use. The facts are always listed explicitly in the source.
// Surface example: `solve by arithmetic [scaled, bound]`
data class SolveNode(
    val solver: String,
    val facts: List<String> = emptyList()
) : StatementNode

// Quantified proposition expression:
//   `forall (n: Nat) { a(n) == 1 / Real(n) }`
//   `forall (n: Nat) where (n >= N) { ... }`
//   `exists (N: Nat) { ... }`
data class QuantifierNode(
    val quantifier: String,
    val variable: String,
    val varType: TypeInfo = CanonicalTypes.Unknown,
    val body: ExpressionNode
) : ExpressionNode

// Logical implication expression:
//   `where (eps > 0) { ... }`  (Lean: `eps > 0 → ...`)
data class ImpliesNode(
    val premise: ExpressionNode,
    val conclusion: ExpressionNode
) : ExpressionNode

// Explicit cast expression:
//   `hn as Proof[Real(n) >= Real(N)]` -> Lean: `((by exact_mod_cast hn) : (↑n : ℝ) ≥ (↑N : ℝ))`
//   `n as Real`                       -> Lean: `(↑n : ℝ)`
data class CastNode(
    val expression: ExpressionNode,
    val targetType: TypeInfo = CanonicalTypes.Unknown,
    val proposition: ExpressionNode? = null
) : ExpressionNode

data class CallNode(
    val func: ExpressionNode,
    val args: List<ExpressionNode>,
    // In Python, keywords = list of keyword arguments. For JS, this might map to properties in an options object or be empty.
    val keywords: List<Any> = emptyList()
) : ExpressionNode

data class NameNode(
    val id: String, 
    val ctx: NameContext,
    val typeInfo: TypeInfo = CanonicalTypes.Unknown // Unified type information for parameter type annotations
) : ExpressionNode // Represents an identifier like a variable name.

// ConstantNode can be used for various literals like strings, numbers, booleans.
data class ConstantNode(
    val value: Any?,
    val typeInfo: TypeInfo = CanonicalTypes.Unknown // Unified type information for constants
) : ExpressionNode

// New node for member access like 'console.log' or 'object.property'
data class MemberExpressionNode(
    val obj: ExpressionNode,      // The object (e.g., 'console' which is a NameNode)
    val property: ExpressionNode  // The property (e.g., 'log' which could be a NameNode or another identifier type)
) : ExpressionNode

// New node for binary operations like '1 + 2'
data class BinaryOpNode(
    val left: ExpressionNode,
    val op: String, // e.g., "+", "-", "*", "/"
    val right: ExpressionNode,
    val typeInfo: TypeInfo = CanonicalTypes.Unknown // Unified type information for operation result
) : ExpressionNode

// New node for comparison operations like 'x > 5', 'a == b'
data class CompareNode(
    val left: ExpressionNode,
    val op: String, // e.g., "==", "!=", "<", ">", "<=", ">="
    val right: ExpressionNode
) : ExpressionNode

// New node for list/array literals like '[1, 2, 3]' or '["a", "b", "c"]'
data class ListNode(
    val elements: List<ExpressionNode>,
    val typeInfo: TypeInfo = CanonicalTypes.Unknown, // Unified type information for array elements
    val isHomogeneous: Boolean = true // Whether all elements are the same type
) : ExpressionNode

// New node for tuple literals like '["Bob", 25]' with type information
data class TupleNode(
    val elements: List<ExpressionNode>,
    val typeInfo: TypeInfo = TypeDefinition.Unknown // Unified type information, typically TypeDefinition.Tuple
) : ExpressionNode

// Node for unhandled or unknown parts of the AST, can be AstNode, StatementNode, or ExpressionNode
data class UnknownNode(val description: String) : AstNode, StatementNode, ExpressionNode

// Exception class for parsing errors
class AstParseException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
