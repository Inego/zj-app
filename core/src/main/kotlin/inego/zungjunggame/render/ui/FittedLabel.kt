package inego.zungjunggame.render.ui

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.g2d.BitmapFont
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.render.fonts.Fonts

/**
 * One line of label text, shrunk uniformly to fit the slot it is given — the
 * painting half of the fit contract [Fonts.fitScale] declares.
 *
 * Every fitted label goes through here: a plate button's caption, an option
 * row's name after its control. The face is measured at its natural scale,
 * fitted to the slot, then painted at that same scale (through
 * [Fonts.withFaceScale]), so the ink and the slot cannot disagree and no caller
 * re-derives the centering. A translation longer than its slot gets a smaller
 * face down to [Fonts.MIN_FIT_SCALE]; past the floor it overflows on purpose
 * rather than shrinking into illegibility.
 */
object FittedLabel {

    /** Where the ink sits inside its slot. */
    enum class Align {
        /** Ink starts at the slot's left edge — a label after its control. */
        Left,

        /** Ink is centred in the slot — a plate caption. */
        Center,

        /** Ink ends at the slot's right edge — a numeric column's header. */
        Right,
    }

    /**
     * One label: its [name], plus an optional [suffix] painted in a second ink
     * after the name. A suffix carries a value the name alone does not say — an
     * engine's strength — and is fitted with the name as one line, so the two
     * runs cannot drift or shrink separately.
     */
    data class Label(val name: String, val suffix: String? = null)

    /** Natural width of [label] as [draw] paints it, at its natural scale. */
    fun width(font: BitmapFont, label: Label, rightAlignSuffix: Boolean = false): Float {
        val tail = label.suffix
        if (tail.isNullOrEmpty()) return Fonts.textWidth(font, label.name)
        val gap = if (rightAlignSuffix && label.name.isNotEmpty()) Fonts.px(12f) else 0f
        return Fonts.textWidth(font, label.name) + gap + Fonts.textWidth(font, tail)
    }

    /**
     * Paints [label] on one line inside its slot.
     *
     * @param left the slot's left edge.
     * @param centerY the slot's vertical centre; the ink's line box is centred
     *   on it.
     * @param maxWidth the slot's width. The face shrinks so the ink fits it,
     *   down to the readable floor of [Fonts.fitScale].
     * @param color the name's ink.
     * @param suffixColor the suffix's ink; [color] when the suffix is just more
     *   of the name.
     * @param align where the ink sits in the slot.
     * @param rightAlignSuffix when true, pins [Label.name] to the left edge and
     *   [Label.suffix] to the right edge of the slot (with a minimum gap).
     */
    fun draw(
        batch: SpriteBatch,
        font: BitmapFont,
        label: Label,
        left: Float,
        centerY: Float,
        maxWidth: Float,
        color: Color,
        suffixColor: Color = color,
        align: Align = Align.Left,
        rightAlignSuffix: Boolean = false,
    ) {
        if (label.name.isEmpty() && label.suffix.isNullOrEmpty()) return
        val natural = width(font, label, rightAlignSuffix)
        val scale = Fonts.fitScale(natural, maxWidth)
        Fonts.withFaceScale(font, scale) {
            // At the floor the run is left overflowing: [Fonts.fitScale] has
            // already said it cannot fit at a readable size.
            val inkW = if (scale == 1f) natural else width(font, label, rightAlignSuffix)
            val inkH = maxOf(
                Fonts.textHeight(font, label.name),
                label.suffix?.let { Fonts.textHeight(font, it) } ?: 0f,
            )
            val baseline = centerY + inkH * 0.5f
            val suffix = label.suffix
            if (rightAlignSuffix && !suffix.isNullOrEmpty()) {
                val nameW = if (label.name.isNotEmpty()) Fonts.textWidth(font, label.name) else 0f
                if (label.name.isNotEmpty()) {
                    Fonts.drawText(batch, font, label.name, left, baseline, color)
                }
                val suffixW = Fonts.textWidth(font, suffix)
                val minGap = if (label.name.isNotEmpty()) Fonts.px(12f) * scale else 0f
                val suffixX = maxOf(left + nameW + minGap, left + maxWidth - suffixW)
                Fonts.drawText(batch, font, suffix, suffixX, baseline, suffixColor)
            } else {
                var x = when (align) {
                    Align.Left -> left
                    Align.Center -> left + (maxWidth - inkW) * 0.5f
                    Align.Right -> left + (maxWidth - inkW)
                }
                if (label.name.isNotEmpty()) {
                    Fonts.drawText(batch, font, label.name, x, baseline, color)
                    x += Fonts.textWidth(font, label.name)
                }
                if (!suffix.isNullOrEmpty()) {
                    Fonts.drawText(batch, font, suffix, x, baseline, suffixColor)
                }
            }
        }
    }

    /**
     * Paints [text] on one line inside its slot; see the [Label] overload.
     */
    fun draw(
        batch: SpriteBatch,
        font: BitmapFont,
        text: String,
        left: Float,
        centerY: Float,
        maxWidth: Float,
        color: Color,
        align: Align = Align.Left,
    ) = draw(batch, font, Label(text), left, centerY, maxWidth, color, color, align)
}
