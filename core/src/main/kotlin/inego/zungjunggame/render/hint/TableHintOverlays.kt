package inego.zungjunggame.render.hint

import com.badlogic.gdx.graphics.g2d.GlyphLayout
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.render.claim.ClaimActionPanel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.table.HandHit
import inego.zungjunggame.render.tiles.TileDrawer
import inego.zungjunggame.render.ui.AppPalette
import inego.zungjunggame.render.ui.UiChip

/**
 * Stateless renderer for table-level hint overlays: per-tile MC / Omniscient
 * hand labels and the hover Omniscient breakdown popup.
 */
object TableHintOverlays {
    /**
     * Draw slim top-edge indicator bars above hand tiles for close alternatives
     * and caution/avoid discards, leaving ordinary keepers unmarked.
     */
    fun drawOptionBars(
        batch: SpriteBatch,
        chip: UiChip,
        grades: Map<Choice, OptionGrade>,
        hits: List<HandHit>,
        pressedVisualId: Int,
        hoveredVisualId: Int,
        recommendedDiscardTypes: Set<Int>,
        hoverLiftFraction: Float,
        hoverScale: Float,
    ) {
        if (grades.isEmpty()) return
        val barH = Fonts.px(4f)
        val gap = Fonts.px(4f)
        for (hit in hits) {
            val grade = grades[Choice.discard(hit.tileType)] ?: continue
            val color = when (grade) {
                OptionGrade.Close -> AppPalette.infoInkSoft
                OptionGrade.Caution -> AppPalette.warningInk
                OptionGrade.Avoid -> AppPalette.danger
                OptionGrade.Recommended, OptionGrade.Neutral -> continue
            }
            val topY = when {
                hit.visualId == pressedVisualId -> hit.worldY + hit.h * 0.5f
                hit.visualId == hoveredVisualId ->
                    hit.worldY + hit.h * (hoverLiftFraction + 0.5f * hoverScale)
                hit.tileType in recommendedDiscardTypes ->
                    hit.worldY + hit.h * (hoverLiftFraction * 0.85f + 0.5f * 1.05f)
                else -> hit.worldY + hit.h * 0.5f
            }
            val barW = hit.w * 0.58f
            chip.drawBar(batch, hit.worldX - barW * 0.5f, topY + gap, barW, barH, color)
        }
    }

    fun drawThreats(batch: SpriteBatch, hints: TableHintState, hits: List<HandHit>) {
        val study = hints.study ?: return
        val danger = hints.coach?.danger.orEmpty()
        val support = study.contributors()
        val font = Fonts.small
        for (hit in hits) {
            if (hit.tileType in support) {
                val mark = "+"
                Fonts.drawText(batch, font, mark, hit.worldX - Fonts.textWidth(font, mark) / 2,
                    hit.worldY + hit.h * 0.62f, inego.zungjunggame.render.ui.AppPalette.accent)
            }
            if (!study.threats) continue
            val tier = danger[hit.tileType] ?: continue
            if (!study.advanced && tier != Danger.Caution && tier != Danger.High) continue
            val label = tier.name + if (hit.tileType in hints.coach?.severe.orEmpty()) " !" else ""
            val ink = when (tier) {
                Danger.Safe -> inego.zungjunggame.render.ui.AppPalette.inkSage
                Danger.Low -> inego.zungjunggame.render.ui.AppPalette.infoInkSoft
                Danger.Caution -> inego.zungjunggame.render.ui.AppPalette.warningInk
                Danger.High -> inego.zungjunggame.render.ui.AppPalette.dangerInk
            }
            val width = Fonts.textWidth(font, label)
            val scale = minOf(1f, hit.w * 0.95f / width)
            Fonts.withFaceScale(font, scale) {
                Fonts.drawText(batch, font, label, hit.worldX - width * scale / 2,
                    hit.worldY + hit.h * 0.66f + font.capHeight, ink)
            }
        }
    }

    /**
     * Draw MC or Omniscient per-option labels above the human hand tiles.
     */
    fun drawHandLabels(
        batch: SpriteBatch,
        hints: TableHintState,
        handHits: List<HandHit>,
        glyphLayout: GlyphLayout,
        pressedVisualId: Int,
        hoveredVisualId: Int,
        recommendedDiscardTypes: Set<Int>,
        hoverLiftFraction: Float,
        hoverScale: Float,
    ) {
        if (hints.omniscientArms.isNotEmpty()) {
            OmniscientHintLabels.drawAboveHands(
                batch = batch,
                arms = hints.omniscientArms,
                hits = handHits,
                glyphLayout = glyphLayout,
            ) { hit ->
                when {
                    hit.visualId == pressedVisualId -> hit.worldY + hit.h * 0.5f
                    hit.visualId == hoveredVisualId ->
                        hit.worldY + hit.h * (hoverLiftFraction + 0.5f * hoverScale)
                    hit.tileType in recommendedDiscardTypes ->
                        hit.worldY + hit.h * (hoverLiftFraction * 0.85f + 0.5f * 1.05f)
                    else -> hit.worldY + hit.h * 0.5f
                }
            }
        } else if (hints.mcArms.isNotEmpty()) {
            McHintLabels.drawAboveHands(batch, hints.mcArms, handHits, glyphLayout)
        }
    }

    /**
     * Draw the floating Omniscient pattern breakdown popup for whichever claim
     * button or hand tile is currently hovered.
     */
    fun drawOmniscientPopup(
        batch: SpriteBatch,
        drawer: TileDrawer,
        hints: TableHintState,
        hoveredClaim: ClaimActionPanel.ButtonHit?,
        hoveredHand: HandHit?,
        magnifierTopY: Float,
        isTouch: Boolean,
        pointerWorldX: Float,
        screenW: Float,
        screenH: Float,
        humanSeat: Int,
        tileAspect: Float,
        hoverLiftFraction: Float,
        hoverScale: Float,
        glyphLayout: GlyphLayout,
    ) {
        val arms = hints.omniscientArms
        if (arms.isEmpty()) return

        if (hoveredClaim != null) {
            val arm = arms.firstOrNull {
                it.choice.kind == hoveredClaim.choice.kind &&
                    it.choice.payload == hoveredClaim.choice.payload
            }
            if (arm != null) {
                OmniscientBreakdownPopup.draw(
                    batch = batch,
                    drawer = drawer,
                    arm = arm,
                    anchorX = hoveredClaim.cx,
                    anchorTopY = hoveredClaim.cy + hoveredClaim.h * 0.5f + Fonts.px(24f),
                    screenW = screenW,
                    screenH = screenH,
                    humanSeat = humanSeat,
                    tileAspect = tileAspect,
                    glyphLayout = glyphLayout,
                )
            }
        } else if (hoveredHand != null) {
            val arm = arms.firstOrNull {
                it.choice.kind == ChoiceKind.Discard && it.choice.payload == hoveredHand.tileType
            }
            if (arm != null) {
                val baseTop = hoveredHand.worldY +
                    hoveredHand.h * (hoverLiftFraction + 0.5f * hoverScale)
                val anchorTopY = if (!magnifierTopY.isNaN()) {
                    magnifierTopY
                } else {
                    baseTop + Fonts.px(24f)
                }
                OmniscientBreakdownPopup.draw(
                    batch = batch,
                    drawer = drawer,
                    arm = arm,
                    anchorX = if (isTouch) pointerWorldX else hoveredHand.worldX,
                    anchorTopY = anchorTopY,
                    screenW = screenW,
                    screenH = screenH,
                    humanSeat = humanSeat,
                    tileAspect = tileAspect,
                    glyphLayout = glyphLayout,
                )
            }
        }
    }
}
