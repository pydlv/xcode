package org.giraffemail.xcode.intellij.lang

import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet

class ProofTokenType(debugName: String) : IElementType(debugName, ProofLanguage) {
    override fun toString(): String = "ProofTokenType.${super.toString()}"
}

object ProofTokenTypes {
    @JvmField val KEYWORD = ProofTokenType("KEYWORD")
    @JvmField val BUILTIN_TYPE = ProofTokenType("BUILTIN_TYPE")
    @JvmField val BUILTIN_FN = ProofTokenType("BUILTIN_FN")
    @JvmField val IDENTIFIER = ProofTokenType("IDENTIFIER")
    @JvmField val NUMBER = ProofTokenType("NUMBER")
    @JvmField val STRING = ProofTokenType("STRING")
    @JvmField val OPERATOR = ProofTokenType("OPERATOR")
    @JvmField val LPAREN = ProofTokenType("LPAREN")
    @JvmField val RPAREN = ProofTokenType("RPAREN")
    @JvmField val LBRACKET = ProofTokenType("LBRACKET")
    @JvmField val RBRACKET = ProofTokenType("RBRACKET")
    @JvmField val LBRACE = ProofTokenType("LBRACE")
    @JvmField val RBRACE = ProofTokenType("RBRACE")
    @JvmField val COMMA = ProofTokenType("COMMA")
    @JvmField val COLON = ProofTokenType("COLON")
    @JvmField val SEMICOLON = ProofTokenType("SEMICOLON")
    @JvmField val DOT = ProofTokenType("DOT")
    @JvmField val LINE_COMMENT = ProofTokenType("LINE_COMMENT")
    @JvmField val BLOCK_COMMENT = ProofTokenType("BLOCK_COMMENT")
    @JvmField val WHITE_SPACE = TokenType.WHITE_SPACE
    @JvmField val BAD_CHARACTER = TokenType.BAD_CHARACTER

    @JvmField val COMMENTS = TokenSet.create(LINE_COMMENT, BLOCK_COMMENT)
    @JvmField val STRINGS = TokenSet.create(STRING)
    @JvmField val WHITESPACES = TokenSet.create(WHITE_SPACE)
}
