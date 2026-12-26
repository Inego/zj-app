package inego.zungjunggame.render.ui

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.utils.Align
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.ui.Rect
import kotlin.math.min

/** Controlled vertical choices. The host publishes the same row rect for taps and drawing. */
object RadioGroup {
    private val inset get() = Fonts.px(40f)
    fun width(label: String) = Fonts.textWidth(Fonts.button, label) + inset
    fun detailWidth(detail: String) = Fonts.textWidth(Fonts.small, detail) + Fonts.px(20f)

    fun height(width: Float, detail: String): Float =
        Fonts.button.lineHeight + Fonts.px(14f) +
            Fonts.wrappedHeight(Fonts.small, detail, (width - inset).coerceAtLeast(1f), Align.left)

    fun drawFrame(batch: SpriteBatch, px: Texture, group: Rect) {
        OverlayChrome.drawPanel(batch, px, group.left, group.bottom, group.width, group.height,
            AppPalette.panelDeep, AppPalette.tint(AppPalette.controlRim, 0.50f), OverlayChrome.buttonRimPx())
    }

    fun drawRow(
        batch: SpriteBatch, px: Texture, rect: Rect, label: String,
        selected: Boolean, hovered: Boolean, detail: String? = null, enabled: Boolean = true,
        detailWidth: Float = 0f,
    ) {
        val left = rect.left
        val bottom = rect.bottom
        val w = rect.width
        val h = rect.height
        if (selected || hovered) {
            val bg = when {
                selected && hovered -> AppPalette.tint(AppPalette.plateSelectedHover, 0.55f)
                selected -> AppPalette.tint(AppPalette.plateSelected, 0.45f)
                else -> AppPalette.tint(AppPalette.plateRaised, 0.45f)
            }
            batch.setColor(bg)
            batch.draw(px, left, bottom, w, h)
            batch.setColor(Color.WHITE)
        }

        val diameter = min(Fonts.px(18f), (h - Fonts.px(6f)).coerceAtLeast(1f))
        val ring = Rect(left + Fonts.px(6f), rect.centerY - diameter / 2, diameter, diameter)
        val rim = when {
            !enabled -> AppPalette.rimInert
            selected -> AppPalette.tint(AppPalette.accent, 0.95f)
            hovered -> AppPalette.tint(AppPalette.inkWarm, 0.90f)
            else -> AppPalette.tint(AppPalette.inkWarm, 0.85f)
        }
        // Scale the 2 px stroke, 3 px gap and 8 px dot together on short rows.
        UiPlate.drawRoundedPlate(batch, px, ring, diameter / 2, Color.CLEAR, rim, diameter / 9)
        if (selected) {
            val radius = diameter * 2 / 9
            val dot = Rect(ring.centerX - radius, ring.centerY - radius, radius * 2, radius * 2)
            UiPlate.drawRoundedPlate(batch, px, dot, radius, rim, Color.CLEAR, 0f)
        }

        val textLeft = ring.right + Fonts.px(14f)
        val ink = when {
            !enabled -> AppPalette.inkInert
            selected -> AppPalette.labelInkHover
            hovered -> AppPalette.ink
            else -> AppPalette.inkWarm
        }
        val stacked = detail != null && detailWidth == 0f
        val center = if (stacked) rect.top - Fonts.px(5f) - Fonts.button.lineHeight / 2 else rect.centerY
        FittedLabel.draw(batch, Fonts.button, label, textLeft, center,
            (rect.right - detailWidth - textLeft).coerceAtLeast(1f), ink)
        if (detail != null && !stacked) {
            FittedLabel.draw(batch, Fonts.small, detail, rect.right - detailWidth + Fonts.px(10f), center,
                detailWidth - Fonts.px(20f), AppPalette.inkMuted)
        } else if (detail != null) {
            Fonts.drawWrapped(batch, Fonts.small, detail, textLeft, center - Fonts.button.lineHeight / 2 - Fonts.px(4f),
                (w - inset).coerceAtLeast(1f), Align.left, AppPalette.inkMuted)
        }
    }
}
