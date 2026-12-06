package inego.zungjunggame.render.ui

import com.badlogic.gdx.graphics.Camera
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.ui.Rect
import kotlin.math.min

/** A single model picker popup. The form supplies labels and owns the selected value. */
class ModelDropdown {
    private val list = OverlayBodyScroll()
    private var visible = false
    private var offset = 0f
    private var rowHeight = 0f
    private var count = 0
    private var pressed = false

    /**
     * Whether the next painted frame is a fresh open and must bring the selected
     * row into view. Set here and on [reset] rather than derived from `visible`,
     * so a resize that hides the list for a frame cannot re-reveal it and throw
     * away the player's own scroll.
     */
    private var revealPending = true

    fun reset() {
        list.cancel()
        visible = false
        pressed = false
        offset = 0f
        revealPending = true
    }

    fun wheel(amount: Float) {
        if (visible) offset = list.wheel(amount)
    }

    fun advance(delta: Float) {
        if (visible) offset = list.advance(delta)
    }

    fun isCoasting(): Boolean = visible && list.isCoasting

    fun press(x: Float, y: Float) {
        pressed = visible && list.beginPointer(x, y)
        if (pressed) offset = list.scrollY
    }

    fun drag(y: Float) {
        if (pressed) offset = list.dragTo(y)
    }

    fun release(x: Float, y: Float): Release {
        val wasPressed = pressed
        pressed = false
        if (!wasPressed) return Release.Dismiss
        if (list.endPointer()) return Release.KeepOpen
        val row = if (list.hitsContent(x, y)) {
            list.rowIndexAt(y, headerH = 0f, rowH = rowHeight, strideY = rowHeight, count = count)
        } else null
        return if (row == null) Release.Dismiss else Release.Select(row)
    }

    sealed interface Release {
        data object Dismiss : Release
        data object KeepOpen : Release
        data class Select(val index: Int) : Release
    }

    fun draw(
        batch: SpriteBatch,
        camera: Camera,
        pixel: Texture,
        anchor: Rect,
        panel: Rect,
        labels: List<FittedLabel.Label>,
        selected: Int,
        pointerX: Float,
        pointerY: Float,
    ) {
        rowHeight = anchor.height
        count = labels.size
        val below = (anchor.bottom - panel.bottom).coerceAtLeast(0f)
        val above = (panel.top - anchor.top).coerceAtLeast(0f)
        val desired = min(count, MAX_ROWS) * rowHeight
        val opensDown = below >= desired || below >= above
        val height = min(desired, if (opensDown) below else above)
        val bottom = if (opensDown) anchor.bottom - height else anchor.top
        visible = height > 1f
        if (!visible) return

        val contentHeight = count * rowHeight
        list.layout(anchor.left, bottom, anchor.width, height, contentHeight, offset)
        if (revealPending) {
            // A fresh open lands on the current value, as the language picker
            // does: minimal travel from the top, computed against this layout.
            revealPending = false
            offset = list.revealRowOffset(
                index = selected,
                rowH = rowHeight,
                strideY = rowHeight,
                currentScrollY = 0f,
            )
            list.layout(anchor.left, bottom, anchor.width, height, contentHeight, offset)
        }
        offset = list.scrollY
        OverlayChrome.drawPanel(batch, pixel, anchor.left, bottom, anchor.width, height, AppPalette.panelDeep)
        val hoverX = list.hoverX(pointerX)
        val hoverY = list.hoverY(pointerY)
        val hovered = if (list.hitsContent(hoverX, hoverY)) {
            list.rowIndexAt(hoverY, 0f, rowHeight, rowHeight, count)
        } else null
        val pad = Fonts.px(10f)
        val width = anchor.width - list.gutter
        list.drawBody(batch, camera, pixel, pointerX, pointerY) {
            for (index in labels.indices) {
                val rowBottom = list.contentTop - (index + 1) * rowHeight
                if (rowBottom + rowHeight <= bottom || rowBottom >= bottom + height) continue
                if (index == hovered || index == selected) {
                    batch.setColor(if (index == selected) AppPalette.plateSelected else AppPalette.plateRaised)
                    batch.draw(pixel, anchor.left, rowBottom, width, rowHeight)
                    batch.setColor(Color.WHITE)
                }
                FittedLabel.draw(
                    batch, Fonts.button, labels[index], anchor.left + pad, rowBottom + rowHeight * 0.5f,
                    (width - 2 * pad).coerceAtLeast(1f), AppPalette.ink,
                    suffixColor = AppPalette.strengthInk,
                    rightAlignSuffix = true,
                )
            }
        }
    }

    private companion object {
        const val MAX_ROWS = 5
    }
}
