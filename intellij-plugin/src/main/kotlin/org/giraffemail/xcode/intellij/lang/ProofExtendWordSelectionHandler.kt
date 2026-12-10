package org.giraffemail.xcode.intellij.lang

import com.intellij.codeInsight.editorActions.ExtendWordSelectionHandlerBase
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.tree.IElementType

/**
 * Structural Extend Selection (`Ctrl+W` / `Cmd+W`) support for `.proof` files.
 *
 * Because [ProofParserDefinition] builds a flat token-level PSI tree and
 * delegates full grammar validation to xcode's ANTLR parser, IntelliJ's
 * default `Ctrl+W` would jump straight from a single token to the whole file.
 * This handler computes balanced delimiter, call/application, comma-item,
 * statement, and quantifier/proof block ranges directly from the token stream,
 * so progressive selection works reliably even while typing incomplete proofs.
 */
class ProofExtendWordSelectionHandler : ExtendWordSelectionHandlerBase() {

    override fun canSelect(e: PsiElement): Boolean = e.containingFile is ProofPsiFile

    override fun select(
        e: PsiElement,
        editorText: CharSequence,
        cursorOffset: Int,
        editor: Editor
    ): List<TextRange> {
        return computeSelectionRanges(editorText, cursorOffset)
    }

    internal data class LexToken(
        val type: IElementType,
        val start: Int,
        val end: Int
    ) {
        fun text(buffer: CharSequence): String = buffer.subSequence(start, end).toString()
    }

    companion object {
        private val OPEN_TO_CLOSE: Map<IElementType, IElementType> = mapOf(
            ProofTokenTypes.LPAREN to ProofTokenTypes.RPAREN,
            ProofTokenTypes.LBRACKET to ProofTokenTypes.RBRACKET,
            ProofTokenTypes.LBRACE to ProofTokenTypes.RBRACE
        )

        private val BLOCK_HEADER_KEYWORDS = setOf("forall", "exists", "where", "proof", "let")

        /**
         * Returns candidate selection ranges enclosing [cursorOffset], ordered
         * from smallest to largest.
         */
        internal fun computeSelectionRanges(text: CharSequence, cursorOffset: Int): List<TextRange> {
            if (text.isEmpty()) return emptyList()
            val clampedOffset = cursorOffset.coerceIn(0, text.length)
            val tokens = tokenize(text)
            if (tokens.isEmpty()) return emptyList()

            val pairs = matchDelimiters(tokens)
            val openToClose = pairs.associate { (openIdx, closeIdx) -> openIdx to closeIdx }
            val closeToOpen = pairs.associate { (openIdx, closeIdx) -> closeIdx to openIdx }
            val ranges = LinkedHashSet<TextRange>()

            // 1. Token at cursor (useful when cursor is on an operator or word boundary)
            val tokenIdxAtCursor = findTokenIndexAt(tokens, clampedOffset)
            if (tokenIdxAtCursor >= 0) {
                val tok = tokens[tokenIdxAtCursor]
                if (tok.type != ProofTokenTypes.WHITE_SPACE) {
                    ranges.add(TextRange(tok.start, tok.end))
                    // Dotted identifier chain (e.g. `goal.rewrite`, `Nat.lt_succ_self`)
                    val chainIndices = findDottedChainIndices(tokens, tokenIdxAtCursor)
                    if (chainIndices != null) {
                        val (chainStartIdx, chainEndIdx) = chainIndices
                        if (chainStartIdx < chainEndIdx) {
                            ranges.add(TextRange(tokens[chainStartIdx].start, tokens[chainEndIdx].end))
                        }
                        // If immediately followed by `(...)` or `[...]`, include the full call/type application
                        val nextIdx = chainEndIdx + 1
                        if (nextIdx < tokens.size &&
                            (tokens[nextIdx].type == ProofTokenTypes.LPAREN || tokens[nextIdx].type == ProofTokenTypes.LBRACKET)
                        ) {
                            openToClose[nextIdx]?.let { closeIdx ->
                                ranges.add(TextRange(tokens[chainStartIdx].start, tokens[closeIdx].end))
                            }
                        }
                    }
                }
            }

            // 2. Enclosing balanced delimiter pairs: `(...)`, `[...]`, `{...}`
            for ((openIdx, closeIdx) in pairs) {
                val openTok = tokens[openIdx]
                val closeTok = tokens[closeIdx]
                if (clampedOffset < openTok.start || clampedOffset > closeTok.end) continue

                // Comma-separated item inside `(...)` or `[...]`
                if (openTok.type == ProofTokenTypes.LPAREN || openTok.type == ProofTokenTypes.LBRACKET) {
                    findCommaItemRange(tokens, openIdx, closeIdx, clampedOffset)?.let { ranges.add(it) }
                }

                // Trimmed inner content of the delimiter pair
                trimmedRangeBetween(tokens, openIdx + 1, closeIdx - 1)?.let { ranges.add(it) }

                // Delimiter pair itself (e.g. `[Real(all_n) >= Real(N)]`)
                ranges.add(TextRange(openTok.start, closeTok.end))

                // Prefixed call or type application: `Real(...)`, `goal.rewrite(...)`, `Proof[...]`
                if (openTok.type == ProofTokenTypes.LPAREN || openTok.type == ProofTokenTypes.LBRACKET) {
                    findPrefixStart(tokens, openIdx)?.let { prefixStart ->
                        ranges.add(TextRange(prefixStart, closeTok.end))
                    }
                }

                // Header + block for `{ ... }`: `forall (...) { ... }`, `exists (...) { ... }`, `proof ... { ... }`
                if (openTok.type == ProofTokenTypes.LBRACE) {
                    findBlockHeaderStart(tokens, text, openIdx, closeToOpen)?.let { headerStart ->
                        ranges.add(TextRange(headerStart, closeTok.end))
                    }
                }
            }

            // 3. Single-line statement and assignment RHS ranges (only when balanced on that line)
            addBalancedLineRanges(tokens, text, clampedOffset, ranges)

            return ranges
                .filter { it.startOffset < it.endOffset && it.startOffset <= clampedOffset && clampedOffset <= it.endOffset }
                .sortedWith(compareBy<TextRange> { it.length }.thenBy { it.startOffset })
        }

        private fun tokenize(text: CharSequence): List<LexToken> {
            val lexer = ProofHighlightingLexer()
            lexer.start(text, 0, text.length, 0)
            val result = ArrayList<LexToken>()
            while (lexer.tokenType != null) {
                result.add(LexToken(lexer.tokenType!!, lexer.tokenStart, lexer.tokenEnd))
                lexer.advance()
            }
            return result
        }

        private fun matchDelimiters(tokens: List<LexToken>): List<Pair<Int, Int>> {
            val stack = ArrayDeque<Int>()
            val pairs = ArrayList<Pair<Int, Int>>()
            for (i in tokens.indices) {
                val type = tokens[i].type
                if (type in OPEN_TO_CLOSE) {
                    stack.addLast(i)
                } else if (type in OPEN_TO_CLOSE.values) {
                    // Pop back to the nearest matching opener so a stray unmatched bracket doesn't break outer pairs.
                    val matchIdx = stack.indexOfLast { openIdx -> OPEN_TO_CLOSE[tokens[openIdx].type] == type }
                    if (matchIdx >= 0) {
                        while (stack.size > matchIdx + 1) {
                            stack.removeLast()
                        }
                        val openIdx = stack.removeLast()
                        pairs.add(openIdx to i)
                    }
                }
            }
            return pairs
        }

        private fun isWordLike(type: IElementType): Boolean =
            isChainPart(type) || type == ProofTokenTypes.NUMBER

        private fun findTokenIndexAt(tokens: List<LexToken>, offset: Int): Int {
            var leftBoundaryIdx = -1
            var rightBoundaryIdx = -1
            for (i in tokens.indices) {
                val tok = tokens[i]
                if (offset > tok.start && offset < tok.end) {
                    // Strictly inside a single token
                    return i
                }
                if (offset == tok.end) leftBoundaryIdx = i
                if (offset == tok.start) rightBoundaryIdx = i
            }
            // At a boundary between two tokens: prefer a word-like token over punctuation/whitespace
            if (rightBoundaryIdx >= 0 && isWordLike(tokens[rightBoundaryIdx].type)) return rightBoundaryIdx
            if (leftBoundaryIdx >= 0 && isWordLike(tokens[leftBoundaryIdx].type)) return leftBoundaryIdx
            if (rightBoundaryIdx >= 0 && tokens[rightBoundaryIdx].type != ProofTokenTypes.WHITE_SPACE) return rightBoundaryIdx
            if (leftBoundaryIdx >= 0 && tokens[leftBoundaryIdx].type != ProofTokenTypes.WHITE_SPACE) return leftBoundaryIdx
            return if (rightBoundaryIdx >= 0) rightBoundaryIdx else leftBoundaryIdx
        }

        private fun isChainPart(type: IElementType): Boolean =
            type == ProofTokenTypes.IDENTIFIER ||
                type == ProofTokenTypes.BUILTIN_TYPE ||
                type == ProofTokenTypes.BUILTIN_FN ||
                type == ProofTokenTypes.KEYWORD

        private fun findDottedChainIndices(tokens: List<LexToken>, idx: Int): Pair<Int, Int>? {
            if (!isChainPart(tokens[idx].type) && tokens[idx].type != ProofTokenTypes.DOT) return null
            var startIdx = idx
            var endIdx = idx

            while (startIdx >= 2 &&
                tokens[startIdx - 1].type == ProofTokenTypes.DOT &&
                isChainPart(tokens[startIdx - 2].type)
            ) {
                startIdx -= 2
            }
            if (tokens[startIdx].type == ProofTokenTypes.DOT && startIdx >= 1 && isChainPart(tokens[startIdx - 1].type)) {
                startIdx -= 1
                while (startIdx >= 2 &&
                    tokens[startIdx - 1].type == ProofTokenTypes.DOT &&
                    isChainPart(tokens[startIdx - 2].type)
                ) {
                    startIdx -= 2
                }
            }

            while (endIdx + 2 < tokens.size &&
                tokens[endIdx + 1].type == ProofTokenTypes.DOT &&
                isChainPart(tokens[endIdx + 2].type)
            ) {
                endIdx += 2
            }
            if (tokens[endIdx].type == ProofTokenTypes.DOT && endIdx + 1 < tokens.size && isChainPart(tokens[endIdx + 1].type)) {
                endIdx += 1
                while (endIdx + 2 < tokens.size &&
                    tokens[endIdx + 1].type == ProofTokenTypes.DOT &&
                    isChainPart(tokens[endIdx + 2].type)
                ) {
                    endIdx += 2
                }
            }

            return if (isChainPart(tokens[startIdx].type) && isChainPart(tokens[endIdx].type)) {
                startIdx to endIdx
            } else {
                null
            }
        }

        private fun findPrefixStart(tokens: List<LexToken>, openIdx: Int): Int? {
            val prevIdx = openIdx - 1
            if (prevIdx < 0) return null
            val prev = tokens[prevIdx]
            if (!isChainPart(prev.type)) return null

            var startIdx = prevIdx
            while (startIdx >= 2 &&
                tokens[startIdx - 1].type == ProofTokenTypes.DOT &&
                isChainPart(tokens[startIdx - 2].type)
            ) {
                startIdx -= 2
            }
            return tokens[startIdx].start
        }

        private fun findCommaItemRange(
            tokens: List<LexToken>,
            openIdx: Int,
            closeIdx: Int,
            cursorOffset: Int
        ): TextRange? {
            var depth = 0
            val commaIndices = ArrayList<Int>()
            for (i in (openIdx + 1) until closeIdx) {
                when (tokens[i].type) {
                    ProofTokenTypes.LPAREN, ProofTokenTypes.LBRACKET, ProofTokenTypes.LBRACE -> depth++
                    ProofTokenTypes.RPAREN, ProofTokenTypes.RBRACKET, ProofTokenTypes.RBRACE -> depth--
                    ProofTokenTypes.COMMA -> if (depth == 0) commaIndices.add(i)
                }
            }
            if (commaIndices.isEmpty()) return null

            var segStart = openIdx + 1
            val boundaries = commaIndices + closeIdx
            for (segEndExclusive in boundaries) {
                val range = trimmedRangeBetween(tokens, segStart, segEndExclusive - 1)
                if (range != null && cursorOffset >= range.startOffset && cursorOffset <= range.endOffset) {
                    return range
                }
                segStart = segEndExclusive + 1
            }
            return null
        }

        private fun findBlockHeaderStart(
            tokens: List<LexToken>,
            text: CharSequence,
            openBraceIdx: Int,
            closeToOpen: Map<Int, Int>
        ): Int? {
            var i = openBraceIdx - 1
            while (i >= 0) {
                val tok = tokens[i]
                when (tok.type) {
                    ProofTokenTypes.RPAREN, ProofTokenTypes.RBRACKET -> {
                        val matchingOpen = closeToOpen[i] ?: return null
                        i = matchingOpen - 1
                    }
                    ProofTokenTypes.LBRACE, ProofTokenTypes.RBRACE,
                    ProofTokenTypes.LPAREN, ProofTokenTypes.LBRACKET,
                    ProofTokenTypes.SEMICOLON -> return null
                    ProofTokenTypes.KEYWORD -> {
                        val word = tok.text(text)
                        if (word in BLOCK_HEADER_KEYWORDS) {
                            // `where (...) { ... }` may be a guard on an immediately preceding `forall (...)`
                            if (word == "where") {
                                val outerForall = findPrecedingForallStart(tokens, text, i, closeToOpen)
                                if (outerForall != null) return outerForall
                            }
                            return tok.start
                        }
                        return null
                    }
                    else -> i--
                }
            }
            return null
        }

        private fun findPrecedingForallStart(
            tokens: List<LexToken>,
            text: CharSequence,
            whereIdx: Int,
            closeToOpen: Map<Int, Int>
        ): Int? {
            var i = whereIdx - 1
            while (i >= 0 && tokens[i].type == ProofTokenTypes.WHITE_SPACE) i--
            if (i < 0 || tokens[i].type != ProofTokenTypes.RPAREN) return null
            val openParen = closeToOpen[i] ?: return null
            i = openParen - 1
            while (i >= 0 && tokens[i].type == ProofTokenTypes.WHITE_SPACE) i--
            if (i >= 0 && tokens[i].type == ProofTokenTypes.KEYWORD && tokens[i].text(text) == "forall") {
                return tokens[i].start
            }
            return null
        }

        private fun addBalancedLineRanges(
            tokens: List<LexToken>,
            text: CharSequence,
            cursorOffset: Int,
            out: MutableSet<TextRange>
        ) {
            val lineStart = findLineStart(text, cursorOffset)
            val lineEnd = findLineEnd(text, cursorOffset)
            val lineTokenIndices = tokens.indices.filter { i ->
                val tok = tokens[i]
                tok.end > lineStart && tok.start < lineEnd &&
                    tok.type != ProofTokenTypes.WHITE_SPACE &&
                    tok.type != ProofTokenTypes.LINE_COMMENT
            }
            if (lineTokenIndices.isEmpty()) return

            // Ensure delimiters are balanced on this line before adding statement / RHS ranges
            val stack = ArrayDeque<IElementType>()
            var topLevelAssignIdx = -1
            for (i in lineTokenIndices) {
                val tok = tokens[i]
                when (tok.type) {
                    in OPEN_TO_CLOSE -> stack.addLast(tok.type)
                    in OPEN_TO_CLOSE.values -> {
                        if (stack.isEmpty() || OPEN_TO_CLOSE[stack.last()] != tok.type) return
                        stack.removeLast()
                    }
                    ProofTokenTypes.OPERATOR -> {
                        if (stack.isEmpty() && topLevelAssignIdx < 0 && tok.text(text) == "=") {
                            topLevelAssignIdx = i
                        }
                    }
                }
            }
            if (stack.isNotEmpty()) return

            val firstIdx = lineTokenIndices.first()
            val lastIdx = lineTokenIndices.last()
            val hasTrailingSemicolon = tokens[lastIdx].type == ProofTokenTypes.SEMICOLON
            val stmtEndIdx = if (hasTrailingSemicolon && lineTokenIndices.size >= 2) {
                lineTokenIndices[lineTokenIndices.size - 2]
            } else {
                lastIdx
            }

            // Assignment RHS (e.g. `all_n_gt_N as Proof[Real(all_n) >= Real(N)]` in `let fact1 = ...;`)
            if (topLevelAssignIdx >= 0) {
                val rhsStart = lineTokenIndices.firstOrNull { it > topLevelAssignIdx }
                if (rhsStart != null && rhsStart <= stmtEndIdx) {
                    val rhsRange = TextRange(tokens[rhsStart].start, tokens[stmtEndIdx].end)
                    if (cursorOffset in rhsRange.startOffset..rhsRange.endOffset) {
                        out.add(rhsRange)
                    }
                }
            }

            // Statement without trailing `;`
            out.add(TextRange(tokens[firstIdx].start, tokens[stmtEndIdx].end))
            // Full statement including trailing `;`
            if (hasTrailingSemicolon) {
                out.add(TextRange(tokens[firstIdx].start, tokens[lastIdx].end))
            }
        }

        private fun trimmedRangeBetween(tokens: List<LexToken>, startIdx: Int, endIdx: Int): TextRange? {
            if (startIdx > endIdx) return null
            var s = startIdx
            var e = endIdx
            while (s <= e && tokens[s].type == ProofTokenTypes.WHITE_SPACE) s++
            while (e >= s && tokens[e].type == ProofTokenTypes.WHITE_SPACE) e--
            if (s > e) return null
            return TextRange(tokens[s].start, tokens[e].end)
        }

        private fun findLineStart(text: CharSequence, offset: Int): Int {
            var i = offset.coerceAtMost(text.length)
            while (i > 0 && text[i - 1] != '\n') i--
            return i
        }

        private fun findLineEnd(text: CharSequence, offset: Int): Int {
            var i = offset.coerceAtMost(text.length)
            while (i < text.length && text[i] != '\n' && text[i] != '\r') i++
            return i
        }
    }
}
