package inego.zungjunggame.features.board

import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.utils.TimeUtils
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.input.InputProfile
import inego.zungjunggame.net.PatternlessRule
import inego.zungjunggame.platform.SafeArea
import inego.zungjunggame.platform.UiCursor
import inego.zungjunggame.practice.HappyPathState
import inego.zungjunggame.render.assets.WhitePixel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.table.FeltChrome
import inego.zungjunggame.render.ui.AppPalette
import inego.zungjunggame.render.ui.TextFit
import inego.zungjunggame.ui.Rect
import kotlin.math.PI
import kotlin.math.sin

/** The rule and remaining status space share the table's nominal anchors in every mode. */
internal class HandStatusRow(
    felt: FeltChrome, width: Float, height: Float, safe: SafeArea.Insets, allowChicken: Boolean,
) {
    private val pad = Fonts.px(16f)
    private val left = felt.hud?.leftX ?: if (width > height) felt.leftBandInnerX + Fonts.px(10f)
        else safe.left.coerceAtLeast(0f) + pad
    private val rule = PatternlessRule.standalone(allowChicken)
    val scale = felt.labelScale
    val right = felt.hud?.rightX ?: (felt.rightBandInnerX - Fonts.px(10f))
    val top = felt.hud?.topY ?: (height - safe.top.coerceAtLeast(0f) - pad)
    val ruleRight = left + Fonts.withFaceScale(Fonts.label, scale) {
        Fonts.textWidth(Fonts.label, rule)
    } + Fonts.px(12f)

    fun drawRule(batch: SpriteBatch) {
        val font = Fonts.label
        Fonts.withFaceScale(font, scale) { Fonts.drawText(batch, font, rule, left, top, font.color) }
    }
}

/** A null target is hidden. The board never receives the concealed pattern names. */
data class PracticeTopInfo(
    val targets: String?,
    val happyPath: HappyPathState,
    val revealPending: Boolean,
    val goalBroken: Boolean = false,
    val generationError: String? = null,
)

/** One layout for the visible practice label, its status dot and the reveal control. */
internal class PracticeBadge(private val row: HandStatusRow, private val info: PracticeTopInfo) {
    private val font = Fonts.label
    private val showDot = info.generationError == null
    private val size = Fonts.px(6f) * row.scale
    private val dotLeft = row.right - size
    private val gap = size
    private val textRight = if (showDot) dotLeft - gap else row.right
    private val available = row.right - row.ruleRight
    private val maxWidth = (textRight - row.ruleRight).coerceAtLeast(0f)
    private val prompt = showDot && info.revealPending
    private val title = info.generationError ?: info.targets ?: if (prompt) L10n.get("practice.revealAgain") else "???"
    private val natural = Fonts.withFaceScale(font, row.scale) { Fonts.textWidth(font, title) }
    // Keep the instruction complete even when the normal label would be ellipsized.
    private val scale = when {
        natural <= maxWidth || maxWidth <= 0f -> row.scale
        prompt -> row.scale * maxWidth / natural
        else -> row.scale * (maxWidth / natural).coerceAtLeast(0.72f)
    }
    private val text = when {
        available <= Fonts.px(20f) -> ""
        prompt -> title
        else -> Fonts.withFaceScale(font, scale) { TextFit.ellipsize(font, title, maxWidth) }
    }
    private val width = Fonts.withFaceScale(font, scale) { Fonts.textWidth(font, text) }
    private val left = textRight - width
    private val centerY = row.top - font.capHeight * row.scale / 2f
    private val top = centerY + font.capHeight * scale / 2f

    val revealBounds: Rect? = if (showDot && info.targets == null && text.isNotEmpty()) {
        val side = maxOf(Fonts.px(44f), font.capHeight * row.scale + Fonts.px(12f))
        val hitWidth = maxOf(side, width + Fonts.px(12f)).coerceAtMost(maxWidth)
        Rect(textRight - hitWidth, centerY - side / 2f, hitWidth, side)
    } else null

    fun draw(batch: SpriteBatch, pointerX: Float, pointerY: Float) {
        row.drawRule(batch)
        if (text.isEmpty()) return
        val hovered = revealBounds?.contains(pointerX, pointerY) == true && InputProfile.detect().usesHover
        UiCursor.overLink(hovered)
        val color = when {
            info.goalBroken || !showDot -> AppPalette.danger
            hovered -> AppPalette.accent
            else -> font.color
        }
        Fonts.withFaceScale(font, scale) { Fonts.drawText(batch, font, text, left, top, color) }
        if (!showDot) return
        val dotColor = when {
            info.goalBroken -> AppPalette.danger
            info.happyPath == HappyPathState.Known -> AppPalette.success
            info.happyPath == HappyPathState.Searching -> {
                val phase = (TimeUtils.millis() % 1600L) / 1600f
                AppPalette.tint(AppPalette.accent, 0.55f + 0.35f * sin(phase * 2f * PI.toFloat()))
            }
            else -> AppPalette.rimInert
        }
        batch.setColor(dotColor)
        batch.draw(WhitePixel.get(), dotLeft, centerY - size / 2f, size, size)
        batch.setColor(com.badlogic.gdx.graphics.Color.WHITE)
    }
}
