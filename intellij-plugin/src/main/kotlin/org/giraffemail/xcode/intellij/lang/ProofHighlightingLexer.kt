package org.giraffemail.xcode.intellij.lang

import com.intellij.lexer.LexerBase
import com.intellij.psi.tree.IElementType

/**
 * Gap-free, incremental-safe lexer for `.proof` files aligned with `Proof.g4`
 * and `CommonLexerRules.g4`.
 *
 * Unlike ANTLR's generated lexer (which skips whitespace and comments), an
 * IntelliJ lexer must emit contiguous tokens covering every character so
 * syntax highlighting, comments, and live typing work without gaps or crashes.
 */
class ProofHighlightingLexer : LexerBase() {

    private var buffer: CharSequence = ""
    private var endOffset: Int = 0
    private var tokenStart: Int = 0
    private var tokenEnd: Int = 0
    private var tokenType: IElementType? = null

    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
        this.buffer = buffer
        this.endOffset = endOffset
        this.tokenStart = startOffset
        this.tokenEnd = startOffset
        this.tokenType = null
        advance()
    }

    override fun getState(): Int = 0

    override fun getTokenType(): IElementType? = tokenType

    override fun getTokenStart(): Int = tokenStart

    override fun getTokenEnd(): Int = tokenEnd

    override fun getBufferSequence(): CharSequence = buffer

    override fun getBufferEnd(): Int = endOffset

    override fun advance() {
        if (tokenEnd >= endOffset) {
            tokenStart = endOffset
            tokenType = null
            return
        }

        tokenStart = tokenEnd
        val c = buffer[tokenStart]

        // Whitespace
        if (c.isWhitespace()) {
            var pos = tokenStart + 1
            while (pos < endOffset && buffer[pos].isWhitespace()) pos++
            tokenEnd = pos
            tokenType = ProofTokenTypes.WHITE_SPACE
            return
        }

        // Line comment: // ...
        if (c == '/' && tokenStart + 1 < endOffset && buffer[tokenStart + 1] == '/') {
            var pos = tokenStart + 2
            while (pos < endOffset && buffer[pos] != '\n' && buffer[pos] != '\r') pos++
            tokenEnd = pos
            tokenType = ProofTokenTypes.LINE_COMMENT
            return
        }

        // Block comment: /* ... */
        if (c == '/' && tokenStart + 1 < endOffset && buffer[tokenStart + 1] == '*') {
            var pos = tokenStart + 2
            while (pos + 1 < endOffset && !(buffer[pos] == '*' && buffer[pos + 1] == '/')) pos++
            tokenEnd = if (pos + 1 < endOffset) pos + 2 else endOffset
            tokenType = ProofTokenTypes.BLOCK_COMMENT
            return
        }

        // String literal
        if (c == '"' || c == '\'') {
            val quote = c
            var pos = tokenStart + 1
            while (pos < endOffset) {
                val ch = buffer[pos]
                if (ch == '\\' && pos + 1 < endOffset) {
                    pos += 2
                    continue
                }
                pos++
                if (ch == quote) break
            }
            tokenEnd = pos
            tokenType = ProofTokenTypes.STRING
            return
        }

        // Number literal: [0-9]+ ('.' [0-9]+)?
        if (c.isDigit()) {
            var pos = tokenStart + 1
            while (pos < endOffset && buffer[pos].isDigit()) pos++
            if (pos + 1 < endOffset && buffer[pos] == '.' && buffer[pos + 1].isDigit()) {
                pos++
                while (pos < endOffset && buffer[pos].isDigit()) pos++
            }
            tokenEnd = pos
            tokenType = ProofTokenTypes.NUMBER
            return
        }

        // Identifier / keyword / built-in type
        if (isIdentStart(c)) {
            var pos = tokenStart + 1
            while (pos < endOffset && isIdentPart(buffer[pos])) pos++
            tokenEnd = pos
            val word = buffer.subSequence(tokenStart, tokenEnd).toString()
            tokenType = when (word) {
                in KEYWORDS -> ProofTokenTypes.KEYWORD
                in BUILTIN_TYPES -> ProofTokenTypes.BUILTIN_TYPE
                in BUILTIN_FUNCTIONS -> ProofTokenTypes.BUILTIN_FN
                else -> ProofTokenTypes.IDENTIFIER
            }
            return
        }

        // Two-character operators: =>, >=, <=, ==, !=
        if (tokenStart + 1 < endOffset) {
            val next = buffer[tokenStart + 1]
            if ((c == '=' && (next == '>' || next == '=')) ||
                (c == '>' && next == '=') ||
                (c == '<' && next == '=') ||
                (c == '!' && next == '=')
            ) {
                tokenEnd = tokenStart + 2
                tokenType = ProofTokenTypes.OPERATOR
                return
            }
        }

        // Single-character punctuation & operators
        tokenEnd = tokenStart + 1
        tokenType = when (c) {
            '(' -> ProofTokenTypes.LPAREN
            ')' -> ProofTokenTypes.RPAREN
            '[' -> ProofTokenTypes.LBRACKET
            ']' -> ProofTokenTypes.RBRACKET
            '{' -> ProofTokenTypes.LBRACE
            '}' -> ProofTokenTypes.RBRACE
            ',' -> ProofTokenTypes.COMMA
            ':' -> ProofTokenTypes.COLON
            ';' -> ProofTokenTypes.SEMICOLON
            '.' -> ProofTokenTypes.DOT
            '+', '-', '*', '/', '<', '>', '=' -> ProofTokenTypes.OPERATOR
            else -> ProofTokenTypes.BAD_CHARACTER
        }
    }

    private fun isIdentStart(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c == '_'
    private fun isIdentPart(c: Char): Boolean = isIdentStart(c) || c in '0'..'9'

    companion object {
        val KEYWORDS = setOf(
            "import", "def", "proof", "take", "let", "goal", "solve", "by", "forall", "exists", "where", "as", "sorry"
        )
        val BUILTIN_TYPES = setOf(
            "Proof", "Real", "Nat", "Int", "Prop", "Boolean", "String", "Number"
        )
        val BUILTIN_FUNCTIONS = setOf(
            "ceil", "abs", "cast", "ceilBound", "mulMono",
            "rewrite", "simplify", "fieldSimplify", "normalizeNumbers",
            "arithmetic", "numbers", "field"
        )
    }
}
