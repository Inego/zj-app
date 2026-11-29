package inego.zungjunggame.features.neural

import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.BitmapFont
import com.badlogic.gdx.graphics.g2d.GlyphLayout
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.utils.Align
import inego.zungjunggame.engines.nn.NnLoadSummary
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.input.InputProfile
import inego.zungjunggame.render.assets.WhitePixel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.ui.AppPalette
import inego.zungjunggame.render.ui.OverlayChrome
import inego.zungjunggame.render.ui.OverlayViewport
import kotlin.math.max

/**
 * The blocking card shown while the bundled policy a live local game needs is
 * still arriving.
 *
 * The New Game card carries its own progress line because the player is already
 * looking at it. A game that comes back from a save never showed that card, so
 * this is the same information over the felt: a title, the aggregate progress
 * line, and a bar. The card owns no controls — the game becomes playable when
 * the gate takes it down, never by a tap.
 */
class NeuralLoadOverlay {
    private val glyphLayout = GlyphLayout()

    private fun whitePixel(): Texture = WhitePixel.get()

    fun render(
        batch: SpriteBatch,
        screenW: Float,
        screenH: Float,
        progress: NnLoadSummary,
    ) {
        Fonts.ensureCreated()

        val px = whitePixel()
        val touch = InputProfile.detect() == InputProfile.Touch

        // The layer is opaque, so the felt is already behind it; the scrim only
        // deepens it so the card holds the eye.
        batch.setColor(AppPalette.scrim)
        batch.draw(px, 0f, 0f, screenW, screenH)

        val titleFont = Fonts.labelActive
        val bodyFont = Fonts.body

        val padX = Fonts.px(28f)
        val padY = Fonts.px(24f)
        val titleGap = Fonts.px(14f)
        val barGap = Fonts.px(18f)
        val barH = Fonts.px(6f)

        val title = L10n.get("nn.load.title")
        val percent = progress.percent
        val line = if (percent != null) {
            "${L10n.get("nn.load.downloading")}  $percent%"
        } else {
            L10n.get("nn.load.starting")
        }

        val portrait = screenH > screenW
        val maxPanelW = (screenW * (if (portrait) 0.88f else 0.68f))
            .coerceAtMost(screenW - Fonts.px(24f))
        val desiredTextW = max(
            glyphWidth(titleFont, title),
            glyphWidth(bodyFont, line),
        )
        val minPanelW = if (touch) {
            max(Fonts.px(300f), screenW * 0.40f)
        } else {
            Fonts.px(320f)
        }
        var panelW = (desiredTextW + padX * 2f)
            .coerceAtLeast(minPanelW)
            .coerceAtMost(maxPanelW)
        val textW = panelW - padX * 2f

        glyphLayout.setText(titleFont, title, AppPalette.inkStrong, textW, Align.center, false)
        val titleH = glyphLayout.height
        glyphLayout.setText(bodyFont, line, AppPalette.inkMuted, textW, Align.center, false)
        val lineH = glyphLayout.height

        var panelH = padY * 2f + titleH + titleGap + lineH + barGap + barH
        val avail = OverlayViewport.available(screenW, screenH)
        val clamped = OverlayViewport.clampSize(panelW, panelH, avail)
        panelW = clamped.first
        panelH = clamped.second
        val placed = OverlayViewport.placeCentered(panelW, panelH, avail)
        val panelLeft = placed.first
        val panelBottom = placed.second

        OverlayChrome.drawPanel(
            batch, px, panelLeft, panelBottom, panelW, panelH,
            AppPalette.panel,
        )

        val titleY = panelBottom + panelH - padY
        titleFont.draw(
            batch,
            title,
            panelLeft + padX,
            titleY,
            panelW - padX * 2f,
            Align.center,
            false,
        )
        val lineY = titleY - titleH - titleGap
        bodyFont.draw(
            batch,
            line,
            panelLeft + padX,
            lineY,
            panelW - padX * 2f,
            Align.center,
            false,
        )

        val barLeft = panelLeft + padX
        val barBottom = panelBottom + padY
        val barW = panelW - padX * 2f
        batch.setColor(AppPalette.tint(AppPalette.rim, 0.55f))
        batch.draw(px, barLeft, barBottom, barW, barH)
        if (percent != null) {
            batch.setColor(AppPalette.accent)
            batch.draw(
                px,
                barLeft,
                barBottom,
                barW * (percent / 100f).coerceIn(0f, 1f),
                barH,
            )
        }
        batch.setColor(com.badlogic.gdx.graphics.Color.WHITE)
    }

    private fun glyphWidth(font: BitmapFont, text: String): Float {
        glyphLayout.setText(font, text)
        return glyphLayout.width
    }
}
