package org.giraffemail.xcode.intellij.lang

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.extapi.psi.PsiFileBase
import com.intellij.lang.ASTNode
import com.intellij.lang.ParserDefinition
import com.intellij.lang.PsiBuilder
import com.intellij.lang.PsiParser
import com.intellij.lexer.Lexer
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IFileElementType
import com.intellij.psi.tree.TokenSet

class ProofPsiFile(viewProvider: FileViewProvider) : PsiFileBase(viewProvider, ProofLanguage) {
    override fun getFileType(): FileType = ProofFileType.INSTANCE
    override fun toString(): String = "Proof File"
}

/**
 * Minimal PSI parser that wraps the token stream in a root [ProofPsiFile].
 * Full grammar validation and transpilation are handled by xcode's ANTLR
 * `ProofParser` in [org.giraffemail.xcode.proofparser.ProofToLeanBridge].
 */
private class ProofPsiParser : PsiParser {
    override fun parse(root: IElementType, builder: PsiBuilder): ASTNode {
        val rootMarker = builder.mark()
        while (!builder.eof()) {
            builder.advanceLexer()
        }
        rootMarker.done(root)
        return builder.treeBuilt
    }
}

class ProofParserDefinition : ParserDefinition {
    override fun createLexer(project: Project?): Lexer = ProofHighlightingLexer()

    override fun createParser(project: Project?): PsiParser = ProofPsiParser()

    override fun getFileNodeType(): IFileElementType = FILE

    override fun getCommentTokens(): TokenSet = ProofTokenTypes.COMMENTS

    override fun getStringLiteralElements(): TokenSet = ProofTokenTypes.STRINGS

    override fun createElement(node: ASTNode): PsiElement = ASTWrapperPsiElement(node)

    override fun createFile(viewProvider: FileViewProvider): PsiFile = ProofPsiFile(viewProvider)

    companion object {
        @JvmField
        val FILE = IFileElementType(ProofLanguage)
    }
}
