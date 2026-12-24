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
    val fast: SetupControl, val cancel: SetupControl, val start: SetupControl,
    val selected: Set<String>, val disabled: Set<String>, val message: String?,
    val loadProgress: PracticeGenerationProgress? = null,
) {
    fun hits(actions: Map<String, ComponentAction>): Layout {
        val layout = sheet.hits(actions)
        for (control in choices + listOf(fast, cancel, start)) {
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
        val layout = PatternSheetLayout(frame, PatternCatalog.SUPPORTED, draft.goals.targetPoints)
        val gap = px(10f)
        val bar = layout.bar
        val width = layout.width
        val choices = PracticeDifficultyChoice.entries
        // Only the active segment shows its range. Budget for the longest range
        // so a change in difficulty never pushes the actions onto a new line.
        val short = choices.map { Fonts.textWidth(Fonts.small, it.label(false)) + px(18f) }
        val extra = choices.indices.maxOf { Fonts.textWidth(Fonts.small, choices[it].label(true)) + px(18f) - short[it] }
        val choiceW = short.sum() + extra
        val fast = L10n.get("setup.fast_bots")
        val cancel = L10n.get("practice.cancel")
        val start = L10n.get("practice.start")
        val working = L10n.get("practice.generating")
        val fastW = Fonts.textWidth(Fonts.small, fast) + px(24f)
        val cancelW = Fonts.textWidth(Fonts.small, cancel) + px(26f)
        val startW = maxOf(Fonts.textWidth(Fonts.smallBold, start) + px(38f),
            Fonts.textWidth(Fonts.smallBold, working) + px(12f))
        val actionsW = fastW + cancelW + startW + 2 * gap
        val wrap = choiceW + gap + actionsW > width
        val noticeHeight = when {
            loadProgress != null -> Fonts.small.lineHeight + px(8f) + gap
            message != null -> Fonts.wrappedHeight(Fonts.small, message, width, Align.left) + gap
            else -> 0f
        }
        val sheet = layout.place(L10n.get("practice.title"), draft.scroll,
            noticeHeight + bar + if (wrap) bar + px(4f) else 0f)
        val footer = sheet.footer
        val footerH = footer.height
        val scale = minOf(1f, width / choiceW)
        var x = footer.left
        val segments = choices.mapIndexed { i, choice ->
            val active = draft.difficulty == choice
            val w = (short[i] + if (active) extra else 0f) * scale
            val r = Rect(x, footer.bottom + footerH - noticeHeight - bar, w, bar)
            x += w
            SetupControl(choice.name, choice.label(active), r)
        }
        val fit = minOf(1f, (width - 2 * gap) / (actionsW - 2 * gap))
        val fastBox = Rect(if (wrap) footer.left else x + gap, footer.bottom, fastW * fit, bar)
        val startBox = Rect(footer.right - startW * fit, footer.bottom, startW * fit, bar)
        val cancelBox = Rect(startBox.left - gap - cancelW * fit, footer.bottom, cancelW * fit, bar)
        val selected = picks + draft.difficulty.name + if (draft.fastBots) setOf("fast") else emptySet()
        return PracticeSetupPlan(sheet, segments, SetupControl("fast", fast, fastBox),
            SetupControl("cancel", cancel, cancelBox), SetupControl("start", if (generating) working else start, startBox),
            selected, disabled, message, loadProgress)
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
        val fast = plan.fast
        val r = fast.rect
        val box = px(15f)
        val checked = fast.key in plan.selected
        UiPlate.drawRoundedPlate(batch, pixel, Rect(r.left, r.centerY - box / 2, box, box),
            px(3f), OverlayChrome.rowFill(fast.hover(), checked), OverlayChrome.rowRim(checked), px(1f))
        if (checked) {
            val inset = px(4f)
            batch.setColor(fast.ink())
            batch.draw(pixel, r.left + inset, r.centerY - box / 2 + inset, box - 2 * inset, box - 2 * inset)
            batch.setColor(Color.WHITE)
        }
        val textLeft = r.left + box + px(7f)
        FittedLabel.draw(batch, Fonts.small, fast.text, textLeft, r.centerY, r.right - textLeft, fast.ink())
        for (button in listOf(plan.cancel, plan.start)) {
            action(batch, button.rect, button.text, button.hover(), button.key in plan.disabled, button == plan.start)
        }
    }

    override fun dispose() = Unit
}
