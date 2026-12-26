package inego.zungjunggame.features.practice

import com.badlogic.gdx.graphics.Camera
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.utils.Align
import com.badlogic.gdx.utils.Disposable
import inego.zungjunggame.features.score.PatternSheet
import inego.zungjunggame.features.score.PatternSheetLayout
import inego.zungjunggame.features.score.SheetHeader
import inego.zungjunggame.features.score.SheetPlan
import inego.zungjunggame.features.score.patternCellKey
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.practice.PatternCatalog
import inego.zungjunggame.render.assets.WhitePixel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.fonts.Fonts.px
import inego.zungjunggame.render.ui.*
import inego.zungjunggame.ui.*

internal data class SetupControl(val key: String, val text: String, val rect: Rect)

internal data class PracticeSetupPlan(
    val metadata: SetupControl?,
    val extras: List<SetupControl>, val rename: String?,
    val sheet: SheetPlan, val choices: List<SetupControl>,
    val chicken: SetupControl, val fast: SetupControl,
    val cancel: SetupControl, val start: SetupControl,
    val selected: Set<String>, val disabled: Set<String>, val message: String?,
) {
    fun hits(actions: Map<String, ComponentAction>): Layout {
        val layout = sheet.hits(actions)
        for (control in extras + choices + listOf(cancel, start) + if (choices.isEmpty()) emptyList() else listOf(chicken, fast)) {
            actions[control.key]?.let { layout.hitRegions.add(control.rect, it, SheetPlan.CONTROL_RANK) }
        }
        return layout
    }
}

class PracticeSetupOverlay : PatternSheet(), Disposable {
    internal val name by lazy { OverlayTextField(28).apply { promptTitle = { L10n.get("practice.rename") } } }

    override fun onPointerDown(x: Float, y: Float): Boolean {
        if (name.focused && name.pointerDown(x, y, overlayShiftPressed())) return true
        return super.onPointerDown(x, y)
    }

    override fun onPointerUp(x: Float, y: Float): Float? {
        if (name.focused) name.pointerUp()
        return super.onPointerUp(x, y)
    }

    internal fun measure(
        frame: Frame, draft: PracticeSetupState, disabled: Set<String>, message: String?,
        rows: List<SetupRow>, singleRow: SetupRow?, primary: String, side: String?, metadata: String?,
    ): PracticeSetupPlan {
        val picks = draft.active.patterns.mapTo(mutableSetOf()) { patternCellKey(it, draft.active.count(it)) }
        fun title(key: String) = SheetHeader.Title(L10n.get("practice.$key"))
        val header = when (draft.page) {
            PracticePage.Home -> title("title")
            PracticePage.Pick -> SheetHeader.Target(draft.active.targetPoints)
            PracticePage.Edit -> title("editList")
            PracticePage.View -> title(draft.viewedPreset.key)
            PracticePage.Rename -> title("rename")
        }
        val layout = PatternSheetLayout(frame, PatternCatalog.SUPPORTED, header, disabled)
        val gap = px(10f)
        val bar = layout.bar
        val rowStep = bar + px(4f)
        val choices = PracticeDifficultyChoice.entries
        val labels = choices.map { it.label() }
        val widths = labels.map { Fonts.textWidth(Fonts.small, it) + px(18f) }
        val choiceW = widths.sum()
        val chicken = L10n.get("setup.chicken")
        val fast = L10n.get("setup.fast_bots")
        val cancel = L10n.get("practice.cancel")
        val start = if (primary.isEmpty()) "" else L10n.get("practice.$primary")
        val chickenW = Fonts.textWidth(Fonts.small, chicken) + px(24f)
        val fastW = Fonts.textWidth(Fonts.small, fast) + px(24f)
        val cancelW = Fonts.textWidth(Fonts.small, cancel) + px(26f)
        val startW = Fonts.textWidth(Fonts.smallBold, start) + px(38f)
        val checksW = chickenW + gap + fastW
        val buttonsW = cancelW + gap + startW
        val actionsW = checksW + gap + buttonsW
        val sideW = side?.let { Fonts.textWidth(Fonts.small, L10n.get("practice.$it")) + px(26f) } ?: 0f
        val home = singleRow != null
        val landscape = frame.constraints.worldWidth > frame.constraints.worldHeight
        val singleLabel = L10n.get("practice.single")
        val mixedLabel = L10n.get("practice.mixed")
        val titleW = if (header is SheetHeader.Title) Fonts.textWidth(Fonts.buttonBold, header.text) + bar + gap else 0f
        val summaryW = metadata?.let { Fonts.textWidth(Fonts.small, it) } ?: 0f
        val single = singleRow?.let {
            SetupRows(listOf(it), if (landscape) layout.available else layout.width, bar,
                single = true, fitFrom = if (landscape) 0f else null)
        }
        val fitFrom = when {
            single != null && landscape -> {
                val tabW = maxOf(Fonts.textWidth(Fonts.small, singleLabel), Fonts.textWidth(Fonts.small, mixedLabel)) + px(24f)
                maxOf(titleW, 2 * tabW + gap, choiceW, actionsW, single.width)
            }
            draft.page == PracticePage.View || draft.page == PracticePage.Edit -> maxOf(
                titleW + if (metadata == null) 0f else gap + summaryW,
                buttonsW + if (side == null) 0f else sideW + gap,
            )
            else -> null
        }
        val content = SetupRows(rows, if (fitFrom == null) layout.width else layout.available, bar, fitFrom = fitFrom)
        val width = content.width
        val body = if (single != null && !draft.mixed) single else content
        val extraRows = when {
            choiceW + gap + actionsW <= width -> 0
            actionsW <= width -> 1
            else -> 2
        }
        val noticeHeight = message?.let { Fonts.wrappedHeight(Fonts.small, it, width, Align.left) + gap } ?: 0f
        val bodyHeight = when {
            draft.picker -> null
            // Both tabs share the taller natural height, up to six visible rows.
            single != null && landscape -> minOf(6 * rowStep, maxOf(single.height, content.height)) + gap
            home -> 6 * rowStep + gap
            else -> maxOf(2 * rowStep, body.height) + gap
        }
        val base = layout.place(draft.scroll,
            noticeHeight + bar + if (home) extraRows * rowStep else 0f,
            if (home) bar else 0f, bodyHeight, width)
        val summary = metadata?.let {
            val box = base.headerBox
            val w = minOf(summaryW, maxOf(box.width * 0.5f, width - titleW - gap))
            SetupControl("summary", it, Rect(box.right - w, box.bottom, w, box.height))
        }
        val extras = mutableListOf<SetupControl>()
        val footer = base.footer
        if (home) {
            val w = (width + gap) / 2
            fun tab(i: Int) = Rect(footer.left + i * w, base.view.top, w - gap, bar)
            extras += SetupControl("single", singleLabel, tab(0))
            extras += SetupControl("mixed", mixedLabel, tab(1))
        }
        val sheet = if (draft.picker) base else {
            val height = maxOf(base.view.height, body.height + gap)
            val scroll = draft.scroll.coerceIn(0f, height - base.view.height)
            val inset = if (body === single) (height - body.height) / 2 else 0f
            val cells = body.place(footer.left + (width - body.width) / 2, base.view.top + scroll - inset)
            val headerBox = if (summary == null) base.headerBox else base.headerBox.copy(width = base.headerBox.width - summary.rect.width - gap)
            base.copy(headerBox = headerBox, height = height, scroll = scroll, cells = cells,
                showBodyDividers = !home)
        }
        val footerH = footer.height
        val scale = minOf(1f, width / choiceW)
        var x = footer.left
        val choiceY = footer.bottom + footerH - noticeHeight - bar
        val segments = choices.mapIndexed { i, choice ->
            val w = widths[i] * scale
            val r = Rect(x, choiceY, w, bar)
            x += w
            SetupControl(choice.name, labels[i], r)
        }
        val checkY = if (extraRows == 2) footer.bottom + rowStep else footer.bottom
        val checkLeft = if (extraRows == 0) x + gap else footer.left
        val checkFit = if (extraRows == 2) minOf(1f, (width - gap) / (chickenW + fastW)) else 1f
        val chickenBox = Rect(checkLeft, checkY, chickenW * checkFit, bar)
        val fastBox = Rect(chickenBox.right + gap, checkY, fastW * checkFit, bar)
        val gaps = if (side == null) gap else 2 * gap
        val btnFit = minOf(1f, (width - gaps) / (cancelW + startW + sideW))
        if (side != null) extras += SetupControl("side", L10n.get("practice.$side"),
            Rect(footer.left, footer.bottom, sideW * btnFit, bar))
        val startBox = Rect(footer.right - startW * btnFit, footer.bottom, startW * btnFit, bar)
        val cancelBox = Rect(startBox.left - gap - cancelW * btnFit, footer.bottom, cancelW * btnFit, bar)
        val selected = buildSet {
            add(if (draft.mixed) "mixed" else "single")
            add("list" + draft.selectedId)
            addAll(picks)
            add(draft.difficulty.name)
            if (draft.allowChickenHands) add("chicken")
            if (draft.fastBots) add("fast")
        }
        return PracticeSetupPlan(
            metadata = summary, extras = extras, rename = draft.nameDraft.takeIf { draft.page == PracticePage.Rename },
            sheet = sheet,
            choices = if (home) segments else emptyList(),
            chicken = SetupControl("chicken", chicken, chickenBox),
            fast = SetupControl("fast", fast, fastBox),
            cancel = SetupControl("cancel", cancel, cancelBox),
            start = SetupControl("start", start, startBox),
            selected = selected,
            disabled = disabled,
            message = message,
        )
    }

    internal fun draw(frame: Frame, canvas: Canvas, camera: Camera, plan: PracticeSetupPlan) {
        draw(frame, canvas, camera, plan.sheet, plan.selected, plan.disabled)
        val batch = canvas.batch
        plan.metadata?.let {
            FittedLabel.draw(batch, Fonts.small, it.text, it.rect.left, it.rect.centerY, it.rect.width,
                AppPalette.inkMuted, FittedLabel.Align.Right)
        }
        val pixel = WhitePixel.get()
        val c = frame.constraints
        fun SetupControl.hover() = key !in plan.disabled && rect.contains(c.pointerX, c.pointerY)
        fun SetupControl.ink() = when {
            key in plan.disabled -> AppPalette.inkInert
            key in plan.selected -> AppPalette.accent
            hover() -> AppPalette.inkStrong
            else -> AppPalette.ink
        }
        fun drawCheckbox(control: SetupControl) {
            val r = control.rect
            val box = px(15f)
            val checked = control.key in plan.selected
            UiPlate.drawRoundedPlate(batch, pixel, Rect(r.left, r.centerY - box / 2, box, box),
                px(3f), OverlayChrome.rowFill(control.hover(), checked), OverlayChrome.rowRim(checked), px(1f))
            if (checked) {
                val inset = px(4f)
                batch.setColor(control.ink())
                batch.draw(pixel, r.left + inset, r.centerY - box / 2 + inset, box - 2 * inset, box - 2 * inset)
                batch.setColor(Color.WHITE)
            }
            val textLeft = r.left + box + px(7f)
            FittedLabel.draw(batch, Fonts.small, control.text, textLeft, r.centerY,
                (r.right - textLeft).coerceAtLeast(1f), control.ink())
        }
        val footer = plan.sheet.footer
        plan.message?.let {
            Fonts.drawWrapped(batch, Fonts.small, it, footer.left, footer.top, footer.width, Align.left, AppPalette.warning)
        }
        if (plan.rename != null) {
            val r = plan.sheet.view
            if (!name.focused) name.beginEdit(plan.rename)
            name.layout(footer.left, r.centerY - px(18f), footer.width, px(36f))
            name.render(batch, pixel, Fonts.small, c.pointerX, c.pointerY)
        } else if (name.focused) name.blur()
        for (item in plan.extras) action(batch, item.rect, item.text, item.hover(),
            item.key in plan.disabled, item.key in plan.selected)
        if (plan.choices.isNotEmpty()) {
            val first = plan.choices.first().rect
            val group = Rect(first.left, first.bottom + px(3f), plan.choices.last().rect.right - first.left,
                first.height - px(6f))
            UiPlate.drawRoundedPlate(batch, pixel, group, px(5f), AppPalette.plateDeep, AppPalette.rim, px(1f))
            for (choice in plan.choices) {
                val r = choice.rect
                val active = choice.key in plan.selected
                if (active || choice.hover()) {
                    val box = Rect(r.left + px(1f), group.bottom + px(1f), r.width - px(2f), group.height - px(2f))
                    UiPlate.drawRoundedPlate(batch, pixel, box, px(4f), OverlayChrome.rowFill(choice.hover(), active),
                        Color.CLEAR, 0f)
                }
                FittedLabel.draw(batch, Fonts.small, choice.text, r.left + px(4f), r.centerY, r.width - px(8f),
                    choice.ink(), FittedLabel.Align.Center)
            }
            drawCheckbox(plan.chicken)
            drawCheckbox(plan.fast)
        }
        for (button in listOf(plan.cancel, plan.start)) {
            if (button.text.isNotEmpty()) action(batch, button.rect, button.text, button.hover(), button.key in plan.disabled, button == plan.start)
        }
    }

    override fun dispose() = Unit
}
