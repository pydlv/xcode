package org.giraffemail.xcode.proofparser

import org.giraffemail.xcode.ast.*
import org.giraffemail.xcode.generated.ProofLexer
import org.giraffemail.xcode.generated.ProofParser as AntlrProofParser
import org.antlr.v4.kotlinruntime.CharStream
import org.antlr.v4.kotlinruntime.CommonTokenStream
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
        return AntlrProofParser(tokens)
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
        val proof = visit(ctx.proofDef()) as? ProofNode
            ?: UnknownNode("Invalid proof definition")
        return ModuleNode(listOf(proof))
    }

    override fun visitProofDef(ctx: AntlrProofParser.ProofDefContext): AstNode {
        val body = ctx.proofStatement().mapNotNull { visit(it) as? StatementNode }
        return ProofNode(name = ctx.proofName()?.text ?: "UnknownProof", body = body)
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
            typeInfo = resolveTypeName(ctx.typeName().text),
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

    override fun visitTakeWitness(ctx: AntlrProofParser.TakeWitnessContext): AstNode {
        val value = visit(ctx.expression()) as? ExpressionNode
            ?: UnknownNode("Invalid expression in take witness statement")
        val rawName = ctx.IDENTIFIER()?.text ?: ""
        val name = if (rawName == "_") "" else rawName
        return WitnessNode(name = name, value = value)
    }

    override fun visitProofLetAssert(ctx: AntlrProofParser.ProofLetAssertContext): AstNode {
        val expressions = ctx.expression()
        val proposition = expressions.getOrNull(0)?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid proposition in let statement")
        // Second expression is absent when `= sorry` is supplied.
        val proof = expressions.getOrNull(1)?.let { visit(it) as? ExpressionNode }
        return AssertNode(name = ctx.IDENTIFIER()?.text ?: "", proposition = proposition, proof = proof)
    }

    override fun visitSorryLetAssert(ctx: AntlrProofParser.SorryLetAssertContext): AstNode {
        return AssertNode(name = ctx.IDENTIFIER()?.text ?: "", proposition = null, proof = null)
    }

    override fun visitTypedLetAssign(ctx: AntlrProofParser.TypedLetAssignContext): AstNode {
        val name = ctx.IDENTIFIER()?.text ?: ""
        val typeInfo = resolveTypeName(ctx.typeName().text)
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

    override fun visitMemberAccess(ctx: AntlrProofParser.MemberAccessContext): AstNode {
        val obj = visit(ctx.expression()) as? ExpressionNode
            ?: UnknownNode("Invalid object in member access")
        return MemberExpressionNode(
            obj = obj,
            property = NameNode(id = ctx.IDENTIFIER()?.text ?: "", ctx = Load)
        )
    }

    override fun visitFunctionCall(ctx: AntlrProofParser.FunctionCallContext): AstNode {
        val func = visit(ctx.expression()) as? ExpressionNode
            ?: UnknownNode("Invalid function in call")
        val args = ctx.arguments()?.expression()?.mapNotNull { visit(it) as? ExpressionNode }
            ?: emptyList()
        return CallNode(func = func, args = args)
    }

    override fun visitMulDiv(ctx: AntlrProofParser.MulDivContext): AstNode {
        return binaryOp(ctx.expression(), ctx.getChild(1)?.text ?: "?")
    }

    override fun visitAddSub(ctx: AntlrProofParser.AddSubContext): AstNode {
        return binaryOp(ctx.expression(), ctx.getChild(1)?.text ?: "?")
    }

    override fun visitComparison(ctx: AntlrProofParser.ComparisonContext): AstNode {
        val expressions = ctx.expression()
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
        expressions: List<AntlrProofParser.ExpressionContext>,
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
