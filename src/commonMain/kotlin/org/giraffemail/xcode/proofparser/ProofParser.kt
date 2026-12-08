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
        return ProofNode(name = ctx.IDENTIFIER()?.text ?: "UnknownProof", body = body)
    }

    override fun visitIntroStatement(ctx: AntlrProofParser.IntroStatementContext): AstNode {
        val name = ctx.IDENTIFIER(0)?.text ?: ""
        val typeName = ctx.typeName()
        return if (typeName != null) {
            // Typed form: `intro eps: Real where epsPos: eps > 0`
            val hypName = if (ctx.IDENTIFIER().size > 1) ctx.IDENTIFIER(1)?.text else null
            val hypothesis = ctx.expression()?.let { visit(it) as? ExpressionNode }
            val canonical = CanonicalTypes.fromString(typeName.text)
            val resolvedType: TypeInfo = if (canonical != CanonicalTypes.Unknown || typeName.text.equals("unknown", ignoreCase = true)) {
                canonical
            } else {
                TypeDefinition.Custom(typeName.text)
            }
            IntroNode(
                name = name,
                typeInfo = resolvedType,
                hypothesisName = hypName,
                hypothesis = hypothesis
            )
        } else {
            // Plain form (what an intro recovered from Lean looks like):
            // `intro eps epsPos` — names only, no type or proposition.
            IntroNode(
                name = name,
                typeInfo = CanonicalTypes.Unknown,
                hypothesisName = if (ctx.IDENTIFIER().size > 1) ctx.IDENTIFIER(1)?.text else null,
                hypothesis = null
            )
        }
    }

    override fun visitWitnessStatement(ctx: AntlrProofParser.WitnessStatementContext): AstNode {
        val value = visit(ctx.expression()) as? ExpressionNode
            ?: UnknownNode("Invalid expression in witness statement")
        return WitnessNode(name = ctx.IDENTIFIER()?.text ?: "", value = value)
    }

    override fun visitAssertStatement(ctx: AntlrProofParser.AssertStatementContext): AstNode {
        val expressions = ctx.expression()
        val proposition = expressions.getOrNull(0)?.let { visit(it) as? ExpressionNode }
            ?: UnknownNode("Invalid proposition in assert statement")
        // Optional second expression: the explicit proof term after `by`
        val proof = expressions.getOrNull(1)?.let { visit(it) as? ExpressionNode }
        return AssertNode(name = ctx.IDENTIFIER()?.text ?: "", proposition = proposition, proof = proof)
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
