package inego.zungjunggame.features.practice

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.practice.ExerciseErrorKind
import inego.zungjunggame.practice.ExerciseStatus
import inego.zungjunggame.practice.HappyPathState
import inego.zungjunggame.practice.PatternCatalog
import inego.zungjunggame.practice.PracticeGoals
import inego.zungjunggame.platform.SafeArea
import inego.zungjunggame.render.assets.WhitePixel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.ui.AppPalette
import inego.zungjunggame.render.ui.FittedLabel
import inego.zungjunggame.render.ui.OverlayChrome
import inego.zungjunggame.render.ui.ParkDrag
import inego.zungjunggame.render.ui.ParkGeometry
import inego.zungjunggame.ui.GestureSurface
import inego.zungjunggame.ui.Rect
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** The HUD and the end-of-hand checklist describe the same minimum. */
internal fun PracticeGoals.targetName(id: String, short: Boolean = false): String = when {
    id == PatternIds.VALUE_HONOR_SETS -> L10n.format(id, minimumValueHonors) + if (minimumValueHonors < 4) "+" else ""
    short -> L10n.getOrNull("$id.short") ?: L10n.get(id)
    else -> L10n.get(id)
}

/** Everything the practice HUD paints this frame, supplied by the host. */
data class PracticeHudUiState(
    val goals: PracticeGoals,
    val difficulty: PracticeDifficultyChoice,
    val moves: Int,
    val errors: Int,
    val hintAvailable: Boolean,
    val happyPath: HappyPathState = HappyPathState.Known,
    val lastErrorKind: ExerciseErrorKind? = null,
    val status: ExerciseStatus = ExerciseStatus.IN_PROGRESS,
    val generating: Boolean = false,
    val generationError: String? = null,
)

/** What a completed press on the practice HUD resolved. */
data class PracticeHudVerdict(val selectedId: String? = null)

/** GL-free snapshot of the HUD's gesture rects for the last laid-out frame. */
data class PracticeHudGeometry(val gestureRects: List<Rect>)

/**
 * Non-blocking in-hand practice HUD (Task 3.2): a slim draggable bar with the
 * target combo, counters, New Deal/Change patterns controls, and an
 * inline warning strip while an error is live. Once the hand resolves, the
 * shared [inego.zungjunggame.features.score.ScoreBreakdownOverlay] takes over
 * the hand-end summary.
 */
class PracticeHudOverlay : GestureSurface<PracticeHudVerdict>, com.badlogic.gdx.utils.Disposable {

    override fun dispose() = Unit

    companion object {
        const val SELECT_HINT = "practice.hint"
        const val SELECT_NEW_DEAL = "practice.new_deal"
        const val SELECT_PATTERNS = "practice.change_patterns"
    }

    private enum class HitKind { Hint, NewDeal, Patterns }

    private data class Hit(val kind: HitKind, val left: Float, val bottom: Float, val w: Float, val h: Float) {
        fun contains(x: Float, y: Float): Boolean =
            x >= left && x <= left + w && y >= bottom && y <= bottom + h
    }

    private val hits = ArrayList<Hit>(12)
    private val gestureRects = ArrayList<Rect>(4)
    private val park = ParkDrag()
    private var barRect: Rect? = null
    private var hintEnabledNow = false
    private var generatingNow = false

    private fun whitePixel(): Texture = WhitePixel.get()

    fun measureGeometry(): PracticeHudGeometry = PracticeHudGeometry(gestureRects.toList())

    override fun onPointerDown(x: Float, y: Float): Boolean {
        val bar = barRect
        val onBar = bar != null && x >= bar.left && x <= bar.right && y >= bar.bottom && y <= bar.top
        if (onBar) {
            park.begin(x, y, movesBlock = true)
            return true
        }
        return hitAt(x, y) != null
    }

    override fun onPointerDrag(x: Float, y: Float): PracticeHudVerdict? {
        if (!park.active) return null
        park.drag(x, y)
        return PracticeHudVerdict()
    }

    override fun onPointerUp(x: Float, y: Float): PracticeHudVerdict {
        val released = if (park.active) park.release() else null
        if (released != null && released.moved) return PracticeHudVerdict()
        if (x.isNaN() || y.isNaN()) return PracticeHudVerdict()
        val hit = hitAt(x, y) ?: return PracticeHudVerdict()
        val id = when (hit.kind) {
            HitKind.Hint -> if (hintEnabledNow) SELECT_HINT else return PracticeHudVerdict()
            HitKind.NewDeal -> if (generatingNow) return PracticeHudVerdict() else SELECT_NEW_DEAL
            HitKind.Patterns -> SELECT_PATTERNS
        }
        return PracticeHudVerdict(selectedId = id)
    }

    override fun cancelGesture() {
        park.cancel()
    }

    private fun hitAt(x: Float, y: Float): Hit? {
        for (i in hits.lastIndex downTo 0) {
            if (hits[i].contains(x, y)) return hits[i]
        }
        return null
    }

    fun render(
        batch: SpriteBatch,
        screenW: Float,
        screenH: Float,
        state: PracticeHudUiState?,
        pointerWorldX: Float = Float.NaN,
        pointerWorldY: Float = Float.NaN,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        hits.clear()
        gestureRects.clear()
        barRect = null
        hintEnabledNow = state?.hintAvailable == true
        generatingNow = state?.generating == true
        if (state == null) return
        Fonts.ensureCreated()
        val px = whitePixel()
        val font = Fonts.button
        val pad = Fonts.px(10f)
        val gap = Fonts.px(8f)

        if (state.status != ExerciseStatus.IN_PROGRESS) {
            return
        }

        // Top bar, clear of the board menu button at the top-right corner.
        // Hints use the table's own floating HINT button (and the H key), not a
        // duplicate control here.
        val barH = Fonts.px(46f)
        val newDealLabel = if (state.generating) {
            L10n.get("practice.generating")
        } else {
            L10n.get("practice.new_deal")
        }
        // Each button takes the width its caption needs (plus the rim and a
        // little air, mirroring drawButton's inset). New Deal budgets for
        // both of its labels so starting a generation does not widen the bar.
        val btnPad = OverlayChrome.buttonRimPx() + Fonts.px(6f)
        fun buttonWidth(label: String): Float = Fonts.textWidth(font, label) + btnPad * 2f
        val newDealW = maxOf(
            buttonWidth(newDealLabel),
            buttonWidth(L10n.get("practice.new_deal")),
            buttonWidth(L10n.get("practice.generating")),
        )
        val buttons = listOf(
            Triple(HitKind.NewDeal, newDealLabel, newDealW),
            Triple(HitKind.Patterns, L10n.get("practice.change_patterns"), buttonWidth(L10n.get("practice.change_patterns"))),
        )
        val btnH = Fonts.px(32f)
        val buttonsW = buttons.sumOf { it.third.toDouble() }.toFloat() + gap * (buttons.size - 1)

        // The text column is sized to the widest line it must draw — targets
        // and difficulty are fixed for the deal, and the counters are budgeted
        // at 3 digits so the bar does not grow as the counts climb. The old
        // fixed 380px text budget left that column mostly empty on short
        // target labels. screenW cap still wins on narrow screens, where
        // FittedLabel shrinks the text to the slot it is given.
        val difficultyLabel = state.difficulty.label(withRange = true)
        val targets = PatternCatalog.ALL.filter { it in state.goals.patterns }.joinToString(" · ") { id ->
            state.goals.targetName(id, short = true)
        }
        val counters = L10n.format("practice.counters", state.moves, state.errors)
        val desiredTextW = maxOf(
            Fonts.textWidth(font, targets),
            Fonts.textWidth(font, difficultyLabel),
            Fonts.textWidth(font, L10n.format("practice.counters", 999, 999)),
        )
        val barW = min(screenW - Fonts.px(150f), desiredTextW + buttonsW + gap + pad * 2f)
            .coerceAtLeast(buttonsW + pad * 2f)
        val restLeft = ((screenW - barW) * 0.5f).coerceAtLeast(pad)
        val restBottom = screenH - SafeArea.current().top - Fonts.px(8f) - barH
        val parkBounds = Rect(0f, 0f, screenW, screenH - SafeArea.current().top)
        val placement = ParkGeometry.place(restLeft, restBottom, barW, barH, park.parkX, park.parkY, parkBounds)
        park.setGeometry(restLeft, restBottom, barW, barH, parkBounds)
        park.setPark(placement.parkX, placement.parkY)
        val barLeft = placement.left
        val barBottom = placement.bottom
        barRect = Rect(barLeft, barBottom, barW, barH)
        OverlayChrome.drawPanel(batch, px, barLeft, barBottom, barW, barH, AppPalette.panel)
        gestureRects += Rect(barLeft, barBottom, barW, barH)

        // Happy-path indicator: a 3px accent strip on the panel's inner-left
        // edge (zero extra width). Green = a known winning line is active,
        // pulsing gold = a recovery rollout is searching, dim = off the known
        // path (not an error — red stays reserved for actual errors below).
        val stripInset = OverlayChrome.borderPx()
        val stripColor = when (state.happyPath) {
            HappyPathState.Known -> AppPalette.success
            HappyPathState.Searching -> {
                val phase = (nowMs % 1600L) / 1600f
                val alpha = 0.55f + 0.35f * sin(phase * 2f * PI.toFloat())
                AppPalette.tint(AppPalette.accent, alpha)
            }
            HappyPathState.OffPath -> AppPalette.rimInert
        }
        batch.setColor(stripColor)
        batch.draw(
            px, barLeft + stripInset, barBottom + stripInset,
            Fonts.px(3f), barH - stripInset * 2f,
        )
        batch.setColor(Color.WHITE)

        // No mode status: whether a hint is on offer is already shown by the
        // table's floating HINT button appearing and disappearing.
        val textW = (barW - buttonsW - pad * 2f - gap).coerceAtLeast(Fonts.px(60f))
        FittedLabel.draw(
            batch, font, targets, barLeft + pad, barBottom + barH * 0.5f + Fonts.px(9f), textW,
            AppPalette.ink,
        )
        FittedLabel.draw(
            batch, font, difficultyLabel, barLeft + pad,
            barBottom + barH * 0.5f - Fonts.px(11f), textW, AppPalette.inkMuted,
        )

        var btnLeft = barLeft + barW - pad - buttonsW
        val btnBottom = barBottom + (barH - btnH) * 0.5f
        for ((kind, label, btnW) in buttons) {
            val enabled = when (kind) {
                HitKind.Hint -> state.hintAvailable
                HitKind.NewDeal -> !state.generating
                else -> true
            }
            val hovered = enabled && pointerWorldX in btnLeft..btnLeft + btnW &&
                pointerWorldY in btnBottom..btnBottom + btnH
            OverlayChrome.drawButton(
                batch, px, font, label, btnLeft, btnBottom, btnW, btnH,
                if (enabled) OverlayChrome.actionFill(hovered = hovered) else OverlayChrome.inertFill(),
                OverlayChrome.actionRim(),
                if (enabled) AppPalette.ink else OverlayChrome.inertInk(),
            )
            hits += Hit(kind, btnLeft, btnBottom, btnW, btnH)
            btnLeft += btnW + gap
        }

        // Counters strip under the bar's text side.
        FittedLabel.draw(
            batch, font, counters, barLeft + pad, barBottom - Fonts.px(14f), textW, AppPalette.inkMuted,
        )

        // Inline warning while an error is live; New Deal in the bar starts over.
        val errorKind = state.lastErrorKind
        if (errorKind != null) {
            val warnH = Fonts.px(28f)
            val warnBottom = barBottom - Fonts.px(24f) - warnH
            OverlayChrome.drawPanel(
                batch, px, barLeft, warnBottom, barW, warnH,
                AppPalette.tint(AppPalette.danger, 0.35f), AppPalette.danger,
            )
            gestureRects += Rect(barLeft, warnBottom, barW, warnH)
            val message = L10n.get("practice.error.${errorKind.name.lowercase()}")
            FittedLabel.draw(
                batch, font, message,
                barLeft + pad, warnBottom + warnH * 0.5f, barW - pad * 2f, Color.WHITE,
                align = FittedLabel.Align.Center,
            )
        }

        // A failed New Deal must be visible here: the setup card is not open,
        // so this strip is the only place its error can surface.
        val generationError = state.generationError
        if (generationError != null) {
            val stripH = Fonts.px(28f)
            val stripBottom = barBottom - Fonts.px(24f) - stripH -
                if (errorKind != null) stripH + gap else 0f
            OverlayChrome.drawPanel(
                batch, px, barLeft, stripBottom, barW, stripH,
                AppPalette.tint(AppPalette.danger, 0.35f), AppPalette.danger,
            )
            gestureRects += Rect(barLeft, stripBottom, barW, stripH)
            FittedLabel.draw(
                batch, font, generationError,
                barLeft + pad, stripBottom + stripH * 0.5f, barW - pad * 2f, Color.WHITE,
                align = FittedLabel.Align.Center,
            )
        }
    }
}
