package org.giraffemail.xcode.intellij.editor

import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.ui.JBColor
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import javax.swing.UIManager
import kotlin.math.max

/**
 * An inline inferred type hint to render at [offset] in a `.proof` editor
 * (for example `: Real` or `: Proof[all_x > 0]` right after an implicit `take`
 * or `let` binding).
 */
data class ProofTypeInlayHint(
    val name: String,
    val proofLine: Int,
    val offset: Int,
    val text: String
)

/**
 * Renders an IntelliJ-style rounded inline type hint pill matching IntelliJ's
 * native `HintRenderer` geometry (UI sans-serif font, 55% alpha pill fill,
 * 8px corner radius, baseline-aligned text) while using only public IntelliJ
 * Platform APIs for cross-version compatibility.
 */
class ProofTypeInlayRenderer(val text: String) : EditorCustomElementRenderer {

    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
        val metrics = getHintFontMetrics(inlay.editor)
        return metrics.stringWidth(text) + TOTAL_HORIZONTAL_INSET
    }

    override fun paint(
        inlay: Inlay<*>,
        g: Graphics,
        targetRegion: Rectangle,
        textAttributes: TextAttributes
    ) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)

            val editor = inlay.editor
            val attrs = resolveInlayAttributes(editor)
            val bgColor = attrs?.backgroundColor ?: DEFAULT_BG
            val fgColor = attrs?.foregroundColor ?: DEFAULT_FG

            val hintFont = getHintFont(editor)
            g2.font = hintFont
            val fm = g2.fontMetrics

            val verticalGap = if (targetRegion.height < fm.height + 2) 1 else 2
            val pillX = targetRegion.x + MARGIN_X
            val pillY = targetRegion.y + verticalGap
            val pillWidth = (targetRegion.width - MARGIN_X * 2).coerceAtLeast(1)
            val pillHeight = (targetRegion.height - verticalGap * 2).coerceAtLeast(1)

            val prevComposite = g2.composite
            g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, BACKGROUND_ALPHA)
            g2.color = bgColor
            g2.fillRoundRect(pillX, pillY, pillWidth, pillHeight, ARC, ARC)
            g2.composite = prevComposite

            val editorFont = editor.colorsScheme.getFont(EditorFontType.PLAIN)
            val editorAscent = editor.contentComponent.getFontMetrics(editorFont).ascent
            val centeredBaseline = (targetRegion.height + fm.ascent - fm.descent) / 2
            val textX = targetRegion.x + TEXT_LEFT_OFFSET
            val textY = targetRegion.y + max(editorAscent, centeredBaseline) - 1

            g2.color = fgColor
            g2.drawString(text, textX, textY)
        } finally {
            g2.dispose()
        }
    }

    private fun resolveInlayAttributes(editor: Editor): TextAttributes? {
        val scheme = editor.colorsScheme
        return scheme.getAttributes(DefaultLanguageHighlighterColors.INLAY_DEFAULT)
            ?: scheme.getAttributes(DefaultLanguageHighlighterColors.INLINE_PARAMETER_HINT)
    }

    private fun getHintFont(editor: Editor): Font {
        val editorSize = editor.colorsScheme.editorFontSize2D
        val hintSize = (editorSize - 1f).coerceAtLeast(9f)
        val uiFont = UIManager.getFont("Label.font")
            ?: editor.colorsScheme.getFont(EditorFontType.PLAIN)
        return uiFont.deriveFont(Font.PLAIN, hintSize)
    }

    private fun getHintFontMetrics(editor: Editor): FontMetrics {
        return editor.contentComponent.getFontMetrics(getHintFont(editor))
    }

    companion object {
        private const val MARGIN_X = 2
        private const val TEXT_LEFT_OFFSET = 7
        private const val TOTAL_HORIZONTAL_INSET = 14
        private const val ARC = 8
        private const val BACKGROUND_ALPHA = 0.55f

        private val DEFAULT_BG = JBColor(Color(0xEBECF0), Color(0x393B40))
        private val DEFAULT_FG = JBColor(Color(0x787878), Color(0x8C8F96))
    }
}
