package inego.zungjunggame.features.practice

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.practice.ReverseBackendProvider.PracticeGenerationProgress
import inego.zungjunggame.render.assets.WhitePixel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.fonts.Fonts.px
import inego.zungjunggame.render.ui.AppPalette
import inego.zungjunggame.render.ui.FittedLabel
import inego.zungjunggame.render.ui.OverlayChrome
import inego.zungjunggame.render.ui.OverlayViewport
import inego.zungjunggame.render.ui.UiPlate
import inego.zungjunggame.ui.*
import inego.zungjunggame.ui.stack.Route
import kotlin.math.cos

/** Progress for the modal and feedback for the setup card. */
data class PracticeGenerationUiState(
    val progress: PracticeGenerationProgress? = null,
    val unavailableReason: String? = null,
    val error: String? = null,
)

/** Covers the setup card or the current hand while a new exercise is generated. */
internal class PracticeDealProgressComponent(
    route: Route,
    private val generation: () -> PracticeGenerationUiState,
) : Component {
    companion object {
        const val CANCEL = "practice.cancelGeneration"
    }

    override val id = ComponentId(route.key.value)
    private val progressBar = PracticeProgress()
    private lateinit var plan: DealProgressPlan

    override fun motion(frame: Frame) {
        progressBar.advance(frame.constraints.deltaSec)
        frame.keepPainting()
    }

    override fun layout(frame: Frame): Layout {
        plan = DealProgressPlan.measure(frame.constraints)
        return Layout(panel = plan.panel).also {
            it.hitRegions.add(plan.cancel, ComponentAction(CANCEL))
        }
    }

    override fun draw(frame: Frame, canvas: Canvas) {
        plan.draw(canvas.batch, frame.constraints, progressBar, generation().progress)
    }
}

private data class DealProgressPlan(
    val panel: Rect,
    val heading: Rect,
    val progress: Rect,
    val cancel: Rect,
    val title: String,
    val cancelLabel: String,
) {
    companion object {
        fun measure(c: Constraints): DealProgressPlan {
            val title = L10n.get("practice.new_deal")
            val cancel = L10n.get("practice.cancel")
            val pad = px(20f)
            val gap = px(16f)
            val buttonW = Fonts.textWidth(Fonts.small, cancel) + px(48f)
            val buttonH = maxOf(px(40f), Fonts.small.lineHeight + px(14f))
            val titleH = Fonts.body.lineHeight
            val progressH = Fonts.small.lineHeight + px(8f)
            val contentW = maxOf(buttonW, Fonts.textWidth(Fonts.body, title), PracticeProgress.width())
            val avail = OverlayViewport.available(c.worldWidth, c.worldHeight)
            val (w, h) = OverlayViewport.clampSize(contentW + 2 * pad,
                titleH + progressH + buttonH + 2 * (pad + gap), avail)
            val (x, y) = OverlayViewport.placeCentered(w, h, avail)
            val panel = Rect(x, y, w, h)
            val inset = minOf(pad, w / 6f)
            val inner = w - 2 * inset
            val buttonWidth = buttonW.coerceAtMost(inner)
            val spacing = ((h - titleH - progressH - buttonH) / 4f).coerceAtLeast(0f)
            return DealProgressPlan(
                panel,
                Rect(x + inset, panel.top - spacing - titleH, inner, titleH),
                Rect(x + inset, y + buttonH + spacing * 2, inner, progressH),
                Rect(panel.centerX - buttonWidth / 2, y + spacing, buttonWidth, buttonH),
                title, cancel,
            )
        }
    }

    fun draw(batch: SpriteBatch, c: Constraints, bar: PracticeProgress, status: PracticeGenerationProgress?) {
        val pixel = WhitePixel.get()
        batch.setColor(AppPalette.scrim)
        batch.draw(pixel, 0f, 0f, c.worldWidth, c.worldHeight)
        UiPlate.drawRoundedPlate(batch, pixel, panel, px(9f), AppPalette.panel, AppPalette.rim, px(1f))
        FittedLabel.draw(batch, Fonts.body, title, heading.left, heading.centerY, heading.width,
            AppPalette.inkStrong, FittedLabel.Align.Center)
        bar.draw(batch, progress, status)
        val hover = cancel.contains(c.pointerX, c.pointerY)
        OverlayChrome.drawButton(batch, pixel, Fonts.small, cancelLabel, cancel.left, cancel.bottom,
            cancel.width, cancel.height, OverlayChrome.rowFill(hover, false), AppPalette.rim, AppPalette.ink)
    }
}

/** Only downloads have a known total. Model startup and sampling show activity. */
private class PracticeProgress {
    companion object {
        fun width(): Float = maxOf(
            Fonts.textWidth(Fonts.small, L10n.get("nn.load.downloading") + " 100%"),
            Fonts.textWidth(Fonts.small, L10n.get("nn.load.starting")),
            Fonts.textWidth(Fonts.small, L10n.get("practice.generating")),
            px(200f),
        )
    }

    private var phase = 0f

    fun advance(seconds: Float) {
        phase = (phase + seconds / 1.6f) % 1f
    }

    fun draw(batch: SpriteBatch, area: Rect, status: PracticeGenerationProgress?) {
        val font = Fonts.small
        val percent = (status as? PracticeGenerationProgress.Downloading)?.percent
        val key = when (status) {
            is PracticeGenerationProgress.Downloading -> "nn.load.downloading"
            PracticeGenerationProgress.Generating -> "practice.generating"
            PracticeGenerationProgress.Starting, null -> "nn.load.starting"
        }
        val label = FittedLabel.Label(L10n.get(key), percent?.let { " $it%" })
        FittedLabel.draw(batch, font, label, area.left, area.top - font.lineHeight / 2, area.width,
            AppPalette.inkMuted, AppPalette.strengthInk, FittedLabel.Align.Center)
        val pixel = WhitePixel.get()
        val y = area.top - font.lineHeight - px(8f)
        val h = px(4f)
        batch.setColor(AppPalette.tint(AppPalette.rim, 0.55f))
        batch.draw(pixel, area.left, y, area.width, h)
        batch.setColor(AppPalette.accent)
        val fraction = percent?.let { it / 100f } ?: 0.25f
        val offset = if (percent == null) (1f - cos(phase * 2f * kotlin.math.PI.toFloat())) / 2f else 0f
        batch.draw(pixel, area.left + area.width * (1f - fraction) * offset, y, area.width * fraction, h)
        batch.setColor(Color.WHITE)
    }
}
