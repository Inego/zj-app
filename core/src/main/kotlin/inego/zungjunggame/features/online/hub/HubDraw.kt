package inego.zungjunggame.features.online.hub

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.BitmapFont
import com.badlogic.gdx.graphics.g2d.GlyphLayout
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.utils.Align
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.ui.FittedLabel
import inego.zungjunggame.render.ui.Hyperlink
import inego.zungjunggame.render.ui.OverlayChrome
import inego.zungjunggame.render.ui.UiPlate
import inego.zungjunggame.ui.HitRegions
import inego.zungjunggame.ui.Rect
import kotlin.math.max
import inego.zungjunggame.render.ui.AppPalette

/**
 * The drawing primitives both hub tab panels share: the filled button plate, the
 * labelled cycle/toggle row, a standalone body link, and wrapped text.
 *
 * One implementation each, because [LiveTabPanel] and [ShadowRankedTabPanel] are
 * two bodies of one card and their controls must be pixel-identical. A panel that
 * needs a new control shape adds it here rather than growing a private variant.
 */
internal object HubDraw {
    private val glyph = GlyphLayout()

    fun borderPx(): Float = OverlayChrome.borderPx()

    /**
     * The ink of a body's own prose: a status line and a note.
     *
     * One value, because [LiveTabPanel] and [ShadowRankedTabPanel] are two bodies
     * of one card: a sentence that appears in both must not arrive in two
     * colours, and a body that wants "normal text" has exactly one answer. Error
     * and pending states are the exception and keep their own inks — they are
     * saying something the prose is not.
     */
    val bodyInk = AppPalette.inkMuted

    /**
     * The hub's go-green ink: the label of a control that returns the player to a
     * live table they are already seated at.
     *
     * Rejoin is the one control that leaves the hub for something the player
     * already owns, so it reads as the affirmative — the felt's own green, one
     * step brighter than the hover plate tint it sits on. The hover ink is the
     * same hue lifted, so the label stays green across the hover state instead of
     * reverting to ivory and looking like a different control.
     */
    private val goGreen = AppPalette.onlineInk
    private val goGreenHovered = AppPalette.onlineInkHover

    /**
     * The go-green label ink, for a control that leaves the hub for something the
     * player already owns. Handed to [drawButtonRow] as its `accent`.
     */
    val goGreenInk: (hovered: Boolean) -> Color = { hovered ->
        if (hovered) goGreenHovered else goGreen
    }

    /**
     * A filled, rimmed, centred-label button.
     *
     * [accent] overrides the label ink for a control that carries its own emphasis
     * (see [goGreen]): it is handed the hover state so the accent can answer it,
     * and null keeps the state-driven default, so every existing caller is
     * unchanged. It is consulted for the enabled states only — a disabled control
     * keeps its dimmed ink, because "you cannot press this" is the message.
     */
    fun drawButtonRow(
        batch: SpriteBatch,
        px: Texture,
        font: BitmapFont,
        label: String,
        left: Float,
        bottom: Float,
        w: Float,
        h: Float,
        border: Float,
        pointerX: Float,
        pointerY: Float,
        enabled: Boolean = true,
        selected: Boolean = false,
        accent: ((hovered: Boolean) -> Color)? = null,
    ) {
        val hovered = enabled && !pointerX.isNaN() && !pointerY.isNaN() &&
            pointerX >= left && pointerX <= left + w &&
            pointerY >= bottom && pointerY <= bottom + h
        val bg = when {
            !enabled -> AppPalette.tint(AppPalette.panel, 0.85f)
            selected -> AppPalette.plateSelected
            hovered -> AppPalette.plateHover
            else -> AppPalette.plate
        }
        val rim = when {
            !enabled -> AppPalette.rimInert
            selected -> AppPalette.tint(AppPalette.accent, 0.85f)
            else -> OverlayChrome.rowRim()
        }
        val ink = when {
            !enabled -> AppPalette.tint(AppPalette.inkInert, 0.6f)
            accent != null -> accent(hovered)
            selected -> AppPalette.inkStrong
            hovered -> AppPalette.inkStrong
            else -> AppPalette.ink
        }
        OverlayChrome.drawButton(
            batch, px, font, label,
            left, bottom, w, h, bg, rim, ink, border,
        )
    }

    /**
     * Width of a filled button that hugs its label: the ink plus
     * [BUTTON_SIDE_PAD_PX] on each side, capped to [maxW].
     *
     * Measured on the face the plate draws with ([font]) and through the same
     * [glyph] layout [OverlayChrome.drawButton] fits, so a plate this wide never
     * shrinks its own label — the air at each end is the design's, not what is
     * left after a fit.
     */
    fun buttonWidth(font: BitmapFont, label: String, maxW: Float): Float {
        glyph.setText(font, label)
        return (glyph.width + Fonts.px(BUTTON_SIDE_PAD_PX) * 2f).coerceAtMost(maxW)
    }

    /** Air on each side of a hugging button's label, in design px. */
    private const val BUTTON_SIDE_PAD_PX = 24f

    /** Natural width of a square checkbox + label, capped to [maxW]. */
    fun checkWidth(font: BitmapFont, label: String, maxW: Float): Float {
        glyph.setText(font, label)
        val natural = Fonts.px(4f) + Fonts.px(22f) + Fonts.px(14f) + glyph.width + Fonts.px(8f)
        return natural.coerceAtMost(maxW)
    }

    /**
     * Flat square checkbox + label, matching [inego.zungjunggame.features.local.NewGameSetupOverlay]
     * and [inego.zungjunggame.features.settings.SettingsOverlay].
     */
    fun drawCheckRow(
        batch: SpriteBatch,
        px: Texture,
        font: BitmapFont,
        label: String,
        checked: Boolean,
        left: Float,
        bottom: Float,
        w: Float,
        h: Float,
        hovered: Boolean,
    ) {
        if (hovered) {
            batch.setColor(AppPalette.plateRaised)
            batch.draw(px, left, bottom, w, h)
            batch.setColor(Color.WHITE)
        }
        val box = Fonts.px(22f)
        val boxLeft = left + Fonts.px(4f)
        val boxBottom = bottom + (h - box) * 0.5f
        val outline = max(1.5f, Fonts.px(2f))
        UiPlate.drawFrame(
            batch, px, boxLeft, boxBottom, box, box,
            0.90f, 0.88f, 0.78f, 0.95f, outline,
        )
        if (checked) {
            val inset = Fonts.px(5f)
            batch.setColor(AppPalette.success)
            batch.draw(px, boxLeft + inset, boxBottom + inset, box - inset * 2f, box - inset * 2f)
        }
        batch.setColor(Color.WHITE)
        val textLeft = boxLeft + box + Fonts.px(14f)
        val maxLabelW = (left + w - textLeft).coerceAtLeast(1f)
        val ink = if (hovered) AppPalette.inkStrong else AppPalette.ink
        FittedLabel.draw(
            batch = batch,
            font = font,
            text = label,
            left = textLeft,
            centerY = bottom + h * 0.5f,
            maxWidth = maxLabelW,
            color = ink,
        )
    }

    /**
     * A labelled row whose value is a single cycled/toggled choice.
     *
     * The label is left-aligned and the value right-aligned in the same rect, so
     * the two compete for one measure. They are budgeted before either is drawn:
     * the label takes what it needs, the value is given what is left, and the
     * label is shrunk ([Fonts.fitScale]) so a pair that cannot both fit at full
     * size still separates by [CYCLE_GAP_PX] instead of overprinting. Without
     * that, a row is legible only in the locale the layout was written in — the
     * label keeps its width and the value is drawn straight through it.
     */
    fun drawCycleRow(
        batch: SpriteBatch,
        px: Texture,
        font: BitmapFont,
        left: Float,
        bottom: Float,
        w: Float,
        h: Float,
        t: Float,
        label: String,
        value: String,
        hovered: Boolean,
        muted: Boolean = false,
    ) {
        val bg = when {
            muted -> AppPalette.plateMuted
            hovered -> AppPalette.tint(AppPalette.plateSelected, 0.90f)
            else -> AppPalette.tint(AppPalette.plateDeep, 0.75f)
        }
        val rim = when {
            muted -> AppPalette.tint(AppPalette.inkInert, 0.22f)
            hovered -> AppPalette.tint(AppPalette.rim, 0.60f)
            else -> AppPalette.tint(AppPalette.rim, 0.30f)
        }
        OverlayChrome.drawPanel(batch, px, left, bottom, w, h, bg, rim, t)

        val textY = bottom + h * 0.5f + font.capHeight * 0.5f
        val inset = Fonts.px(12f)
        val inner = (w - inset * 2f).coerceAtLeast(1f)
        val gap = Fonts.px(CYCLE_GAP_PX)

        glyph.setText(font, value)
        val valueW = glyph.width

        // A row with no label is a segmented option: the value is the whole
        // content and owns the plate, so it is centred and never fitted.
        if (label.isEmpty()) {
            font.color = when {
                muted -> AppPalette.inkMuted
                hovered -> AppPalette.inkStrong
                else -> AppPalette.inkSoft
            }
            font.draw(batch, value, left + (w - valueW) * 0.5f, textY)
            font.color = Color.WHITE
            return
        }

        // Both strings are measured at the natural face, and the value's width is
        // subtracted from the measure to leave the label a budget.
        glyph.setText(font, label)
        val labelW = glyph.width
        val labelScale =
            if (valueW >= inner) 1f
            else Fonts.fitScale(labelW, (inner - valueW - gap).coerceAtLeast(1f))

        font.color = if (muted) AppPalette.inkInert else AppPalette.inkMuted
        Fonts.withFaceScale(font, labelScale) {
            glyph.setText(font, label)
            font.draw(batch, label, left + inset, textY)
        }
        font.color = when {
            muted -> AppPalette.inkMuted
            hovered -> AppPalette.inkStrong
            else -> AppPalette.inkSoft
        }
        // Measured at the natural scale: the value is never shrunk, because doing
        // so would hide the choice the row exists to show.
        font.draw(batch, value, left + w - inset - valueW, textY)
        font.color = Color.WHITE
    }

    /** Air between a cycle row's label and its value, in design px. */
    private const val CYCLE_GAP_PX = 16f

    /**
     * Target width of a standalone body link: its ink plus the inset
     * [Hyperlink.drawCentered] reserves on both sides, so the face is never
     * shrunk by its own target.
     */
    fun linkWidth(label: String): Float = Hyperlink.width(label) + Fonts.px(16f)

    /** Height of a standalone body link's row; at least finger-sized. */
    fun linkRowHeight(font: BitmapFont): Float =
        max(Fonts.px(40f), font.lineHeight + Fonts.px(12f))

    /**
     * Paint a standalone body link into the rect its panel published: the ink,
     * the hover lift and the rule are [Hyperlink]'s, so a body link and the
     * header's Leaderboard link are the same affordance.
     */
    fun drawLink(
        batch: SpriteBatch,
        px: Texture,
        label: String,
        rect: Rect,
        hovered: Boolean,
    ) {
        Hyperlink.drawCentered(
            batch = batch,
            whitePixel = px,
            label = label,
            rect = rect,
            hovered = hovered,
        )
    }

    /** Height [text] occupies when wrapped to [width]. */
    fun measureWrapped(font: BitmapFont, text: String, width: Float): Float {
        if (text.isEmpty()) return 0f
        glyph.setText(font, text, Color.WHITE, width, Align.left, true)
        return glyph.height
    }

    /** Paints [text] wrapped to [width], left-aligned at [left]; returns its height. */
    fun drawWrapped(
        batch: SpriteBatch,
        font: BitmapFont,
        text: String,
        left: Float,
        baseline: Float,
        width: Float,
        color: Color,
    ): Float {
        if (text.isEmpty()) return 0f
        glyph.setText(font, text, color, width, Align.left, true)
        font.color = color
        font.draw(batch, text, left, baseline, width, Align.left, true)
        font.color = Color.WHITE
        return glyph.height
    }
}

/** The primary action and history link share a centered row when both targets fit. */
internal class HubActionsRow(
    private val label: String,
    private val action: HubVerdict?,
    private val history: String,
    private val destination: HubVerdict,
    width: Float,
    private val buttonH: Float,
    private val linkH: Float,
    sectionGap: Float,
) {
    private val buttonW = HubDraw.buttonWidth(Fonts.buttonBold, label, width)
    private val linkW = minOf(HubDraw.linkWidth(history), width)
    private val pairW = buttonW + Fonts.px(16f) + linkW
    private val inline = pairW <= width
    val height = if (inline) max(buttonH, linkH) else buttonH + sectionGap + linkH
    private val buttonX = (width - if (inline) pairW else buttonW) / 2f
    private val linkX = if (inline) buttonX + pairW - linkW else width - linkW

    private fun button(left: Float, top: Float) =
        Rect(left + buttonX, top - (if (inline) (height + buttonH) / 2f else buttonH), buttonW, buttonH)

    private fun link(left: Float, top: Float) =
        Rect(left + linkX, top - (if (inline) (height + linkH) / 2f else height), linkW, linkH)

    fun register(regions: HitRegions<HubVerdict>, left: Float, top: Float) {
        if (action != null) regions.add(button(left, top), action)
        regions.add(link(left, top), destination)
    }

    fun draw(batch: SpriteBatch, px: Texture, left: Float, top: Float, x: Float, y: Float) {
        val plate = button(left, top)
        HubDraw.drawButtonRow(
            batch, px, Fonts.buttonBold, label, plate.left, plate.bottom, buttonW, buttonH,
            HubDraw.borderPx(), x, y, enabled = action != null,
        )
        val target = link(left, top)
        HubDraw.drawLink(batch, px, history, target, target.contains(x, y))
    }
}
