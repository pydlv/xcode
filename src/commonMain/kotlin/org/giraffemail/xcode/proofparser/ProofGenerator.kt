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

    override fun visitModuleNode(node: ModuleNode): String {
        if (node.body.size <= 1) {
            return super.visitModuleNode(node)
        }
        val sb = StringBuilder()
        node.body.forEachIndexed { index, stmt ->
            if (index > 0) {
                val prev = node.body[index - 1]
                val sep = if (prev is ImportNode && stmt is ImportNode) "\n" else "\n\n"
                sb.append(sep)
            }
            sb.append(generateStatement(stmt))
        }
        return sb.toString()
    }

    override fun visitImportNode(node: ImportNode): String {
        return "import ${node.module}"
    }

    override fun visitDefNode(node: DefNode): String {
        val params = node.params.joinToString(", ") { formatParam(it) }
        return "def ${node.name}($params): ${formatType(node.returnType)} =\n    ${generateExpression(node.body)}"
    }

    override fun visitProofNode(node: ProofNode): String {
        val goalStr = node.goal?.let { generateExpression(it) } ?: "_"
        val header = if (node.params.isEmpty()) {
            "proof ${node.name}(): Proof[$goalStr]"
        } else {
            val formattedParams = node.params.joinToString(",\n") { "    ${formatParam(it)}" }
            "proof ${node.name}(\n$formattedParams\n): Proof[$goalStr]"
        }
        if (node.body.isEmpty()) {
            return "$header {}"
        }
        val body = node.body.joinToString("\n") { "    " + generateStatement(it) }
        return "$header {\n$body\n}"
    }

    private fun formatParam(param: ProofParam): String {
        return if (param.proposition != null) {
            "${param.name}: Proof[${generateExpression(param.proposition)}]"
        } else {
            "${param.name}: ${formatType(param.typeInfo)}"
        }
    }

    override fun visitIntroNode(node: IntroNode): String {
        return when {
            node.proposition != null -> "take ${node.name}: Proof[${generateExpression(node.proposition)}]"
            node.typeInfo != CanonicalTypes.Unknown -> "take ${node.name}: ${formatType(node.typeInfo)}"
            else -> "take ${node.name}"
        }
    }

    override fun visitWitnessNode(node: WitnessNode): String {
        // Discard `_` for anonymous witnesses recovered from bare Lean `use`.
        val target = node.name.ifEmpty { "_" }
        return "take $target = ${generateExpression(node.value)}"
    }

    override fun visitAssertNode(node: AssertNode): String {
        val proofTerm = if (node.proof != null) generateExpression(node.proof) else "sorry"
        return if (node.proposition != null) {
            "let ${node.name}: Proof[${generateExpression(node.proposition)}] = $proofTerm"
        } else {
            "let ${node.name} = $proofTerm"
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

    override fun visitQuantifierNode(node: QuantifierNode): String {
        val typePart = if (node.varType != CanonicalTypes.Unknown) ": ${formatType(node.varType)}" else ""
        return "${node.quantifier} ${node.variable}$typePart, ${generateExpression(node.body)}"
    }

    override fun visitImpliesNode(node: ImpliesNode): String {
        val premiseStr = if (node.premise is ImpliesNode || node.premise is QuantifierNode) {
            "(${generateExpression(node.premise)})"
        } else {
            generateExpression(node.premise)
        }
        return "$premiseStr implies ${generateExpression(node.conclusion)}"
    }

    private fun formatType(typeInfo: TypeInfo): String {
        return when (typeInfo) {
            CanonicalTypes.Natural -> "Nat"
            CanonicalTypes.Real -> "Real"
            CanonicalTypes.Number -> "Number"
            CanonicalTypes.String -> "String"
            CanonicalTypes.Boolean -> "Boolean"
            CanonicalTypes.Proposition -> "Prop"
            is TypeDefinition.Function -> "(${formatType(typeInfo.paramType)}) => ${formatType(typeInfo.returnType)}"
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
        return if (node.typeInfo != CanonicalTypes.Unknown) {
            "let ${node.target.id}: ${formatType(node.typeInfo)} = ${generateExpression(node.value)}"
        } else {
            "let ${node.target.id} = ${generateExpression(node.value)}"
        }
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
