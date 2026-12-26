package inego.zungjunggame.features.score

import com.badlogic.gdx.utils.Align
import com.badlogic.gdx.graphics.Camera
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.render.assets.WhitePixel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.fonts.Fonts.px
import inego.zungjunggame.render.ui.*
import inego.zungjunggame.ui.*

open class PatternSheet : GestureSurface<Float?> {
    private val body = OverlayBodyScroll()
    private val closeButton = CloseButton()
    override fun scrollOffset() = body.scrollY
    override fun scrollCoasting() = body.isCoasting
    fun advance(delta: Float) = body.advance(delta)
    override fun onPointerDown(x: Float, y: Float) = body.beginPointer(x, y)
    override fun onPointerDrag(x: Float, y: Float) = body.dragTo(y)
    override fun onPointerUp(x: Float, y: Float) = if (body.endPointer()) body.scrollY else null
    override fun cancelGesture() = body.cancel()
    override fun onScroll(amountY: Float, x: Float, y: Float): Boolean {
        body.wheel(amountY)
        return true
    }

    internal fun draw(
        frame: Frame, canvas: Canvas, camera: Camera, plan: SheetPlan,
        selected: Set<String> = emptySet(), disabled: Set<String> = emptySet(),
    ) {
        val batch = canvas.batch
        val pixel = WhitePixel.get()
        val c = frame.constraints
        val v = plan.view
        batch.setColor(AppPalette.scrim)
        batch.draw(pixel, 0f, 0f, c.worldWidth, c.worldHeight)
        UiPlate.drawRoundedPlate(batch, pixel, plan.panel, px(9f), surface, AppPalette.rim, px(1f))
        body.layout(v.left, v.bottom, v.width, v.height, plan.height, plan.scroll)
        val x = body.hoverX(c.pointerX)
        val y = body.hoverY(c.pointerY)
        fun rule(r: Rect, color: Color) {
            batch.setColor(color)
            batch.draw(pixel, r.left, r.bottom, r.width, r.height)
            batch.setColor(Color.WHITE)
        }
        val box = plan.headerBox
        when (val header = plan.header) {
            is SheetHeader.Title -> FittedLabel.draw(batch, Fonts.buttonBold, header.text, box.left, box.centerY,
                box.width, AppPalette.inkStrong)
            is SheetHeader.Target -> drawTargetTotal(batch, box, header.points.toString())
        }
        val close = plan.close
        closeButton.layoutAt(close.left, close.bottom, close.width)
        closeButton.render(batch, pixel, x, y)
        if (plan.clear != null) {
            action(batch, plan.clear, L10n.get("sheet.clear"), plan.clear.contains(x, y), "clear" in disabled)
        }
        if (plan.showBodyDividers) {
            rule(Rect(box.left, v.top, plan.footer.width, px(1f)), AppPalette.rim)
            if (plan.footer.height > 0f) rule(Rect(box.left, v.bottom - px(1f), plan.footer.width, px(1f)), AppPalette.rim)
        }
        plan.divider?.let { rule(it, sectionRule) }
        body.drawBody(batch, camera, pixel, c.pointerX, c.pointerY) {
            for (r in plan.rules) rule(r, sectionRule)
            for (cell in plan.cells) {
                if (!cell.rect.intersects(v)) continue
                val muted = cell.groupDisabled || cell.id in disabled
                val hover = !muted && body.hitsContent(x, y) && cell.rect.contains(x, y)
                drawCell(batch, cell, cell.id in selected, muted, hover, plan.header is SheetHeader.Title)
            }
        }
    }

    private fun drawTargetTotal(batch: SpriteBatch, rect: Rect, points: String) {
        val label = L10n.get("sheet.total")
        val numberWidth = Fonts.textWidth(Fonts.wallCount, points)
        val labelWidth = minOf(Fonts.textWidth(Fonts.small, label), rect.width - px(9f) - numberWidth)
        FittedLabel.draw(batch, Fonts.small, label, rect.left, rect.centerY, labelWidth, AppPalette.groupLabelInk)
        val x = rect.left + labelWidth + px(9f)
        FittedLabel.draw(batch, Fonts.wallCount, points, x, rect.centerY, numberWidth, AppPalette.totalAccent)
    }

    protected fun action(batch: SpriteBatch, r: Rect, text: String, hover: Boolean, disabled: Boolean,
                         primary: Boolean = false) {
        val fill = when {
            disabled -> OverlayChrome.inertFill()
            hover -> AppPalette.plateHover
            primary -> AppPalette.buttonFillPrimary
            else -> surface
        }
        val rim = when {
            disabled -> OverlayChrome.inertRim()
            primary -> AppPalette.accent
            else -> AppPalette.rim
        }
        val ink = when {
            disabled -> OverlayChrome.inertInk()
            primary -> AppPalette.accent
            else -> AppPalette.ink
        }
        val box = r.copy(bottom = r.bottom + px(3f), height = r.height - px(6f))
        UiPlate.drawRoundedPlate(batch, WhitePixel.get(), box, px(5f), fill, rim, px(1f))
        FittedLabel.draw(batch, if (primary) Fonts.smallBold else Fonts.small, text, r.left + px(6f),
            r.centerY, r.width - px(12f), ink, FittedLabel.Align.Center)
    }

    private fun drawCell(batch: SpriteBatch, cell: SheetCell, active: Boolean, muted: Boolean,
                         hover: Boolean, links: Boolean) {
        val r = cell.rect
        val cy = r.centerY
        when (cell.kind) {
            SheetCellKind.Link -> return Hyperlink.drawCentered(batch, WhitePixel.get(), cell.name, r, hover, !muted)
            SheetCellKind.Separator -> {
                FittedLabel.draw(batch, Fonts.small, cell.name, r.left, cy, r.width, AppPalette.inkMuted, FittedLabel.Align.Center)
                return
            }
            SheetCellKind.Points -> {
                FittedLabel.draw(batch, Fonts.smallBold, cell.points, r.left, cy, r.width, AppPalette.accent, FittedLabel.Align.Right)
                return
            }
            SheetCellKind.Total -> {
                FittedLabel.draw(batch, Fonts.buttonBold, cell.points, r.left, cy, r.width,
                    AppPalette.totalAccent, FittedLabel.Align.Right)
                return
            }
            SheetCellKind.Radio -> return RadioGroup.drawRow(
                batch, WhitePixel.get(), r, cell.name, active, hover, cell.points, enabled = !muted,
                detailWidth = cell.detailWidth,
            )
            SheetCellKind.Edit, SheetCellKind.Remove -> {
                val remove = cell.kind == SheetCellKind.Remove
                if (hover && !muted) action(batch, r, "", hover, muted)
                val size = r.height * 0.45f
                batch.setColor(when {
                    muted -> OverlayChrome.inertInk()
                    hover && remove -> AppPalette.danger
                    hover -> AppPalette.inkStrong
                    else -> AppPalette.inkQuiet
                })
                batch.draw(if (remove) UiIcons.trash else UiIcons.pencil,
                    r.centerX - size / 2, cy - size / 2, size, size)
                batch.setColor(Color.WHITE)
                return
            }
            SheetCellKind.ListItem -> {
                val align = if (cell.id == null) Align.left else Align.center
                if (cell.id != null) action(batch, r, "", hover, muted, active)
                val width = r.width - px(12f)
                val h = Fonts.wrappedHeight(Fonts.small, cell.name, width, align)
                Fonts.drawWrapped(batch, Fonts.small, cell.name, r.left + px(6f), cy + h / 2,
                    width, align, if (active) AppPalette.accent else AppPalette.ink)
                return
            }
            SheetCellKind.Pattern -> Unit
        }
        if (cell.id == null) {
            FittedLabel.draw(batch, Fonts.smallBold, cell.name, r.left + px(4f), cy,
                r.width - px(4f), if (muted) AppPalette.inkInert else AppPalette.groupLabelInk)
            return
        }
        val ink = when {
            links -> patternLinkInk(hover)
            muted -> AppPalette.inkInert
            active -> AppPalette.accent
            hover -> AppPalette.inkStrong
            else -> AppPalette.ink
        }
        val points = if (muted) AppPalette.inkInert else AppPalette.accent
        val pixel = WhitePixel.get()
        if (cell.dotBefore) {
            FittedLabel.draw(batch, Fonts.buttonBold, "·", r.left - px(6f), cy, px(6f),
                AppPalette.inkMuted, FittedLabel.Align.Center)
        }
        if (active || hover && !links) {
            val h = minOf(px(30f), r.height - px(4f))
            UiPlate.drawRoundedPlate(batch, pixel, Rect(r.left, cy - h / 2, r.width, h), px(4f),
                OverlayChrome.rowFill(hover, active), OverlayChrome.rowRim(active), px(1f))
        }
        val scoreFont = Fonts.smallBold
        val scoreW = Fonts.textWidth(scoreFont, cell.points)
        val labelW = minOf(Fonts.textWidth(Fonts.small, cell.name), r.width - scoreW - px(13f))
        val left = r.centerX - (labelW + px(5f) + scoreW) / 2
        FittedLabel.draw(batch, Fonts.small, cell.name, left, cy, labelW, ink)
        val scoreLeft = left + labelW + px(5f)
        FittedLabel.draw(batch, scoreFont, cell.points, scoreLeft, cy, scoreW, points)
    }

    private companion object {
        val surface = AppPalette.tint(AppPalette.panel, 1f)
        val sectionRule = AppPalette.tint(AppPalette.rim, 0.20f)
    }
}
