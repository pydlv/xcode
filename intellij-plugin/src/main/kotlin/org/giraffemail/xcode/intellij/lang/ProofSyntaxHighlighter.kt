package org.giraffemail.xcode.intellij.lang

import com.intellij.lexer.Lexer
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.HighlighterColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.colors.TextAttributesKey.createTextAttributesKey
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.tree.IElementType

class ProofSyntaxHighlighter : SyntaxHighlighterBase() {

    override fun getHighlightingLexer(): Lexer = ProofHighlightingLexer()

    override fun getTokenHighlights(tokenType: IElementType): Array<TextAttributesKey> = when (tokenType) {
        ProofTokenTypes.KEYWORD -> KEYWORD_KEYS
        ProofTokenTypes.BUILTIN_TYPE -> BUILTIN_TYPE_KEYS
        ProofTokenTypes.BUILTIN_FN -> BUILTIN_FN_KEYS
        ProofTokenTypes.IDENTIFIER -> IDENTIFIER_KEYS
        ProofTokenTypes.NUMBER -> NUMBER_KEYS
        ProofTokenTypes.STRING -> STRING_KEYS
        ProofTokenTypes.OPERATOR -> OPERATOR_KEYS
        ProofTokenTypes.LPAREN, ProofTokenTypes.RPAREN -> PARENTHESES_KEYS
        ProofTokenTypes.LBRACKET, ProofTokenTypes.RBRACKET -> BRACKETS_KEYS
        ProofTokenTypes.LBRACE, ProofTokenTypes.RBRACE -> BRACES_KEYS
        ProofTokenTypes.COMMA -> COMMA_KEYS
        ProofTokenTypes.SEMICOLON -> SEMICOLON_KEYS
        ProofTokenTypes.DOT -> DOT_KEYS
        ProofTokenTypes.LINE_COMMENT -> LINE_COMMENT_KEYS
        ProofTokenTypes.BLOCK_COMMENT -> BLOCK_COMMENT_KEYS
        ProofTokenTypes.BAD_CHARACTER -> BAD_CHAR_KEYS
        else -> EMPTY_KEYS
    }

    companion object {
        val KEYWORD = createTextAttributesKey("PROOF_KEYWORD", DefaultLanguageHighlighterColors.KEYWORD)
        val BUILTIN_TYPE = createTextAttributesKey("PROOF_BUILTIN_TYPE", DefaultLanguageHighlighterColors.CLASS_NAME)
        val BUILTIN_FN = createTextAttributesKey("PROOF_BUILTIN_FN", DefaultLanguageHighlighterColors.PREDEFINED_SYMBOL)
        val IDENTIFIER = createTextAttributesKey("PROOF_IDENTIFIER", DefaultLanguageHighlighterColors.IDENTIFIER)
        val NUMBER = createTextAttributesKey("PROOF_NUMBER", DefaultLanguageHighlighterColors.NUMBER)
        val STRING = createTextAttributesKey("PROOF_STRING", DefaultLanguageHighlighterColors.STRING)
        val OPERATOR = createTextAttributesKey("PROOF_OPERATOR", DefaultLanguageHighlighterColors.OPERATION_SIGN)
        val PARENTHESES = createTextAttributesKey("PROOF_PARENTHESES", DefaultLanguageHighlighterColors.PARENTHESES)
        val BRACKETS = createTextAttributesKey("PROOF_BRACKETS", DefaultLanguageHighlighterColors.BRACKETS)
        val BRACES = createTextAttributesKey("PROOF_BRACES", DefaultLanguageHighlighterColors.BRACES)
        val COMMA = createTextAttributesKey("PROOF_COMMA", DefaultLanguageHighlighterColors.COMMA)
        val SEMICOLON = createTextAttributesKey("PROOF_SEMICOLON", DefaultLanguageHighlighterColors.SEMICOLON)
        val DOT = createTextAttributesKey("PROOF_DOT", DefaultLanguageHighlighterColors.DOT)
        val LINE_COMMENT = createTextAttributesKey("PROOF_LINE_COMMENT", DefaultLanguageHighlighterColors.LINE_COMMENT)
        val BLOCK_COMMENT = createTextAttributesKey("PROOF_BLOCK_COMMENT", DefaultLanguageHighlighterColors.BLOCK_COMMENT)
        val BAD_CHARACTER = createTextAttributesKey("PROOF_BAD_CHARACTER", HighlighterColors.BAD_CHARACTER)

        private val KEYWORD_KEYS = arrayOf(KEYWORD)
        private val BUILTIN_TYPE_KEYS = arrayOf(BUILTIN_TYPE)
        private val BUILTIN_FN_KEYS = arrayOf(BUILTIN_FN)
        private val IDENTIFIER_KEYS = arrayOf(IDENTIFIER)
        private val NUMBER_KEYS = arrayOf(NUMBER)
        private val STRING_KEYS = arrayOf(STRING)
        private val OPERATOR_KEYS = arrayOf(OPERATOR)
        private val PARENTHESES_KEYS = arrayOf(PARENTHESES)
        private val BRACKETS_KEYS = arrayOf(BRACKETS)
        private val BRACES_KEYS = arrayOf(BRACES)
        private val COMMA_KEYS = arrayOf(COMMA)
        private val SEMICOLON_KEYS = arrayOf(SEMICOLON)
        private val DOT_KEYS = arrayOf(DOT)
        private val LINE_COMMENT_KEYS = arrayOf(LINE_COMMENT)
        private val BLOCK_COMMENT_KEYS = arrayOf(BLOCK_COMMENT)
        private val BAD_CHAR_KEYS = arrayOf(BAD_CHARACTER)
        private val EMPTY_KEYS = emptyArray<TextAttributesKey>()
    }
}

class ProofSyntaxHighlighterFactory : SyntaxHighlighterFactory() {
    override fun getSyntaxHighlighter(project: Project?, virtualFile: VirtualFile?): SyntaxHighlighter =
        ProofSyntaxHighlighter()
}
