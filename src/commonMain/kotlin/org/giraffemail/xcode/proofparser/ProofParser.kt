package org.giraffemail.xcode.proofparser

import org.giraffemail.xcode.ast.*
import org.giraffemail.xcode.generated.ProofLexer
import org.giraffemail.xcode.generated.ProofParser as AntlrProofParser
import org.antlr.v4.kotlinruntime.BaseErrorListener
import org.antlr.v4.kotlinruntime.CharStream
import org.antlr.v4.kotlinruntime.CommonTokenStream
import org.antlr.v4.kotlinruntime.RecognitionException
import org.antlr.v4.kotlinruntime.Recognizer
import org.antlr.v4.kotlinruntime.tree.ParseTreeVisitor
import org.giraffemail.xcode.generated.ProofBaseVisitor
import org.giraffemail.xcode.parserbase.AbstractAntlrParser
import org.giraffemail.xcode.common.ParserUtils

/**
 * Parser for the "proof" surface language (see Proof.g4).
 *
 * This file, together with Proof.g4, is the syntax layer: if the surface
 * syntax is revised, this is one of the two places that should change. The
 * AST nodes it produces (ProofNode, IntroNode, ...) are syntax-independent.
 */
object ProofParser : AbstractAntlrParser<ProofLexer, AntlrProofParser, AntlrProofParser.ProgramContext>() {

    override fun createLexer(charStream: CharStream): ProofLexer {
        return ProofLexer(charStream)
    }

    override fun createAntlrParser(tokens: CommonTokenStream): AntlrProofParser {
        return AntlrProofParser(tokens).apply {
            removeErrorListeners()
            addErrorListener(object : BaseErrorListener() {
                override fun syntaxError(
                    recognizer: Recognizer<*, *>,
                    offendingSymbol: Any?,
                    line: Int,
                    charPositionInLine: Int,
                    msg: String,
                    e: RecognitionException?
                ) {
                    throw AstParseException("Proof syntax error at $line:$charPositionInLine: $msg", e)
                }
            })
        }
    }

    override fun invokeEntryPoint(parser: AntlrProofParser): AntlrProofParser.ProgramContext {
        return parser.program()
    }

    override fun createAstBuilder(): ParseTreeVisitor<AstNode> {
        return ProofAstBuilder()
    }

    override fun getLanguageName(): String {
        return "Proof"
    }
}

// Visitor to convert the ANTLR parse tree for a proof into the shared AST.
class ProofAstBuilder : ProofBaseVisitor<AstNode>() {

    override fun visitProgram(ctx: AntlrProofParser.ProgramContext): AstNode {
        val statements = mutableListOf<StatementNode>()
        ctx.importDecl().forEach { imp ->
            (visit(imp) as? StatementNode)?.let { statements.add(it) }
        }
        ctx.defDecl().forEach { def ->
            (visit(def) as? StatementNode)?.let { statements.add(it) }
        }
        val proof = visit(ctx.proofDef()) as? ProofNode
            ?: UnknownNode("Invalid proof definition")
        statements.add(proof)
        return ModuleNode(statements)
    }

    override fun visitImportDecl(ctx: AntlrProofParser.ImportDeclContext): AstNode {
        return ImportNode(module = ctx.modulePath()?.text ?: "")
    }

    override fun visitDefDecl(ctx: AntlrProofParser.DefDeclContext): AstNode {
        val name = ctx.IDENTIFIER()?.text ?: ""
        val params = ctx.proofParamList()?.proofParam()?.map { buildProofParam(it) } ?: emptyList()
        val returnType = ctx.typeExpr()?.let { resolveTypeExpr(it) } ?: CanonicalTypes.Unknown
        val body = ctx.expression()?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid body in def declaration")
        return DefNode(name = name, params = params, returnType = returnType, body = body)
    }

    override fun visitProofDef(ctx: AntlrProofParser.ProofDefContext): AstNode {
        val params = ctx.proofParamList()?.proofParam()?.map { buildProofParam(it) } ?: emptyList()
        val goal = ctx.expression()?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid goal in proof signature")
        val body = ctx.proofStatement().mapNotNull { visit(it) as? StatementNode }
        return ProofNode(
            name = ctx.proofName()?.text ?: "UnknownProof",
            params = params,
            goal = goal,
            body = body
        )
    }

    private fun buildProofParam(ctx: AntlrProofParser.ProofParamContext): ProofParam {
        return when (ctx) {
            is AntlrProofParser.ProofParamPropContext -> {
                val proposition = visit(ctx.expression()) as? ExpressionNode
                    ?: UnknownNode("Invalid proposition in proof parameter")
                ProofParam(
                    name = ctx.IDENTIFIER()?.text ?: "",
                    typeInfo = CanonicalTypes.Proposition,
                    proposition = proposition
                )
            }
            is AntlrProofParser.ProofParamTypedContext -> {
                ProofParam(
                    name = ctx.IDENTIFIER()?.text ?: "",
                    typeInfo = resolveTypeExpr(ctx.typeExpr()),
                    proposition = null
                )
            }
            else -> ProofParam(name = "", typeInfo = CanonicalTypes.Unknown, proposition = null)
        }
    }

    override fun visitProofTakeIntro(ctx: AntlrProofParser.ProofTakeIntroContext): AstNode {
        val proposition = visit(ctx.expression()) as? ExpressionNode
            ?: UnknownNode("Invalid proposition in take statement")
        return IntroNode(
            name = ctx.IDENTIFIER()?.text ?: "",
            typeInfo = CanonicalTypes.Proposition,
            proposition = proposition
        )
    }

    override fun visitTypedTakeIntro(ctx: AntlrProofParser.TypedTakeIntroContext): AstNode {
        return IntroNode(
            name = ctx.IDENTIFIER()?.text ?: "",
            typeInfo = resolveTypeExpr(ctx.typeExpr()),
            proposition = null
        )
    }

    override fun visitPlainTakeIntro(ctx: AntlrProofParser.PlainTakeIntroContext): AstNode {
        return IntroNode(
            name = ctx.IDENTIFIER()?.text ?: "",
            typeInfo = CanonicalTypes.Unknown,
            proposition = null
        )
    }

    override fun visitTypedTakeWitness(ctx: AntlrProofParser.TypedTakeWitnessContext): AstNode {
        val value = visit(ctx.expression()) as? ExpressionNode
            ?: UnknownNode("Invalid expression in take witness statement")
        val rawName = ctx.IDENTIFIER()?.text ?: ""
        val name = if (rawName == "_") "" else rawName
        return WitnessNode(
            name = name,
            value = value,
            typeInfo = resolveTypeExpr(ctx.typeExpr())
        )
    }

    override fun visitTakeWitness(ctx: AntlrProofParser.TakeWitnessContext): AstNode {
        val value = visit(ctx.expression()) as? ExpressionNode
            ?: UnknownNode("Invalid expression in take witness statement")
        val rawName = ctx.IDENTIFIER()?.text ?: ""
        val name = if (rawName == "_") "" else rawName
        return WitnessNode(name = name, value = value)
    }

    override fun visitDestructureLet(ctx: AntlrProofParser.DestructureLetContext): AstNode {
        val ids = ctx.IDENTIFIER()
        val valueName = ids.getOrNull(0)?.text ?: ""
        val boundName = ids.getOrNull(1)?.text ?: ""
        val fnName = ids.getOrNull(2)?.text ?: ""
        if (fnName != "ceil") {
            throw AstParseException("Unsupported destructuring function '$fnName' (expected 'ceil')")
        }
        val expression = ctx.expression()?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid expression in ceil destructuring let")
        return CeilDestructureNode(
            valueName = valueName,
            boundName = boundName,
            expression = expression
        )
    }

    override fun visitProofLetBlockAssert(ctx: AntlrProofParser.ProofLetBlockAssertContext): AstNode {
        val proposition = ctx.expression()?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid proposition in let statement")
        val body = ctx.proofStatement().mapNotNull { visit(it) as? StatementNode }
        return AssertNode(
            name = ctx.IDENTIFIER()?.text ?: "",
            proposition = proposition,
            proof = null,
            tacticBody = body,
            inlineTactic = false
        )
    }

    override fun visitProofLetSolveAssert(ctx: AntlrProofParser.ProofLetSolveAssertContext): AstNode {
        val proposition = ctx.expression()?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid proposition in let statement")
        val solveStmt = ctx.solveStatement()?.let { visit(it) as? StatementNode }
            ?: UnknownNode("Invalid solve statement in let statement")
        return AssertNode(
            name = ctx.IDENTIFIER()?.text ?: "",
            proposition = proposition,
            proof = null,
            tacticBody = listOf(solveStmt),
            inlineTactic = true
        )
    }

    override fun visitProofLetAssert(ctx: AntlrProofParser.ProofLetAssertContext): AstNode {
        val expressions = ctx.expression()
        val proposition = expressions.getOrNull(0)?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid proposition in let statement")
        // Second expression is absent when `= sorry` is supplied.
        val proof = expressions.getOrNull(1)?.let { visit(it) as? ExpressionNode }
        return AssertNode(name = ctx.IDENTIFIER()?.text ?: "", proposition = proposition, proof = proof)
    }

    override fun visitTypeLiftLet(ctx: AntlrProofParser.TypeLiftLetContext): AstNode {
        val ids = ctx.IDENTIFIER()
        val name = ids.getOrNull(0)?.text ?: ""
        val typeName = ids.getOrNull(1)?.text ?: ""
        if (typeName != "Real") {
            throw AstParseException("Unsupported proof lift target '$typeName' (expected 'Real')")
        }
        val proof = ctx.expression()?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid proof expression in Real[...] lift")
        return LiftProofNode(
            name = name,
            proof = proof,
            targetType = resolveTypeName(typeName)
        )
    }

    override fun visitSorryLetAssert(ctx: AntlrProofParser.SorryLetAssertContext): AstNode {
        return AssertNode(name = ctx.IDENTIFIER()?.text ?: "", proposition = null, proof = null)
    }

    override fun visitTypedLetAssign(ctx: AntlrProofParser.TypedLetAssignContext): AstNode {
        val name = ctx.IDENTIFIER()?.text ?: ""
        val typeInfo = resolveTypeExpr(ctx.typeExpr())
        val value = visit(ctx.expression()) as? ExpressionNode
            ?: UnknownNode("Invalid expression in let statement")
        return AssignNode(
            target = NameNode(id = name, ctx = Store, typeInfo = typeInfo),
            value = value,
            typeInfo = typeInfo
        )
    }

    override fun visitInferredLetAssign(ctx: AntlrProofParser.InferredLetAssignContext): AstNode {
        val name = ctx.IDENTIFIER()?.text ?: ""
        val value = visit(ctx.expression()) as? ExpressionNode
            ?: UnknownNode("Invalid expression in let statement")
        return AssignNode(
            target = NameNode(id = name, ctx = Store),
            value = value,
            typeInfo = CanonicalTypes.Unknown
        )
    }

    private fun resolveTypeExpr(ctx: AntlrProofParser.TypeExprContext): TypeInfo {
        return when (ctx) {
            is AntlrProofParser.FunctionTypeContext -> {
                val types = ctx.typeExpr().map { resolveTypeExpr(it) }
                // Curried right-associative fold: (A, B) => C becomes Function(A, Function(B, C))
                val returnType = types.last()
                types.dropLast(1).foldRight(returnType) { param, acc ->
                    TypeDefinition.Function(param, acc)
                }
            }
            is AntlrProofParser.ParenTypeContext -> resolveTypeExpr(ctx.typeExpr())
            is AntlrProofParser.NamedTypeContext -> resolveTypeName(ctx.IDENTIFIER().text)
            else -> CanonicalTypes.Unknown
        }
    }

    private fun resolveTypeName(typeText: String): TypeInfo {
        return if (typeText == "Int") {
            TypeDefinition.Custom("Int")
        } else {
            val canonical = CanonicalTypes.fromString(typeText)
            if (canonical != CanonicalTypes.Unknown || typeText.equals("unknown", ignoreCase = true)) {
                canonical
            } else {
                TypeDefinition.Custom(typeText)
            }
        }
    }

    override fun visitGoalStatement(ctx: AntlrProofParser.GoalStatementContext): AstNode {
        val args = ctx.arguments()?.expression()?.mapNotNull { visit(it) as? ExpressionNode }
            ?: emptyList()
        return GoalTransformNode(transform = ctx.IDENTIFIER()?.text ?: "", args = args)
    }

    override fun visitSolveStatement(ctx: AntlrProofParser.SolveStatementContext): AstNode {
        val facts = ctx.identifierList()?.IDENTIFIER()?.map { it.text } ?: emptyList()
        return SolveNode(solver = ctx.IDENTIFIER()?.text ?: "", facts = facts)
    }

    // --- Expressions ---

    override fun visitForallExpr(ctx: AntlrProofParser.ForallExprContext): AstNode {
        val variable = ctx.IDENTIFIER()?.text ?: ""
        val varType = ctx.typeExpr()?.let { resolveTypeExpr(it) } ?: CanonicalTypes.Unknown
        val expressions = ctx.expression()
        val body = if (expressions.size == 2) {
            val guard = visit(expressions[0]) as? ExpressionNode
                ?: UnknownNode("Invalid guard in forall where clause")
            val inner = visit(expressions[1]) as? ExpressionNode
                ?: UnknownNode("Invalid body in forall")
            ImpliesNode(premise = guard, conclusion = inner)
        } else {
            expressions.firstOrNull()?.let { visit(it) as? ExpressionNode }
                ?: UnknownNode("Invalid body in forall")
        }
        return QuantifierNode(
            quantifier = "forall",
            variable = variable,
            varType = varType,
            body = body
        )
    }

    override fun visitExistsExpr(ctx: AntlrProofParser.ExistsExprContext): AstNode {
        val variable = ctx.IDENTIFIER()?.text ?: ""
        val varType = ctx.typeExpr()?.let { resolveTypeExpr(it) } ?: CanonicalTypes.Unknown
        val body = ctx.expression()?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid body in exists")
        return QuantifierNode(
            quantifier = "exists",
            variable = variable,
            varType = varType,
            body = body
        )
    }

    override fun visitImplication(ctx: AntlrProofParser.ImplicationContext): AstNode {
        val expressions = ctx.expression()
        val premise = expressions.getOrNull(0)?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid premise in where clause")
        val conclusion = expressions.getOrNull(1)?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid body in where clause")
        return ImpliesNode(premise = premise, conclusion = conclusion)
    }

    override fun visitInfixExpression(ctx: AntlrProofParser.InfixExpressionContext): AstNode {
        return visit(ctx.infixExpr())
    }

    override fun visitMemberAccess(ctx: AntlrProofParser.MemberAccessContext): AstNode {
        val obj = visit(ctx.infixExpr()) as? ExpressionNode
            ?: UnknownNode("Invalid object in member access")
        return MemberExpressionNode(
            obj = obj,
            property = NameNode(id = ctx.IDENTIFIER()?.text ?: "", ctx = Load)
        )
    }

    override fun visitFunctionCall(ctx: AntlrProofParser.FunctionCallContext): AstNode {
        val func = visit(ctx.infixExpr()) as? ExpressionNode
            ?: UnknownNode("Invalid function in call")
        val args = ctx.arguments()?.expression()?.mapNotNull { visit(it) as? ExpressionNode }
            ?: emptyList()
        return CallNode(func = func, args = args)
    }

    override fun visitProofCast(ctx: AntlrProofParser.ProofCastContext): AstNode {
        val expr = visit(ctx.infixExpr()) as? ExpressionNode
            ?: UnknownNode("Invalid expression in proof cast")
        val prop = visit(ctx.expression()) as? ExpressionNode
            ?: UnknownNode("Invalid target proposition in proof cast")
        return CastNode(
            expression = expr,
            targetType = CanonicalTypes.Proposition,
            proposition = prop
        )
    }

    override fun visitTypeCast(ctx: AntlrProofParser.TypeCastContext): AstNode {
        val expr = visit(ctx.infixExpr()) as? ExpressionNode
            ?: UnknownNode("Invalid expression in type cast")
        val targetType = resolveTypeExpr(ctx.typeExpr())
        return CastNode(
            expression = expr,
            targetType = targetType,
            proposition = null
        )
    }

    override fun visitMulDiv(ctx: AntlrProofParser.MulDivContext): AstNode {
        return binaryOp(ctx.infixExpr(), ctx.getChild(1)?.text ?: "?")
    }

    override fun visitAddSub(ctx: AntlrProofParser.AddSubContext): AstNode {
        return binaryOp(ctx.infixExpr(), ctx.getChild(1)?.text ?: "?")
    }

    override fun visitComparison(ctx: AntlrProofParser.ComparisonContext): AstNode {
        val expressions = ctx.infixExpr()
        val left = expressions.getOrNull(0)?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid left expression in comparison")
        val right = expressions.getOrNull(1)?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid right expression in comparison")
        return ParserUtils.createComparisonNode(left, ctx.getChild(1)?.text ?: "==", right)
    }

    override fun visitParen(ctx: AntlrProofParser.ParenContext): AstNode {
        return ctx.expression()?.let { visit(it) } ?: UnknownNode("Invalid parenthesised expression")
    }

    override fun visitNumberLiteral(ctx: AntlrProofParser.NumberLiteralContext): AstNode {
        val numText = ctx.NUMBER()?.text ?: "0"
        val doubleValue = numText.toDoubleOrNull() ?: 0.0
        val normalizedValue = if (doubleValue == doubleValue.toInt().toDouble()) {
            doubleValue.toInt()
        } else {
            doubleValue
        }
        return ConstantNode(normalizedValue, CanonicalTypes.Number)
    }

    override fun visitIdentifier(ctx: AntlrProofParser.IdentifierContext): AstNode {
        return NameNode(ctx.IDENTIFIER()?.text ?: "", Load)
    }

    private fun binaryOp(
        expressions: List<AntlrProofParser.InfixExprContext>,
        op: String
    ): AstNode {
        val left = expressions.getOrNull(0)?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid left expression in binary operation")
        val right = expressions.getOrNull(1)?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid right expression in binary operation")
        return BinaryOpNode(left, op, right)
    }

    override fun defaultResult(): AstNode {
        return UnknownNode("Unhandled ANTLR Proof node")
    }

    override fun aggregateResult(aggregate: AstNode, nextResult: AstNode): AstNode {
        return nextResult
    }
}
