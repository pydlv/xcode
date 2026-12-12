package org.giraffemail.xcode.intellij.lang

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.options.colors.AttributesDescriptor
import com.intellij.openapi.options.colors.ColorDescriptor
import com.intellij.openapi.options.colors.ColorSettingsPage
import javax.swing.Icon

class ProofColorSettingsPage : ColorSettingsPage {
    override fun getIcon(): Icon = ProofIcons.FILE
    override fun getHighlighter(): SyntaxHighlighter = ProofSyntaxHighlighter()

    override fun getDemoText(): String = """
        // Example tactic proof in .proof syntax
        import Mathlib

        def SeqLim(a: (Nat) => Real, L: Real): Prop =
            forall (eps: Real) where (eps > 0) {
                exists (N: Nat) {
                    forall (n: Nat) where (n >= N) {
                        abs(a(n) - L) < eps
                    }
                }
            }

        proof OneOverNLimZero(
            a: (Nat) => Real,
            ha: Proof[forall (n: Nat) { a(n) == 1 / Real(n) }]
        ): Proof[SeqLim(a, 0)] {
            goal.rewrite(SeqLim)
            take eps: Real
            take epsPos: Proof[eps > 0]
            take N = ceil(1 / eps) + 1
            take n: Nat
            take hn: Proof[n >= N]
            goal.rewrite(ha)
            goal.fieldSimplify()
            let bound: Proof[1 / eps < Real(N)] = ceilBound(1 / eps)
            let scaled: Proof[eps * Real(n) >= eps * Real(N)] = mulMono(cast(hn), epsPos.le)
            solve by arithmetic [scaled, bound]
        }
    """.trimIndent()

    override fun getAdditionalHighlightingTagToDescriptorMap(): Map<String, TextAttributesKey>? = null
    override fun getAttributeDescriptors(): Array<AttributesDescriptor> = DESCRIPTORS
    override fun getColorDescriptors(): Array<ColorDescriptor> = ColorDescriptor.EMPTY_ARRAY
    override fun getDisplayName(): String = "Proof"

    companion object {
        private val DESCRIPTORS = arrayOf(
            AttributesDescriptor("Keyword", ProofSyntaxHighlighter.KEYWORD),
            AttributesDescriptor("Built-in type", ProofSyntaxHighlighter.BUILTIN_TYPE),
            AttributesDescriptor("Built-in tactic / helper", ProofSyntaxHighlighter.BUILTIN_FN),
            AttributesDescriptor("Identifier", ProofSyntaxHighlighter.IDENTIFIER),
            AttributesDescriptor("Number", ProofSyntaxHighlighter.NUMBER),
            AttributesDescriptor("String", ProofSyntaxHighlighter.STRING),
            AttributesDescriptor("Operator", ProofSyntaxHighlighter.OPERATOR),
            AttributesDescriptor("Line comment", ProofSyntaxHighlighter.LINE_COMMENT),
            AttributesDescriptor("Block comment", ProofSyntaxHighlighter.BLOCK_COMMENT),
            AttributesDescriptor("Bad character", ProofSyntaxHighlighter.BAD_CHARACTER),
        )
    }
}
