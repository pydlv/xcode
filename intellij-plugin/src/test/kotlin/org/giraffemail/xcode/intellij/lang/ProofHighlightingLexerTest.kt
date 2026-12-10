package org.giraffemail.xcode.intellij.lang

import com.intellij.psi.tree.IElementType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProofHighlightingLexerTest {

    private fun tokenize(input: String): List<Pair<IElementType, String>> {
        val lexer = ProofHighlightingLexer()
        lexer.start(input)
        val tokens = mutableListOf<Pair<IElementType, String>>()
        var expectedStart = 0
        while (lexer.tokenType != null) {
            assertEquals("Lexer must not leave gaps between tokens", expectedStart, lexer.tokenStart)
            assertTrue("Token must advance offset", lexer.tokenEnd > lexer.tokenStart)
            tokens.add(lexer.tokenType!! to input.substring(lexer.tokenStart, lexer.tokenEnd))
            expectedStart = lexer.tokenEnd
            lexer.advance()
        }
        assertEquals("Lexer must cover the entire input buffer", input.length, expectedStart)
        return tokens
    }

    @Test
    fun `tokenizes keywords, types, builtins, comments, numbers, and operators without gaps`() {
        val sample = """
            // line comment
            /* block comment */
            import Mathlib
            def SeqLim(a: (Nat) => Real, L: Real): Prop =
                forall (eps: Real) where (eps > 0) { abs(a(0) - L) < eps }
            proof Demo(a: (Nat) => Real, h: Proof[a(0) == 1.5]): Proof[forall (n: Nat) { n >= 0 }] {
                take n: Nat
                let bound = ceilBound(1 / 2)
                let castFact = h as Proof[a(0) == 1.5]
                goal.simplify()
                solve by arithmetic [bound]
            }
        """.trimIndent()

        val tokens = tokenize(sample)
        val nonWs = tokens.filter { it.first != ProofTokenTypes.WHITE_SPACE }

        assertEquals(ProofTokenTypes.LINE_COMMENT to "// line comment", nonWs[0])
        assertEquals(ProofTokenTypes.BLOCK_COMMENT to "/* block comment */", nonWs[1])
        assertEquals(ProofTokenTypes.KEYWORD to "import", nonWs[2])
        assertEquals(ProofTokenTypes.IDENTIFIER to "Mathlib", nonWs[3])

        assertTrue(nonWs.contains(ProofTokenTypes.KEYWORD to "def"))
        assertTrue(nonWs.contains(ProofTokenTypes.KEYWORD to "where"))
        assertTrue(nonWs.contains(ProofTokenTypes.KEYWORD to "as"))
        assertTrue(nonWs.contains(ProofTokenTypes.BUILTIN_FN to "abs"))
        assertTrue(nonWs.contains(ProofTokenTypes.KEYWORD to "proof"))
        assertTrue(nonWs.contains(ProofTokenTypes.BUILTIN_TYPE to "Nat"))
        assertTrue(nonWs.contains(ProofTokenTypes.BUILTIN_TYPE to "Real"))
        assertTrue(nonWs.contains(ProofTokenTypes.BUILTIN_TYPE to "Proof"))
        assertTrue(nonWs.contains(ProofTokenTypes.BUILTIN_TYPE to "Prop"))
        assertTrue(nonWs.contains(ProofTokenTypes.OPERATOR to "=>"))
        assertTrue(nonWs.contains(ProofTokenTypes.OPERATOR to "=="))
        assertTrue(nonWs.contains(ProofTokenTypes.OPERATOR to ">="))
        assertTrue(nonWs.contains(ProofTokenTypes.NUMBER to "1.5"))
        assertTrue(nonWs.contains(ProofTokenTypes.KEYWORD to "forall"))
        assertTrue(nonWs.contains(ProofTokenTypes.KEYWORD to "take"))
        assertTrue(nonWs.contains(ProofTokenTypes.KEYWORD to "let"))
        assertTrue(nonWs.contains(ProofTokenTypes.BUILTIN_FN to "ceilBound"))
        assertTrue(nonWs.contains(ProofTokenTypes.KEYWORD to "goal"))
        assertTrue(nonWs.contains(ProofTokenTypes.BUILTIN_FN to "simplify"))
        assertTrue(nonWs.contains(ProofTokenTypes.KEYWORD to "solve"))
        assertTrue(nonWs.contains(ProofTokenTypes.KEYWORD to "by"))
        assertTrue(nonWs.contains(ProofTokenTypes.BUILTIN_FN to "arithmetic"))
    }

    @Test
    fun `handles unterminated comments, strings, and unknown characters gracefully`() {
        val malformed = "/* unterminated\n\"unclosed @ #"
        val tokens = tokenize(malformed)
        assertEquals(1, tokens.size)
        assertEquals(ProofTokenTypes.BLOCK_COMMENT, tokens[0].first)

        val badChars = "@#"
        val badTokens = tokenize(badChars)
        assertEquals(
            listOf(ProofTokenTypes.BAD_CHARACTER to "@", ProofTokenTypes.BAD_CHARACTER to "#"),
            badTokens
        )
    }
}
