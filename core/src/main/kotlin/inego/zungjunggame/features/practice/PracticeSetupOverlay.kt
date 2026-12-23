package inego.zungjunggame.features.practice

import com.badlogic.gdx.graphics.Camera
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.practice.ComboValidation
import inego.zungjunggame.practice.PatternCatalog
import inego.zungjunggame.render.assets.WhitePixel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.ui.AppPalette
import inego.zungjunggame.render.ui.CloseButton
import inego.zungjunggame.render.ui.FittedLabel
import inego.zungjunggame.render.ui.OverlayBodyScroll
import inego.zungjunggame.render.ui.OverlayChrome
import inego.zungjunggame.render.ui.UiPlate
import inego.zungjunggame.ui.GestureSurface
import inego.zungjunggame.ui.Rect
import kotlin.math.max
import kotlin.math.min

/** One frame of generation status for the setup card, supplied by the host. */
data class PracticeGenerationUiState(
    val generating: Boolean = false,
    val unavailableReason: String? = null,
    val error: String? = null,
)

/** What a completed press on the practice setup card resolved. */
data class PracticeSetupVerdict(
    val selectedId: String? = null,
    val draft: PracticeSetupState? = null,
    val dragScrollOffset: Float? = null,
    val settledScrollOffset: Float? = null,
)

/** GL-free snapshot of the setup card's panel for the last laid-out frame. */
data class PracticeSetupGeometry(val panel: Rect?)

/**
 * Pattern Practice setup card (Task 3.2): the selected combo strip with
 * live [PatternCatalog.validateCombo] status, the
 * scrollable 38-pattern catalog grouped by series (incompatible patterns
 * dimmed via the same validation), a difficulty selector, a standalone
 * Fast bots checkbox, and the Start/Cancel footer.
 *
 * Controlled like the New Game setup card: [render] is handed the draft,
 * the body offset, and the generation state every frame; a release
 * reports the edited draft or a terminal control. Pattern names come
 * from the existing `pattern-*` L10n keys.
 *
 * Scrolling is not this card's to re-implement: [OverlayBodyScroll] owns
 * the catalog viewport's fit, wheel ease, drag/fling, scrollbar thumb and
 * track, clipping, and bar painting. This overlay supplies only the
 * pinned chrome around the viewport and how to paint a catalog row; the
 * component forwards gestures and emits the offsets the body resolves.
 */
class PracticeSetupOverlay : GestureSurface<PracticeSetupVerdict>, com.badlogic.gdx.utils.Disposable {

    override fun dispose() = Unit

    companion object {
        const val SELECT_START = "practice.start"
        const val SELECT_CANCEL = "practice.cancel"

        private val SERIES_ORDER = listOf("1", "2", "3", "4", "5", "6", "7", "8", "10")
    }

    private enum class HitKind { Close, RemovePattern, Difficulty, FastBotsToggle, Pattern, Start, Cancel }

    private data class Hit(
        val kind: HitKind,
        val left: Float,
        val bottom: Float,
        val w: Float,
        val h: Float,
        val patternId: String? = null,
        val difficulty: PracticeDifficultyChoice? = null,
    ) {
        fun contains(x: Float, y: Float): Boolean =
            x >= left && x <= left + w && y >= bottom && y <= bottom + h
    }

    private enum class PressTarget { None, Body, Chrome, Close }

    private val closeButton = CloseButton()
    private val body = OverlayBodyScroll()
    private val hits = ArrayList<Hit>(64)

    private var currentDraft: PracticeSetupState = PracticeSetupState()
    private var generation = PracticeGenerationUiState()
    private var startEnabled: Boolean = false
    private var blockedReason: String? = null
    private var lastDraftPatterns: List<String> = emptyList()

    private var panelLeft = 0f
    private var panelBottom = 0f
    private var panelW = 0f
    private var panelH = 0f

    private var pressTarget: PressTarget = PressTarget.None

    private fun whitePixel(): Texture = WhitePixel.get()

    private fun seriesOf(patternId: String): String =
        patternId.removePrefix("pattern-").substringBefore(".")

    private fun patternName(patternId: String): String =
        if (patternId == PatternIds.VALUE_HONOR_SETS) {
            L10n.getOrNull("reference.page.$patternId.title") ?: L10n.get(patternId)
        } else {
            L10n.get(patternId)
        }

    fun measureGeometry(): PracticeSetupGeometry {
        val panel = if (panelW > 0f && panelH > 0f) Rect(panelLeft, panelBottom, panelW, panelH) else null
        return PracticeSetupGeometry(panel)
    }

    override fun scrollOffset(): Float = body.scrollY

    override fun scrollCoasting(): Boolean = body.isCoasting

    /** Advance the catalog's wheel ease / fling; [deltaSec] comes from the host's frame. */
    fun advance(deltaSec: Float): Float = body.advance(deltaSec)

    override fun onScroll(amountY: Float, x: Float, y: Float): Boolean {
        if (panelW <= 0f) return false
        // Arms the body's wheel ease; [advance] moves the offset and the
        // component emits each step, exactly like every other scrolling card.
        body.wheel(amountY)
        return true
    }

    override fun onPointerDown(x: Float, y: Float): Boolean {
        body.cancel()
        pressTarget = PressTarget.None
        if (panelW <= 0f || x < panelLeft || x > panelLeft + panelW ||
            y < panelBottom || y > panelBottom + panelH
        ) {
            return false
        }
        if (hitAt(x, y)?.kind == HitKind.Close) {
            pressTarget = PressTarget.Close
            return true
        }
        // The catalog viewport — scrollbar strip included: a thumb/track
        // press is the body's to resolve, not a row tap's.
        if (body.contains(x, y) && body.beginPointer(x, y)) {
            pressTarget = PressTarget.Body
            return true
        }
        pressTarget = PressTarget.Chrome
        return true
    }

    override fun onPointerDrag(x: Float, y: Float): PracticeSetupVerdict? {
        if (pressTarget != PressTarget.Body) return null
        return PracticeSetupVerdict(dragScrollOffset = body.dragTo(y))
    }

    override fun onPointerUp(x: Float, y: Float): PracticeSetupVerdict {
        val target = pressTarget
        pressTarget = PressTarget.None
        return when (target) {
            PressTarget.Body -> {
                val wasDrag = body.endPointer()
                val hit = if (!wasDrag && !x.isNaN() && !y.isNaN() && body.hitsContent(x, y)) {
                    hitAt(x, y, patternOnly = true)
                } else {
                    null
                }
                if (wasDrag) {
                    PracticeSetupVerdict(settledScrollOffset = body.scrollY)
                } else {
                    hit?.let { resolve(it) } ?: PracticeSetupVerdict()
                }
            }
            PressTarget.Close -> {
                body.cancel()
                val close = !x.isNaN() && !y.isNaN() && hitAt(x, y)?.kind == HitKind.Close
                if (close) PracticeSetupVerdict(selectedId = SELECT_CANCEL) else PracticeSetupVerdict()
            }
            PressTarget.Chrome -> {
                body.cancel()
                if (x.isNaN() || y.isNaN()) {
                    PracticeSetupVerdict()
                } else {
                    // Pinned chrome only: a catalog row clipped at the
                    // viewport edge must not answer a press that began
                    // outside the body.
                    hitAt(x, y, patternOnly = false)?.let { resolve(it) } ?: PracticeSetupVerdict()
                }
            }
            PressTarget.None -> PracticeSetupVerdict()
        }
    }

    override fun cancelGesture() {
        pressTarget = PressTarget.None
        body.cancel()
    }

    private fun hitAt(x: Float, y: Float, patternOnly: Boolean = false): Hit? {
        for (i in hits.lastIndex downTo 0) {
            val hit = hits[i]
            val isPattern = hit.kind == HitKind.Pattern
            if (patternOnly && !isPattern) continue
            if (!patternOnly && isPattern) continue
            if (hit.contains(x, y)) return hit
        }
        return null
    }

    private fun resolve(hit: Hit): PracticeSetupVerdict {
        val draft = currentDraft
        return when (hit.kind) {
            HitKind.Close, HitKind.Cancel -> PracticeSetupVerdict(selectedId = SELECT_CANCEL)
            HitKind.Start ->
                if (startEnabled) PracticeSetupVerdict(selectedId = SELECT_START) else PracticeSetupVerdict()
            HitKind.RemovePattern -> PracticeSetupVerdict(
                draft = draft.copy(patterns = draft.patterns.filter { it != hit.patternId }),
            )
            HitKind.Difficulty -> PracticeSetupVerdict(draft = draft.copy(difficulty = hit.difficulty!!))
            HitKind.FastBotsToggle -> PracticeSetupVerdict(draft = draft.copy(fastBots = !draft.fastBots))
            HitKind.Pattern -> {
                val id = hit.patternId ?: return PracticeSetupVerdict()
                if (id in draft.patterns) {
                    PracticeSetupVerdict(draft = draft.copy(patterns = draft.patterns - id))
                } else {
                    when (val validation = PatternCatalog.validateCombo(draft.patterns.toSet() + id)) {
                        ComboValidation.Valid -> PracticeSetupVerdict(
                            draft = draft.copy(patterns = draft.patterns + id),
                        )
                        is ComboValidation.Invalid -> {
                            blockedReason = validation.reason
                            PracticeSetupVerdict()
                        }
                    }
                }
            }
        }
    }

    fun render(
        batch: SpriteBatch,
        camera: Camera,
        screenW: Float,
        screenH: Float,
        scrollYIn: Float,
        draft: PracticeSetupState,
        generation: PracticeGenerationUiState,
        pointerWorldX: Float = Float.NaN,
        pointerWorldY: Float = Float.NaN,
    ) {
        currentDraft = draft
        this.generation = generation
        if (draft.patterns != lastDraftPatterns) {
            blockedReason = null
            lastDraftPatterns = draft.patterns
        }
        val validation = PatternCatalog.validateCombo(draft.patterns.toSet())
        startEnabled = draft.patterns.isNotEmpty() && validation is ComboValidation.Valid &&
            !generation.generating && generation.unavailableReason == null

        Fonts.ensureCreated()
        hits.clear()
        val px = whitePixel()
        val pad = Fonts.px(18f)
        panelW = min(screenW * 0.94f, Fonts.px(620f)).coerceAtLeast(1f)
        panelH = min(screenH * 0.94f, Fonts.px(800f)).coerceAtLeast(1f)
        panelLeft = (screenW - panelW) * 0.5f
        panelBottom = (screenH - panelH) * 0.5f
        val panelTop = panelBottom + panelH
        val contentLeft = panelLeft + pad
        val contentW = panelW - pad * 2f

        batch.setColor(AppPalette.scrim)
        batch.draw(px, 0f, 0f, screenW, screenH)
        batch.setColor(Color.WHITE)

        OverlayChrome.drawPanel(batch, px, panelLeft, panelBottom, panelW, panelH, AppPalette.panel)

        var top = panelTop - pad
        // Title + close.
        val titleH = Fonts.px(36f)
        top -= titleH
        FittedLabel.draw(
            batch, Fonts.labelActive, L10n.get("practice.title"), contentLeft,
            top + titleH * 0.5f, contentW - Fonts.px(44f), Color.WHITE, align = FittedLabel.Align.Center,
        )
        val closeSide = CloseButton.defaultSide()
        closeButton.layoutAt(panelLeft + panelW - pad - closeSide, top + (titleH - closeSide) * 0.5f, closeSide)
        closeButton.render(batch, px, pointerWorldX, pointerWorldY, enabled = true)
        hits += Hit(HitKind.Close, panelLeft + panelW - pad - closeSide, top, closeSide + pad, titleH)
        top -= Fonts.px(6f)

        val sectionFont = Fonts.button
        val rowFont = Fonts.button

        // Selected combo strip.
        fun sectionLabel(key: String) {
            top -= Fonts.px(24f)
            FittedLabel.draw(
                batch, sectionFont, L10n.get(key), contentLeft, top + Fonts.px(12f), contentW,
                AppPalette.inkMuted,
            )
            top -= Fonts.px(4f)
        }

        sectionLabel("practice.selected")
        // Fixed-height chip strip: the card's geometry is stable while it is
        // open, so selecting/deselecting patterns (or the status line below
        // appearing with the first selection) must never move the sections
        // underneath. Chips flow left-to-right across three reserved rows;
        // anything beyond that is summarized as "+N more" — every selected
        // pattern stays visible and removable in the catalog.
        val chipRowH = Fonts.px(28f)
        val chipRowGap = Fonts.px(4f)
        val chipRows = 3
        val stripTop = top
        if (draft.patterns.isEmpty()) {
            FittedLabel.draw(
                batch, rowFont, L10n.get("practice.pick_hint"), contentLeft,
                stripTop - chipRowH * 0.5f, contentW, AppPalette.inkMuted,
            )
        } else {
            var chipLeft = contentLeft
            var row = 0
            var index = 0
            while (index < draft.patterns.size) {
                val patternId = draft.patterns[index]
                val chipText = patternName(patternId)
                val chipW = (Fonts.textWidth(rowFont, chipText) + Fonts.px(52f)).coerceAtMost(contentW)
                if (chipLeft > contentLeft && chipLeft + chipW > contentLeft + contentW) {
                    if (row >= chipRows - 1) {
                        // No reserved row left: summarize the rest inline on
                        // the last row, after the last drawn chip.
                        val chipBottom = stripTop - chipRowH * (row + 1) - chipRowGap * row
                        FittedLabel.draw(
                            batch, rowFont, L10n.format("practice.more", draft.patterns.size - index),
                            chipLeft, chipBottom + chipRowH * 0.5f,
                            (contentLeft + contentW - chipLeft).coerceAtLeast(1f),
                            AppPalette.inkMuted,
                        )
                        break
                    }
                    row++
                    chipLeft = contentLeft
                }
                val chipBottom = stripTop - chipRowH * (row + 1) - chipRowGap * row
                OverlayChrome.drawButton(
                    batch, px, rowFont, "$chipText  ×", chipLeft, chipBottom, chipW, chipRowH,
                    OverlayChrome.rowFill(hovered = false, selected = true),
                    OverlayChrome.rowRim(selected = true), Color.WHITE,
                )
                hits += Hit(
                    HitKind.RemovePattern, chipLeft, chipBottom, chipW, chipRowH, patternId = patternId,
                )
                chipLeft += chipW + Fonts.px(8f)
                index++
            }
        }
        top = stripTop - chipRowH * chipRows - chipRowGap * (chipRows - 1)
        // Status line: blocked reason, catalog validation, generation error, notice.
        val statusText = blockedReason
            ?: generation.error
            ?: generation.unavailableReason
            ?: when (val v = validation) {
                ComboValidation.Valid ->
                    if (draft.patterns.isEmpty()) null else L10n.get("practice.combo_valid")
                is ComboValidation.Invalid ->
                    if (draft.patterns.isEmpty()) null else v.reason
            }
        // The status band's height is reserved whether or not a message is
        // showing: appearing/disappearing text must never push the
        // selectors and catalog viewport up and down under the player's eye.
        top -= Fonts.px(22f)
        if (statusText != null) {
            val ink = when {
                blockedReason != null || generation.error != null -> AppPalette.danger
                generation.unavailableReason != null -> AppPalette.inkMuted
                validation is ComboValidation.Invalid -> AppPalette.danger
                else -> AppPalette.success
            }
            FittedLabel.draw(
                batch, rowFont, statusText, contentLeft, top + Fonts.px(11f), contentW, ink,
            )
        }
        top -= Fonts.px(2f)

        val gap = Fonts.px(8f)

        // Difficulty row.
        sectionLabel("practice.difficulty")
        val diffH = Fonts.px(36f)
        top -= diffH
        val diffW = (contentW - gap * 3f) / 4f
        PracticeDifficultyChoice.entries.forEachIndexed { index, choice ->
            val left = contentLeft + index * (diffW + gap)
            val selected = draft.difficulty == choice
            OverlayChrome.drawButton(
                batch, px, rowFont, L10n.get("practice.difficulty.${choice.name.lowercase()}"),
                left, top, diffW, diffH,
                OverlayChrome.rowFill(hovered = false, selected = selected),
                OverlayChrome.rowRim(selected = selected),
                if (selected) Color.WHITE else AppPalette.ink,
            )
            hits += Hit(HitKind.Difficulty, left, top, diffW, diffH, difficulty = choice)
        }
        top -= gap

        // Fast bots: a clean standalone checkbox, like New Game Setup's.
        // Opponents are always guided-with-fallback, so there is no mode row.
        val rowH = Fonts.px(36f)
        top -= rowH
        val fastBotsLabel = L10n.get("setup.fast_bots")
        val checkBoxSide = Fonts.px(20f)
        val fastBotsW = (checkBoxSide + Fonts.px(8f) + Fonts.textWidth(rowFont, fastBotsLabel) + Fonts.px(8f))
            .coerceAtMost(contentW)
        val fbLeft = contentLeft
        val fbHovered = pointerWorldX in fbLeft..fbLeft + fastBotsW && pointerWorldY in top..top + rowH
        if (fbHovered) {
            batch.setColor(AppPalette.plateRaised)
            batch.draw(px, fbLeft, top, fastBotsW, rowH)
            batch.setColor(Color.WHITE)
        }
        val boxLeft = fbLeft + Fonts.px(4f)
        val boxBottom = top + (rowH - checkBoxSide) * 0.5f
        val outline = max(1.5f, Fonts.px(2f))
        UiPlate.drawFrame(
            batch, px, boxLeft, boxBottom, checkBoxSide, checkBoxSide,
            0.90f, 0.88f, 0.78f, 0.95f, outline,
        )
        if (draft.fastBots) {
            val inset = Fonts.px(4.5f)
            batch.setColor(AppPalette.success)
            batch.draw(
                px,
                boxLeft + inset,
                boxBottom + inset,
                checkBoxSide - inset * 2f,
                checkBoxSide - inset * 2f,
            )
            batch.setColor(Color.WHITE)
        }
        FittedLabel.draw(
            batch, rowFont, fastBotsLabel,
            boxLeft + checkBoxSide + Fonts.px(8f), top + rowH * 0.5f,
            (fastBotsW - checkBoxSide - Fonts.px(12f)).coerceAtLeast(1f),
            if (fbHovered) AppPalette.inkStrong else AppPalette.ink,
        )
        hits += Hit(HitKind.FastBotsToggle, fbLeft, top, fastBotsW, rowH)
        top -= gap

        // Catalog.
        sectionLabel("practice.catalog")
        val footerH = Fonts.px(52f)
        val footerTop = panelBottom + pad + footerH
        val viewportTop = top
        val viewportH = (viewportTop - footerTop - Fonts.px(8f)).coerceAtLeast(Fonts.px(60f))
        val viewportBottom = viewportTop - viewportH

        val headerH = Fonts.px(24f)
        val catalogRowH = Fonts.px(32f)
        var contentHeight = 0f
        val rowSeries = ArrayList<Pair<String?, String?>>()
        for (series in SERIES_ORDER) {
            rowSeries += series to null
            contentHeight += headerH
            for (patternId in PatternCatalog.ALL.filter { seriesOf(it) == series }) {
                rowSeries += null to patternId
                contentHeight += catalogRowH + Fonts.px(3f)
            }
        }
        // The shared body installs this frame's viewport and the owner's
        // offset; [OverlayBodyScroll.drawBody] then owns the clip and
        // paints the scrollbar over the gutter it reserves, so the row
        // width is what is left once the bar is paid for.
        body.layout(contentLeft, viewportBottom, contentW, viewportH, contentHeight, scrollYIn)
        val rowW = (contentW - body.gutter).coerceAtLeast(1f)
        val hoverX = body.hoverX(pointerWorldX)
        val hoverY = body.hoverY(pointerWorldY)
        body.drawBody(batch, camera, px, pointerWorldX, pointerWorldY) {
            var contentTop = body.contentTop
            for ((series, patternId) in rowSeries) {
                if (patternId == null) {
                    val bottom = contentTop - headerH
                    if (bottom + headerH >= viewportBottom && bottom <= viewportTop) {
                        FittedLabel.draw(
                            batch, rowFont, L10n.get("practice.series.$series"), contentLeft,
                            bottom + headerH * 0.5f, rowW, AppPalette.inkMuted,
                        )
                    }
                    contentTop = bottom
                } else {
                    val bottom = contentTop - catalogRowH
                    val id = patternId
                    val selected = id in draft.patterns
                    val compatible = selected ||
                        PatternCatalog.validateCombo(draft.patterns.toSet() + id) is ComboValidation.Valid
                    if (bottom + catalogRowH >= viewportBottom && bottom <= viewportTop) {
                        val hovered = hoverX in contentLeft..contentLeft + rowW &&
                            hoverY in bottom..bottom + catalogRowH
                        OverlayChrome.drawButton(
                            batch, px, rowFont, "", contentLeft, bottom, rowW, catalogRowH,
                            if (compatible) {
                                OverlayChrome.rowFill(hovered = hovered, selected = selected)
                            } else {
                                OverlayChrome.inertFill()
                            },
                            if (compatible) OverlayChrome.rowRim(selected = selected) else OverlayChrome.inertRim(),
                            Color.WHITE,
                        )
                        val nameInk = if (compatible) AppPalette.ink else OverlayChrome.inertInk()
                        FittedLabel.draw(
                            batch, rowFont, patternName(id), contentLeft + Fonts.px(10f),
                            bottom + catalogRowH * 0.5f, rowW - Fonts.px(110f), nameInk,
                        )
                        val points = PatternCatalog.BASE_POINTS[id] ?: 0
                        FittedLabel.draw(
                            batch, rowFont, L10n.format("practice.points", points),
                            contentLeft + rowW - Fonts.px(100f), bottom + catalogRowH * 0.5f,
                            Fonts.px(90f), nameInk, align = FittedLabel.Align.Right,
                        )
                    }
                    hits += Hit(HitKind.Pattern, contentLeft, bottom, rowW, catalogRowH, patternId = id)
                    contentTop = bottom - Fonts.px(3f)
                }
            }
        }

        // Footer: Start/Cancel, or Generating…/Cancel while a generation runs.
        val startLabel = if (generation.generating) {
            L10n.get("practice.generating")
        } else {
            L10n.get("practice.start")
        }
        val cancelLabel = L10n.get("practice.cancel")
        val btnH = footerH - Fonts.px(8f)
        val btnW = Fonts.px(150f)
        val pairW = btnW * 2f + gap
        val pairLeft = contentLeft + (contentW - pairW) * 0.5f
        val btnBottom = panelBottom + pad + Fonts.px(4f)
        val startFill = if (startEnabled) {
            OverlayChrome.actionFill(
                hovered = pointerWorldX in pairLeft..pairLeft + btnW &&
                    pointerWorldY in btnBottom..btnBottom + btnH,
                primary = true,
            )
        } else {
            OverlayChrome.inertFill()
        }
        OverlayChrome.drawButton(
            batch, px, rowFont, startLabel, pairLeft, btnBottom, btnW, btnH,
            startFill, OverlayChrome.actionRim(),
            if (startEnabled) Color.WHITE else OverlayChrome.inertInk(),
        )
        hits += Hit(HitKind.Start, pairLeft, btnBottom, btnW, btnH)
        OverlayChrome.drawButton(
            batch, px, rowFont, cancelLabel, pairLeft + btnW + gap, btnBottom, btnW, btnH,
            OverlayChrome.actionFill(
                hovered = pointerWorldX in pairLeft + btnW + gap..pairLeft + btnW * 2f + gap &&
                    pointerWorldY in btnBottom..btnBottom + btnH,
            ),
            OverlayChrome.actionRim(), AppPalette.ink,
        )
        hits += Hit(HitKind.Cancel, pairLeft + btnW + gap, btnBottom, btnW, btnH)
    }
}
