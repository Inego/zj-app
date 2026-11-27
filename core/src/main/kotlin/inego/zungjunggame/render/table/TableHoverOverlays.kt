package inego.zungjunggame.render.table

import com.badlogic.gdx.graphics.g2d.GlyphLayout
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.input.InputProfile
import inego.zungjunggame.render.claim.ClaimActionPanel
import inego.zungjunggame.render.hint.TableHintOverlays
import inego.zungjunggame.render.hint.TableHintState
import inego.zungjunggame.render.tiles.TileDrawer

/**
 * Stateless hover/hold overlay pass ([TouchTileMagnifier] and Omniscient
 * breakdown popup), painted after board HUD chrome so floating popups are
 * never covered by felt HUD labels.
 */
internal object TableHoverOverlays {
    fun render(
        batch: SpriteBatch,
        drawer: TileDrawer,
        glyphLayout: GlyphLayout,
        layout: TableLayout,
        inputs: TableRenderInputs,
        hoveredHand: HandHit?,
        hoveredClaim: ClaimActionPanel.ButtonHit?,
        live: Boolean,
        pointerWorldX: Float,
        pointerWorldY: Float,
        tileAspect: Float,
        hoverLiftFraction: Float,
        hoverScale: Float,
    ) {
        val screenW = layout.screenW
        val screenH = layout.screenH
        val hoverX = if (live) pointerWorldX else Float.NaN
        val hoverY = if (live) pointerWorldY else Float.NaN

        var magnifierTopY = Float.NaN
        val isTouch = InputProfile.detect() == InputProfile.Touch
        if (hoveredHand != null && !hoverX.isNaN() && !hoverY.isNaN()) {
            val waits = inputs.discardWaits.waitsFor(hoveredHand.tileType)
            if (isTouch) {
                magnifierTopY = TouchTileMagnifier.draw(
                    batch = batch,
                    drawer = drawer,
                    tileType = hoveredHand.tileType,
                    anchorX = pointerWorldX,
                    anchorY = pointerWorldY,
                    screenW = screenW,
                    screenH = screenH,
                    handW = layout.humanMetrics.handTileW,
                    handH = layout.humanMetrics.handTileH,
                    handGap = layout.tileGap,
                    enlargedHand = layout.humanRowEnlarged,
                    waits = waits,
                    showDiscardFace = true,
                )
            } else if (waits.isNotEmpty()) {
                magnifierTopY = TouchTileMagnifier.draw(
                    batch = batch,
                    drawer = drawer,
                    tileType = hoveredHand.tileType,
                    anchorX = hoveredHand.worldX,
                    anchorY = hoveredHand.worldY +
                        hoveredHand.h * (hoverLiftFraction + 0.5f * hoverScale),
                    screenW = screenW,
                    screenH = screenH,
                    handW = layout.humanMetrics.handTileW,
                    handH = layout.humanMetrics.handTileH,
                    handGap = layout.tileGap,
                    enlargedHand = layout.humanRowEnlarged,
                    waits = waits,
                    showDiscardFace = false,
                )
            }
        }

        val hints = if (inputs.hintsEnabled && live) inputs.hints else TableHintState.Empty
        if (hints.omniscientArms.isNotEmpty() && !hoverX.isNaN() && !hoverY.isNaN()) {
            TableHintOverlays.drawOmniscientPopup(
                batch = batch,
                drawer = drawer,
                hints = hints,
                hoveredClaim = hoveredClaim,
                hoveredHand = hoveredHand,
                magnifierTopY = magnifierTopY,
                isTouch = isTouch,
                pointerWorldX = pointerWorldX,
                screenW = screenW,
                screenH = screenH,
                humanSeat = inputs.humanSeat,
                tileAspect = tileAspect,
                hoverLiftFraction = hoverLiftFraction,
                hoverScale = hoverScale,
                glyphLayout = glyphLayout,
            )
        }
    }
}
