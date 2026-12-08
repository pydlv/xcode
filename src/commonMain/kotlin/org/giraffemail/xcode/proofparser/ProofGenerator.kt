package org.giraffemail.xcode.proofparser

import org.giraffemail.xcode.ast.*
import org.giraffemail.xcode.common.AbstractAstGenerator

/**
 * Renders the shared proof AST back into the "proof" surface syntax.
 *
 * This is the other half of the syntax layer (with Proof.g4 / ProofParser):
 * when the surface syntax is revised, this generator changes with it, while
 * the AST and the Lean generator stay untouched.
 */
class ProofGenerator : AbstractAstGenerator() {

    override fun getStatementSeparator(): String = "\n"

    override fun getStatementTerminator(): String = ""

    override fun formatStringLiteral(value: String): String = "\"$value\""

    override fun formatFunctionName(name: String): String = name

    override fun visitProofNode(node: ProofNode): String {
        if (node.body.isEmpty()) {
            return "proof ${node.name} {}"
        }
        val body = node.body.joinToString("\n") { "    " + generateStatement(it) }
        return "proof ${node.name} {\n$body\n}"
    }

    override fun visitIntroNode(node: IntroNode): String {
        // Plain form for intros without type information (e.g. recovered
        // from Lean, whose intro tactic erases types and propositions).
        if (node.typeInfo == CanonicalTypes.Unknown) {
            return if (node.hypothesisName != null) {
                "intro ${node.name} ${node.hypothesisName}"
            } else {
                "intro ${node.name}"
            }
        }
        val base = "intro ${node.name}: ${formatType(node.typeInfo)}"
        return if (node.hypothesisName != null && node.hypothesis != null) {
            "$base where ${node.hypothesisName}: ${generateExpression(node.hypothesis)}"
        } else {
            base
        }
    }

    override fun visitWitnessNode(node: WitnessNode): String {
        // Anonymous form for witnesses recovered from Lean's `use`.
        return if (node.name.isEmpty()) {
            "witness = ${generateExpression(node.value)}"
        } else {
            "witness ${node.name} = ${generateExpression(node.value)}"
        }
    }

    override fun visitAssertNode(node: AssertNode): String {
        val base = "assert ${node.name}: ${generateExpression(node.proposition)}"
        return if (node.proof != null) {
            "$base by ${generateExpression(node.proof)}"
        } else {
            base
        }
    }

    override fun visitGoalTransformNode(node: GoalTransformNode): String {
        val args = generateArgumentList(node.args)
        return "goal.${node.transform}($args)"
    }

    override fun visitSolveNode(node: SolveNode): String {
        return if (node.facts.isNotEmpty()) {
            "solve by ${node.solver} [${node.facts.joinToString(", ")}]"
        } else {
            "solve by ${node.solver}"
        }
    }

    private fun formatType(typeInfo: TypeInfo): String {
        return when (typeInfo) {
            CanonicalTypes.Natural -> "Nat"
            CanonicalTypes.Real -> "Real"
            CanonicalTypes.Number -> "Number"
            CanonicalTypes.String -> "String"
            CanonicalTypes.Boolean -> "Boolean"
            CanonicalTypes.Proposition -> "Prop"
            is TypeDefinition.Custom -> typeInfo.typeName
            else -> "Unknown"
        }
    }

    // --- Nodes outside the proof language: minimal renderings so the ---
    // --- shared generator base class can be satisfied.                ---

    override fun visitPrintNode(node: PrintNode): String {
        return "print(${generateExpression(node.expression)})"
    }

    override fun visitClassDefNode(node: ClassDefNode): String {
        return "// unsupported in proof language: class ${node.name}"
    }

    override fun visitFunctionDefNode(node: FunctionDefNode): String {
        return "// unsupported in proof language: function ${node.name}"
    }

    override fun visitAssignNode(node: AssignNode): String {
        return "${node.target.id} = ${generateExpression(node.value)}"
    }

    override fun visitCallStatementNode(node: CallStatementNode): String {
        return generateExpression(node.call)
    }

    override fun visitReturnNode(node: ReturnNode): String {
        return node.value?.let { "return ${generateExpression(it)}" } ?: "return"
    }

    override fun visitCallNode(node: CallNode): String {
        val funcString = generateAtomicOperand(node.func)
        return "$funcString(${generateArgumentList(node.args)})"
    }

    override fun visitMemberExpressionNode(node: MemberExpressionNode): String {
        val objStr = generateAtomicOperand(node.obj)
        val propStr = if (node.property is NameNode) node.property.id else generateExpression(node.property)
        return "$objStr.$propStr"
    }

    override fun visitBinaryOpNode(node: BinaryOpNode): String {
        val left = generatePrecedenceOperand(node.left, node.op, isRight = false)
        val right = generatePrecedenceOperand(node.right, node.op, isRight = true)
        return "$left ${node.op} $right"
    }

    override fun visitCompareNode(node: CompareNode): String {
        val left = generatePrecedenceOperand(node.left, node.op, isRight = false)
        val right = generatePrecedenceOperand(node.right, node.op, isRight = true)
        return "$left ${node.op} $right"
    }
}
