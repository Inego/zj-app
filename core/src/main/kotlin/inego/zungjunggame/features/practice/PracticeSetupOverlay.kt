package inego.zungjunggame.features.practice

import com.badlogic.gdx.graphics.Camera
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.utils.Align
import com.badlogic.gdx.utils.Disposable
import inego.zungjunggame.features.score.PatternSheet
import inego.zungjunggame.features.score.PatternSheetLayout
import inego.zungjunggame.features.score.SheetPlan
import inego.zungjunggame.features.score.patternCellKey
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.practice.PatternCatalog
import inego.zungjunggame.practice.ReverseBackendProvider.PracticeGenerationProgress
import inego.zungjunggame.render.assets.WhitePixel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.fonts.Fonts.px
import inego.zungjunggame.render.ui.*
import inego.zungjunggame.ui.*

/** One frame of generation status for the setup card, supplied by the host. */
data class PracticeGenerationUiState(
    val generating: Boolean = false,
    val progress: PracticeGenerationProgress? = null,
    val unavailableReason: String? = null,
    val error: String? = null,
)

internal data class SetupControl(val key: String, val text: String, val rect: Rect)

internal data class PracticeSetupPlan(
    val sheet: SheetPlan, val choices: List<SetupControl>,
    val chicken: SetupControl, val fast: SetupControl,
    val cancel: SetupControl, val start: SetupControl,
    val selected: Set<String>, val disabled: Set<String>, val message: String?,
    val loadProgress: PracticeGenerationProgress? = null,
) {
    fun hits(actions: Map<String, ComponentAction>): Layout {
        val layout = sheet.hits(actions)
        for (control in choices + listOf(chicken, fast, cancel, start)) {
            actions[control.key]?.let { layout.hitRegions.add(control.rect, it) }
        }
        return layout
    }
}

class PracticeSetupOverlay : PatternSheet(), Disposable {
    internal fun measure(
        frame: Frame, draft: PracticeSetupState, disabled: Set<String>, generating: Boolean,
        message: String?, progress: PracticeGenerationProgress? = null,
    ): PracticeSetupPlan {
        val loadProgress = progress?.takeIf {
            generating && (it is PracticeGenerationProgress.Downloading || it is PracticeGenerationProgress.Starting)
        }
        val picks = draft.goals.patterns.mapTo(mutableSetOf()) { patternCellKey(it, draft.goals.count(it)) }
        val layout = PatternSheetLayout(frame, PatternCatalog.SUPPORTED, draft.goals.targetPoints, disabled)
        val gap = px(10f)
        val bar = layout.bar
        val rowStep = bar + px(4f)
        val width = layout.width
        val choices = PracticeDifficultyChoice.entries
        // Only the active segment shows its range. Budget for the longest range
        // so a change in difficulty never pushes the actions onto a new line.
        val short = choices.map { Fonts.textWidth(Fonts.small, it.label(false)) + px(18f) }
        val extra = choices.indices.maxOf { Fonts.textWidth(Fonts.small, choices[it].label(true)) + px(18f) - short[it] }
        val choiceW = short.sum() + extra
        val chicken = L10n.get("setup.chicken")
        val fast = L10n.get("setup.fast_bots")
        val cancel = L10n.get("practice.cancel")
        val start = L10n.get("practice.start")
        val working = L10n.get("practice.generating")
        val chickenW = Fonts.textWidth(Fonts.small, chicken) + px(24f)
        val fastW = Fonts.textWidth(Fonts.small, fast) + px(24f)
        val cancelW = Fonts.textWidth(Fonts.small, cancel) + px(26f)
        val startW = maxOf(Fonts.textWidth(Fonts.smallBold, start) + px(38f),
            Fonts.textWidth(Fonts.smallBold, working) + px(12f))
        val checksW = chickenW + gap + fastW
        val buttonsW = cancelW + gap + startW
        val actionsW = checksW + gap + buttonsW
        val extraRows = when {
            choiceW + gap + actionsW <= width -> 0
            actionsW <= width -> 1
            else -> 2
        }
        val noticeHeight = when {
            loadProgress != null -> Fonts.small.lineHeight + px(8f) + gap
            message != null -> Fonts.wrappedHeight(Fonts.small, message, width, Align.left) + gap
            else -> 0f
        }
        val sheet = layout.place(L10n.get("practice.title"), draft.scroll,
            noticeHeight + bar + extraRows * rowStep)
        val footer = sheet.footer
        val footerH = footer.height
        val scale = minOf(1f, width / choiceW)
        var x = footer.left
        val choiceY = footer.bottom + footerH - noticeHeight - bar
        val segments = choices.mapIndexed { i, choice ->
            val active = draft.difficulty == choice
            val w = (short[i] + if (active) extra else 0f) * scale
            val r = Rect(x, choiceY, w, bar)
            x += w
            SetupControl(choice.name, choice.label(active), r)
        }
        val checkY = if (extraRows == 2) footer.bottom + rowStep else footer.bottom
        val checkLeft = if (extraRows == 0) x + gap else footer.left
        val checkFit = if (extraRows == 2) minOf(1f, (width - gap) / (chickenW + fastW)) else 1f
        val chickenBox = Rect(checkLeft, checkY, chickenW * checkFit, bar)
        val fastBox = Rect(chickenBox.right + gap, checkY, fastW * checkFit, bar)
        val btnFit = if (extraRows == 2) minOf(1f, (width - gap) / (cancelW + startW)) else 1f
        val startBox = Rect(footer.right - startW * btnFit, footer.bottom, startW * btnFit, bar)
        val cancelBox = Rect(startBox.left - gap - cancelW * btnFit, footer.bottom, cancelW * btnFit, bar)
        val selected = buildSet {
            addAll(picks)
            add(draft.difficulty.name)
            if (draft.allowChickenHands) add("chicken")
            if (draft.fastBots) add("fast")
        }
        return PracticeSetupPlan(
            sheet = sheet,
            choices = segments,
            chicken = SetupControl("chicken", chicken, chickenBox),
            fast = SetupControl("fast", fast, fastBox),
            cancel = SetupControl("cancel", cancel, cancelBox),
            start = SetupControl("start", if (generating) working else start, startBox),
            selected = selected,
            disabled = disabled,
            message = message,
            loadProgress = loadProgress,
        )
    }

    internal fun draw(frame: Frame, canvas: Canvas, camera: Camera, plan: PracticeSetupPlan) {
        draw(frame, canvas, camera, plan.sheet, plan.selected, plan.disabled)
        val batch = canvas.batch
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
        val loadProgress = plan.loadProgress
        if (loadProgress != null) {
            val font = Fonts.small
            val percent = (loadProgress as? PracticeGenerationProgress.Downloading)?.percent
            val label = if (loadProgress is PracticeGenerationProgress.Downloading && percent != null) {
                FittedLabel.Label(L10n.get("nn.load.downloading"), " $percent%")
            } else if (loadProgress is PracticeGenerationProgress.Downloading) {
                FittedLabel.Label(L10n.get("nn.load.downloading"))
            } else {
                FittedLabel.Label(L10n.get("nn.load.starting"))
            }
            val labelCenterY = footer.top - font.lineHeight * 0.5f
            FittedLabel.draw(
                batch = batch,
                font = font,
                label = label,
                left = footer.left,
                centerY = labelCenterY,
                maxWidth = footer.width,
                color = AppPalette.inkMuted,
                suffixColor = AppPalette.strengthInk,
            )
            val barH = px(4f)
            val barY = footer.top - font.lineHeight - px(8f)
            batch.setColor(AppPalette.tint(AppPalette.rim, 0.55f))
            batch.draw(pixel, footer.left, barY, footer.width, barH)
            batch.setColor(AppPalette.accent)
            val fill = when (loadProgress) {
                is PracticeGenerationProgress.Downloading -> percent?.let { it / 100f } ?: 0.25f
                PracticeGenerationProgress.Starting -> 1f
                PracticeGenerationProgress.Generating -> 1f
            }
            batch.draw(pixel, footer.left, barY, footer.width * fill, barH)
            batch.setColor(Color.WHITE)
        } else {
            plan.message?.let {
                Fonts.drawWrapped(batch, Fonts.small, it, footer.left, footer.top, footer.width, Align.left, AppPalette.warning)
            }
        }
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
        for (button in listOf(plan.cancel, plan.start)) {
            action(batch, button.rect, button.text, button.hover(), button.key in plan.disabled, button == plan.start)
        }
    }

    override fun dispose() = Unit
}
