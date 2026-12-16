package inego.zungjunggame.features.local

import com.badlogic.gdx.graphics.Camera
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.GlyphLayout
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.utils.Align
import com.badlogic.gdx.utils.Disposable
import inego.zungjunggame.engine.BotLevel
import inego.zungjunggame.engine.GameConfig
import inego.zungjunggame.engine.HintMode
import inego.zungjunggame.engine.LocalGameConfig
import inego.zungjunggame.engine.LocalModelId
import inego.zungjunggame.engine.neuralModels
import inego.zungjunggame.engines.nn.BundledModel
import inego.zungjunggame.engines.nn.NnLoad
import inego.zungjunggame.engines.nn.NnLoadSummary
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.input.InputProfile
import inego.zungjunggame.render.assets.WhitePixel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.ui.InfoButton
import inego.zungjunggame.render.ui.ModelDropdown
import inego.zungjunggame.render.ui.OverlayChrome
import inego.zungjunggame.render.ui.OverlayForm
import inego.zungjunggame.render.ui.UiIcons
import inego.zungjunggame.render.ui.UiPlate
import inego.zungjunggame.ui.GestureSurface
import inego.zungjunggame.ui.Rect
import kotlin.math.max
import kotlin.math.min
import inego.zungjunggame.render.ui.AppPalette
import inego.zungjunggame.render.ui.FittedLabel

/** One rounds radio option and the value it selects (`null` = unlimited). */
data class NewGameSetupRoundGeometry(val rect: Rect, val roundsValue: Int?)

/** One bot-level radio option and the level it selects. */
data class NewGameSetupBotGeometry(val rect: Rect, val level: BotLevel)

/** One hint-mode radio option and the mode it selects. */
data class NewGameSetupHintGeometry(val rect: Rect, val mode: HintMode)

/** GL-free snapshot of the setup card's controls for the last laid-out frame. */
data class NewGameSetupGeometry(
    val panel: Rect?,
    val rounds: List<NewGameSetupRoundGeometry>,
    val bots: List<NewGameSetupBotGeometry>,
    val hints: List<NewGameSetupHintGeometry> = emptyList(),
    val chickenToggle: Rect?,
    val chickenInfo: Rect?,
    val fastBotsToggle: Rect? = null,
    val start: Rect?,
    val cancel: Rect?,
)

/**
 * What a completed press on the setup card resolved.
 *
 * The overlay is a controlled view: the draft it draws arrives through render
 * each frame and it keeps no copy. A control that edits the draft reports the new
 * [draft]; a control that resolves a feature action reports its [selectedId]; a
 * body drag reports the offset it moved to or settled at.
 */
data class NewGameSetupVerdict(
    /** Stable id of the control the release selected, in the overlay's vocabulary. */
    val selectedId: String? = null,
    /** The draft after an edit (rounds radio, bot radio, chicken checkbox); null otherwise. */
    val draft: LocalGameConfig? = null,
    /** Where a body drag is right now, reported from the drag steps. */
    val dragScrollOffset: Float? = null,
    /** Where a body drag settled, when the release ended a scroll. */
    val settledScrollOffset: Float? = null,
)

/**
 * Modal New Game setup: rounds as a **vertical radio list**
 * (1 / 2 / 4 / Unlimited), separate scrollable bot and hint pickers, and a checkbox for chicken hands
 * with a rimless [InfoButton] deep-link to Reference. Each picker row carries the
 * engine's strength after its name when one is known, in the strength ink.
 *
 * Desktop also accepts Enter to Start and Esc to Cancel (handled in
 * [inego.zungjunggame.Main]).
 *
 * Visual language matches [inego.zungjunggame.features.confirm.ConfirmOverlay] / [inego.zungjunggame.features.menu.GameMenuOverlay] (dim backdrop,
 * dark card, ivory rim). The card is laid out by [inego.zungjunggame.render.ui.OverlayForm]:
 * it hugs its content, puts Rounds beside the Bots and Hints pickers when the window is wide
 * and short (Android landscape), keeps Start / Cancel centred at the card's
 * bottom, and scrolls only as a last resort.
 *
 * The card is controlled: [render] is handed the draft and the body offset every
 * frame, and a release reports what it resolved ([NewGameSetupVerdict]). The
 * overlay keeps only the frame it last painted.
 */
class NewGameSetupOverlay(
    /**
     * The finite round counts the radio offers (`null` = Unlimited), top to bottom.
     * The local setup offers 1 / 2 / 4 / Unlimited; the duplicate setup offers
     * exactly the two ranked axes, 1 and 2.
     */
    private val roundOptions: List<Int?> = DEFAULT_ROUND_OPTIONS,
    /** The built-in bot options in display order. */
    botOptions: List<BotLevel> = DEFAULT_BOT_OPTIONS,
    /** The built-in hint options in display order. */
    hintOptions: List<HintMode> = DEFAULT_HINT_OPTIONS,
    /** The card title's bundle key; the local and duplicate setups differ. */
    private val titleKey: String = "setup.title",
    /** The bundled neural models on offer, by id. */
    private val models: Map<LocalModelId, BundledModel> = emptyMap(),
) : Disposable, GestureSurface<NewGameSetupVerdict> {
    private val botOptions = botOptions + models.keys.map { BotLevel.Neural(it) }
    private val hintOptions = hintOptionsWithModels(hintOptions, models.keys)
    private val dropdown = ModelDropdown()
    private var openPicker: Picker? = null
    private var pickerAnchor: Rect? = null

    private enum class Picker { Bots, Hints }

    fun closeModelPicker() {
        openPicker = null
        dropdown.reset()
    }
    private val glyphLayout = GlyphLayout()
    private val chickenInfo = InfoButton()
    private val form = OverlayForm()
    private val body = form.body

    private fun whitePixel(): Texture = WhitePixel.get()

    /** The draft [render] was handed this frame; the owner's value. */
    private var draft: LocalGameConfig = LocalGameConfig()

    private var panelLeft = 0f
    private var panelBottom = 0f
    private var panelW = 0f
    private var panelH = 0f

    private val hits = ArrayList<Hit>(12)
    private var chickenInfoRect: Rect? = null
    private var pressTarget: PressTarget = PressTarget.None

    /**
     * Whether the last painted frame may start. False while a selected neural
     * policy is still downloading or starting, and false when one cannot run at
     * all; the Start button paints disabled and neither it nor Enter (through
     * the host gate) opens the game.
     */
    private var startEnabled = true

    private enum class PressTarget { None, Body, Control, Chrome, Dropdown }

    private enum class HitKind {
        /** Finite round count stored in [Hit.roundsValue], or unlimited when null. */
        RoundsChoice,
        BotPicker,
        HintPicker,
        /** Bot level stored in [Hit.botLevel]. */
        BotChoice,
        /** Hint mode stored in [Hit.hintMode]. */
        HintChoice,
        ChickenToggle,
        FastBotsToggle,
        Start,
        Cancel,
    }

    private data class Hit(
        val kind: HitKind,
        val left: Float,
        val bottom: Float,
        val w: Float,
        val h: Float,
        /** For [HitKind.RoundsChoice]: the rounds value to apply (`null` = unlimited). */
        val roundsValue: Int? = null,
        /** For [HitKind.BotChoice]: the level to apply. */
        val botLevel: BotLevel? = null,
        /** For [HitKind.HintChoice]: the hint mode to apply. */
        val hintMode: HintMode? = null,
    ) {
        fun contains(px: Float, py: Float): Boolean =
            px >= left && px <= left + w && py >= bottom && py <= bottom + h
    }

    /** One painted radio row, before it becomes a [Hit]. */
    private data class RadioRow(
        val label: String,
        val selected: Boolean,
        val kind: HitKind,
        val roundsValue: Int? = null,
        val botLevel: BotLevel? = null,
        val hintMode: HintMode? = null,
    )

    private sealed interface PointerResult {
        /** Start pressed — the draft is the owner's stored value. */
        data object Start : PointerResult
        /** Cancel pressed or outside-panel dismiss when cancel is allowed. */
        data object Cancel : PointerResult
        /** Info next to chicken hands — open Reference on the chicken-hand page. */
        data object ChickenHandInfo : PointerResult
        /** A rounds/bot/chicken edit produced a new draft; no feature action. */
        data class Draft(val value: LocalGameConfig) : PointerResult
    }

    /**
     * What the pinned line above the actions says this frame. It is null when
     * every selected policy is ready, and the card keeps its natural height.
     */
    private sealed interface NeuralNotice {
        /** At least one selected policy is still busy; [percent] is null when unknown. */
        data class Loading(val percent: Int?) : NeuralNotice

        /** A selected policy cannot run here; another choice is required. */
        data object Blocked : NeuralNotice
    }

    /**
     * Pixels the body is scrolled down (0 = top); the offset the bridge reads after
     * a consumed wheel.
     */
    override fun scrollOffset(): Float = body.scrollY

    override fun scrollCoasting(): Boolean = body.isCoasting || dropdown.isCoasting()

    /** Advance the body's fling inertia; [deltaSec] comes from the host's frame. */
    fun advance(deltaSec: Float): Float {
        dropdown.advance(deltaSec)
        return body.advance(deltaSec)
    }

    /**
     * Pure snapshot of the controls the last [render] laid out: card, rounds
     * options, bot levels, chicken checkbox + info, and footer buttons. No GL /
     * fonts.
     */
    fun measureGeometry(): NewGameSetupGeometry {
        val panel = if (panelW > 0f && panelH > 0f) {
            Rect(panelLeft, panelBottom, panelW, panelH)
        } else {
            null
        }
        val rounds = hits
            .filter { it.kind == HitKind.RoundsChoice }
            .map { NewGameSetupRoundGeometry(Rect(it.left, it.bottom, it.w, it.h), it.roundsValue) }
        val bots = hits
            .filter { it.kind == HitKind.BotChoice }
            .mapNotNull { hit ->
                hit.botLevel?.let {
                    NewGameSetupBotGeometry(Rect(hit.left, hit.bottom, hit.w, hit.h), it)
                }
            }
        val hints = hits
            .filter { it.kind == HitKind.HintChoice }
            .mapNotNull { hit ->
                hit.hintMode?.let {
                    NewGameSetupHintGeometry(Rect(hit.left, hit.bottom, hit.w, hit.h), it)
                }
            }
        return NewGameSetupGeometry(
            panel = panel,
            rounds = rounds,
            bots = bots,
            hints = hints,
            chickenToggle = rectOf(HitKind.ChickenToggle),
            chickenInfo = chickenInfoRect,
            fastBotsToggle = rectOf(HitKind.FastBotsToggle),
            start = rectOf(HitKind.Start),
            cancel = rectOf(HitKind.Cancel),
        )
    }

    private fun rectOf(kind: HitKind): Rect? =
        hits.firstOrNull { it.kind == kind }?.let { Rect(it.left, it.bottom, it.w, it.h) }

    /**
     * Seed the control layout without GL / fonts ([NewGameSetupGeometry] is what
     * [render] would have produced). Test-only; mirrors the other overlays'
     * `seedLayoutForTest`.
     */
    internal fun seedLayoutForTest(
        geometry: NewGameSetupGeometry,
        draft: LocalGameConfig = LocalGameConfig(),
    ) {
        this.draft = draft
        geometry.panel?.let {
            panelLeft = it.left
            panelBottom = it.bottom
            panelW = it.width
            panelH = it.height
        }
        hits.clear()
        for ((rect, roundsValue) in geometry.rounds) {
            hits.add(
                Hit(
                    HitKind.RoundsChoice,
                    rect.left,
                    rect.bottom,
                    rect.width,
                    rect.height,
                    roundsValue = roundsValue,
                ),
            )
        }
        for ((rect, level) in geometry.bots) {
            hits.add(
                Hit(
                    HitKind.BotChoice,
                    rect.left,
                    rect.bottom,
                    rect.width,
                    rect.height,
                    botLevel = level,
                ),
            )
        }
        for ((rect, mode) in geometry.hints) {
            hits.add(
                Hit(
                    HitKind.HintChoice,
                    rect.left,
                    rect.bottom,
                    rect.width,
                    rect.height,
                    hintMode = mode,
                ),
            )
        }
        geometry.chickenToggle?.let {
            hits.add(Hit(HitKind.ChickenToggle, it.left, it.bottom, it.width, it.height))
        }
        geometry.fastBotsToggle?.let {
            hits.add(Hit(HitKind.FastBotsToggle, it.left, it.bottom, it.width, it.height))
        }
        geometry.start?.let {
            hits.add(Hit(HitKind.Start, it.left, it.bottom, it.width, it.height))
        }
        geometry.cancel?.let {
            hits.add(Hit(HitKind.Cancel, it.left, it.bottom, it.width, it.height))
        }
        chickenInfoRect = geometry.chickenInfo
        // The radio/chicken rows live in the scroll body in [render]; mirror that
        // so pointer-down takes the body branch and [applyPointer] runs on release.
        geometry.panel?.let {
            body.layout(it.left, it.bottom, it.width, it.height, contentHeight = it.height, scrollY = 0f)
        }
    }

    fun containsPanel(worldX: Float, worldY: Float): Boolean {
        return worldX >= panelLeft && worldX <= panelLeft + panelW &&
            worldY >= panelBottom && worldY <= panelBottom + panelH
    }

    override fun onScroll(amountY: Float, x: Float, y: Float): Boolean {
        if (openPicker != null) dropdown.wheel(amountY) else body.wheel(amountY)
        return true
    }

    override fun onPointerDown(x: Float, y: Float): Boolean {
        body.cancel()
        pressTarget = PressTarget.None
        if (openPicker != null) {
            if (!containsPanel(x, y)) {
                closeModelPicker()
                return false
            }
            pressTarget = PressTarget.Dropdown
            dropdown.press(x, y)
            return true
        }
        if (!containsPanel(x, y)) return false
        val sticky = stickyControlAt(x, y)
        if (sticky != null) {
            pressTarget = PressTarget.Control
            return true
        }
        if (body.contains(x, y) && body.beginPointer(x, y)) {
            pressTarget = PressTarget.Body
            return true
        }
        pressTarget = PressTarget.Chrome
        return true
    }

    override fun onPointerDrag(x: Float, y: Float): NewGameSetupVerdict? {
        if (pressTarget == PressTarget.Dropdown) dropdown.drag(y)
        if (pressTarget != PressTarget.Body) return null
        return NewGameSetupVerdict(dragScrollOffset = body.dragTo(y))
    }

    override fun onPointerUp(x: Float, y: Float): NewGameSetupVerdict {
        val target = pressTarget
        pressTarget = PressTarget.None
        if (x.isNaN() || y.isNaN()) {
            body.cancel()
            closeModelPicker()
            return NewGameSetupVerdict()
        }
        return when (target) {
            PressTarget.Dropdown -> when (val result = dropdown.release(x, y)) {
                ModelDropdown.Release.KeepOpen -> NewGameSetupVerdict()
                ModelDropdown.Release.Dismiss -> {
                    closeModelPicker()
                    NewGameSetupVerdict()
                }
                is ModelDropdown.Release.Select -> {
                    val selected = when (openPicker) {
                        Picker.Bots -> draft.copy(botLevel = botOptions[result.index])
                        Picker.Hints -> draft.copy(hintMode = hintOptions[result.index])
                        null -> null
                    }
                    closeModelPicker()
                    NewGameSetupVerdict(draft = selected)
                }
            }
            PressTarget.Body -> {
                val wasDrag = body.endPointer()
                if (wasDrag) return NewGameSetupVerdict(settledScrollOffset = body.scrollY)
                val result = applyPointer(x, y)
                NewGameSetupVerdict(
                    selectedId = result?.toSelectId(),
                    draft = (result as? PointerResult.Draft)?.value,
                )
            }
            PressTarget.Control -> {
                body.cancel()
                val result = when (stickyControlAt(x, y)) {
                    HitKind.Start -> if (startEnabled) PointerResult.Start else null
                    HitKind.Cancel -> PointerResult.Cancel
                    else -> null
                }
                NewGameSetupVerdict(selectedId = result?.toSelectId())
            }
            PressTarget.Chrome, PressTarget.None -> {
                body.cancel()
                NewGameSetupVerdict()
            }
        }
    }

    /** Abort an in-flight body drag when the gesture is cancelled (OS cancel). */
    override fun cancelGesture() {
        closeModelPicker()
        body.cancel()
        pressTarget = PressTarget.None
    }

    private fun stickyControlAt(worldX: Float, worldY: Float): HitKind? {
        for (i in hits.lastIndex downTo 0) {
            val hit = hits[i]
            if (hit.kind == HitKind.Start || hit.kind == HitKind.Cancel) {
                if (hit.contains(worldX, worldY)) return hit.kind
            }
        }
        return null
    }

    /** Resolve a tap: report the edited draft, a terminal result, or nothing. */
    private fun applyPointer(worldX: Float, worldY: Float): PointerResult? {
        if (chickenInfo.contains(worldX, worldY)) {
            return PointerResult.ChickenHandInfo
        }
        for (i in hits.lastIndex downTo 0) {
            val hit = hits[i]
            if (!hit.contains(worldX, worldY)) continue
            return when (hit.kind) {
                HitKind.RoundsChoice ->
                    PointerResult.Draft(
                        draft.copy(rules = draft.rules.copy(rounds = hit.roundsValue)),
                    )

                HitKind.ChickenToggle ->
                    PointerResult.Draft(
                        draft.copy(
                            rules = draft.rules.copy(
                                allowChickenHands = !draft.rules.allowChickenHands,
                            ),
                        ),
                    )

                HitKind.FastBotsToggle ->
                    PointerResult.Draft(draft.copy(fastBots = !draft.fastBots))

                HitKind.BotPicker, HitKind.HintPicker -> {
                    dropdown.reset()
                    openPicker = if (hit.kind == HitKind.BotPicker) Picker.Bots else Picker.Hints
                    null
                }

                HitKind.BotChoice ->
                    hit.botLevel?.let { PointerResult.Draft(draft.copy(botLevel = it)) }

                HitKind.HintChoice ->
                    hit.hintMode?.let { PointerResult.Draft(draft.copy(hintMode = it)) }

                HitKind.Start -> if (startEnabled) PointerResult.Start else null
                HitKind.Cancel -> PointerResult.Cancel
            }
        }
        return null
    }

    private fun PointerResult.toSelectId(): String? = when (this) {
        PointerResult.Start -> SELECT_START
        PointerResult.Cancel -> SELECT_CANCEL
        PointerResult.ChickenHandInfo -> SELECT_CHICKEN_INFO
        is PointerResult.Draft -> null
    }

    fun render(
        batch: SpriteBatch,
        camera: Camera,
        screenW: Float,
        screenH: Float,
        scrollY: Float,
        draft: LocalGameConfig,
        pointerWorldX: Float = Float.NaN,
        pointerWorldY: Float = Float.NaN,
        modelLoad: (LocalModelId) -> NnLoad = { NnLoad.Ready },
    ) {
        this.draft = draft
        val neuralNotice = neuralNotice(draft, modelLoad)
        startEnabled = neuralNotice == null
        Fonts.ensureCreated()
        hits.clear()
        pickerAnchor = null

        val px = whitePixel()
        val touch = InputProfile.detect() == InputProfile.Touch

        batch.setColor(AppPalette.scrim)
        batch.draw(px, 0f, 0f, screenW, screenH)

        val titleFont = Fonts.labelActive
        val sectionFont = Fonts.button
        val title = L10n.get(titleKey)
        val sectionRounds = L10n.get("setup.rounds")
        val sectionBots = L10n.get("setup.bots")
        val sectionHints = L10n.get("setup.hints")
        val labelChicken = L10n.get("setup.chicken")
        val labelFastBots = L10n.get("setup.fast_bots")
        val startLabel = L10n.get("setup.start")
        val cancelLabel = L10n.get("setup.cancel")
        val infoSide = InfoButton.defaultSide()
        val infoGap = InfoButton.siblingGap()

        // Natural widths, measured once: a radio row carries a disc, the chicken
        // row a checkbox and the info control, the actions their own labels. Row
        // heights come from the form's rhythm so the card and its rows agree.
        val rowInset = Fonts.px(40f)
        val roundsW = roundOptions.maxOfOrNull {
            Fonts.textWidth(sectionFont, roundOptionLabel(it)) + rowInset
        } ?: 0f
        val allowChicken = draft.rules.allowChickenHands
        val botLabels = botOptions.map { botOptionLabel(it, allowChicken) }
        val hintLabels = hintOptions.map { hintOptionLabel(it, allowChicken) }
        val botsW = botLabels.maxOfOrNull {
            FittedLabel.width(sectionFont, it, rightAlignSuffix = true) + rowInset
        } ?: 0f
        val hintsW = hintLabels.maxOfOrNull {
            FittedLabel.width(sectionFont, it, rightAlignSuffix = true) + rowInset
        } ?: 0f
        val checkInset = Fonts.px(4f) + Fonts.px(22f) + Fonts.px(14f)
        val chickenW = checkInset + Fonts.textWidth(sectionFont, labelChicken) + infoGap + infoSide
        val fastBotsW = checkInset + Fonts.textWidth(sectionFont, labelFastBots) + Fonts.px(4f)
        val btnGap = Fonts.px(12f)
        val startW = max(Fonts.px(100f), Fonts.textWidth(sectionFont, startLabel) + Fonts.px(40f))
        val cancelW = max(Fonts.px(100f), Fonts.textWidth(sectionFont, cancelLabel) + Fonts.px(40f))

        val spec = OverlayForm.Spec(
            title = title,
            minWidth = if (touch) max(Fonts.px(300f), screenW * 0.42f) else Fonts.px(300f),
            landscapeWidthFraction = 1f,
            actions = OverlayForm.Actions.Footer,
            actionWidth = startW + cancelW + btnGap,
            tailWidth = chickenW,
            noticeHeight = if (neuralNotice != null) neuralNoticeHeight() else 0f,
            sections = { rhythm, rowWidth ->
                buildList {
                    add(
                        OverlayForm.Section(
                            label = sectionRounds,
                            contentWidth = roundsW,
                            rows = List(roundOptions.size) { rhythm.rowH },
                        ),
                    )
                    add(
                        OverlayForm.Section(
                            label = sectionBots,
                            startsColumn = true,
                            contentWidth = botsW,
                            rows = listOf(rhythm.rowH),
                            accessory = OverlayForm.SectionAccessory(
                                width = fastBotsW,
                                belowHeight = checkRowHeight(rhythm, rowWidth, labelFastBots, checkInset),
                            ),
                        ),
                    )
                    if (hintOptions.isNotEmpty()) {
                        add(
                            OverlayForm.Section(
                                label = sectionHints,
                                contentWidth = hintsW,
                                rows = listOf(rhythm.rowH),
                            ),
                        )
                    }
                }
            },
            tail = { rhythm, rowWidth ->
                listOf(
                    OverlayForm.Block(
                        chickenRowHeight(rhythm, rowWidth, labelChicken, checkInset, infoSide, infoGap),
                    ),
                )
            },
        )
        val geometry = form.layout(screenW, screenH, spec, scrollY)
        val panel = geometry.panel
        panelLeft = panel.left
        panelBottom = panel.bottom
        panelW = panel.width
        panelH = panel.height

        OverlayChrome.drawPanel(
            batch, px, panel.left, panel.bottom, panel.width, panel.height,
            AppPalette.panel,
        )

        // Title, centred on the card whatever the density.
        FittedLabel.draw(
            batch = batch,
            font = titleFont,
            text = title,
            left = geometry.title.left,
            centerY = geometry.title.bottom + geometry.title.height * 0.5f,
            maxWidth = geometry.title.width,
            color = Color.WHITE,
            align = FittedLabel.Align.Center,
        )

        val hoverX = body.hoverX(pointerWorldX)
        val hoverY = body.hoverY(pointerWorldY)

        val roundRows = roundOptions.map { rounds ->
            RadioRow(
                label = roundOptionLabel(rounds),
                selected = draft.rules.rounds == rounds,
                kind = HitKind.RoundsChoice,
                roundsValue = rounds,
            )
        }
        val sectionLabels = buildList {
            add(sectionRounds)
            add(sectionBots)
            if (hintOptions.isNotEmpty()) add(sectionHints)
        }
        body.drawBody(batch, camera, px, pointerWorldX, pointerWorldY) {
            for ((index, placement) in geometry.sections.withIndex()) {
                placement.label?.let { label ->
                    sectionFont.color = AppPalette.inkMuted
                    sectionFont.draw(
                        batch,
                        sectionLabels[index],
                        label.left,
                        label.top,
                    )
                    sectionFont.color = Color.WHITE
                }
                when (index) {
                    0 -> drawRadioGroup(roundRows, placement.group, placement.rows, batch, px, hoverX, hoverY)
                    1 -> drawModelPicker(
                        batch, px, placement.group, Picker.Bots, botOptionLabel(draft.botLevel, allowChicken), hoverX, hoverY,
                    )
                    2 -> drawModelPicker(
                        batch, px, placement.group, Picker.Hints, hintOptionLabel(draft.hintMode, allowChicken), hoverX, hoverY,
                    )
                }
                placement.accessory?.let { acc ->
                    drawCheckRow(
                        batch = batch,
                        px = px,
                        label = labelFastBots,
                        checked = draft.fastBots,
                        left = acc.left,
                        bottom = acc.bottom,
                        w = acc.width,
                        h = acc.height,
                        kind = HitKind.FastBotsToggle,
                        pointerX = hoverX,
                        pointerY = hoverY,
                    )
                }
            }

            val chicken = geometry.tail.firstOrNull() ?: return@drawBody
            val checkW = (chicken.width - infoSide - infoGap).coerceAtLeast(1f)
            drawCheckRow(
                batch = batch,
                px = px,
                label = labelChicken,
                checked = draft.rules.allowChickenHands,
                left = chicken.left,
                bottom = chicken.bottom,
                w = checkW,
                h = chicken.height,
                kind = HitKind.ChickenToggle,
                pointerX = hoverX,
                pointerY = hoverY,
            )
            val infoLeft = chicken.left + checkW + infoGap
            val infoBottom = chicken.bottom + (chicken.height - infoSide) * 0.5f
            chickenInfo.layoutAt(
                left = infoLeft,
                bottom = infoBottom,
                side = infoSide,
            )
            chickenInfoRect = Rect(infoLeft, infoBottom, infoSide, infoSide)
            chickenInfo.render(batch, px, hoverX, hoverY)
        }

        val noticeRect = geometry.notice
        if (noticeRect != null && neuralNotice != null) {
            drawNeuralNotice(batch, px, noticeRect, neuralNotice)
        }

        // Actions, centred at the card's bottom in either density. The band is the
        // form's; paint and hit-testing read the same rect.
        val footer = geometry.footer
        if (footer != null) {
            val pairW = startW + cancelW + btnGap
            val pairLeft = footer.left + (footer.width - pairW) * 0.5f
            drawActionButton(
                batch, px, startLabel, pairLeft, footer.bottom,
                startW, footer.height,
                pointerWorldX, pointerWorldY, primary = true, HitKind.Start,
                enabled = startEnabled,
            )
            drawActionButton(
                batch, px, cancelLabel, pairLeft + startW + btnGap, footer.bottom,
                cancelW, footer.height,
                pointerWorldX, pointerWorldY, primary = false, HitKind.Cancel,
            )
        }
        pickerAnchor?.let { anchor ->
            when (openPicker) {
                Picker.Bots -> dropdown.draw(
                    batch, camera, px, anchor, panel, botLabels,
                    botOptions.indexOf(draft.botLevel), pointerWorldX, pointerWorldY,
                )
                Picker.Hints -> dropdown.draw(
                    batch, camera, px, anchor, panel, hintLabels,
                    hintOptions.indexOf(draft.hintMode), pointerWorldX, pointerWorldY,
                )
                null -> Unit
            }
        }
    }

    private fun drawModelPicker(
        batch: SpriteBatch,
        px: Texture,
        rect: Rect,
        picker: Picker,
        label: FittedLabel.Label,
        pointerX: Float,
        pointerY: Float,
    ) {
        val expanded = openPicker == picker
        val kind = if (picker == Picker.Bots) HitKind.BotPicker else HitKind.HintPicker
        hits += Hit(kind, rect.left, rect.bottom, rect.width, rect.height)
        if (expanded) pickerAnchor = rect
        val hovered = body.hitsContent(pointerX, pointerY) && rect.contains(pointerX, pointerY)
        val fill = if (hovered) OverlayChrome.rowFill(hovered = true) else AppPalette.panelDeep
        OverlayChrome.drawPanel(batch, px, rect.left, rect.bottom, rect.width, rect.height, fill)
        val pad = Fonts.px(10f)
        FittedLabel.draw(
            batch, Fonts.button, label, rect.left + pad, rect.centerY,
            (rect.width - 4 * pad).coerceAtLeast(1f), AppPalette.ink,
            suffixColor = AppPalette.strengthInk,
            rightAlignSuffix = true,
        )
        val icon = if (expanded) UiIcons.chevronUp else UiIcons.chevronDown
        val iconSize = 2 * pad
        batch.setColor(AppPalette.ink)
        batch.draw(icon, rect.right - pad - iconSize, rect.centerY - iconSize * 0.5f, iconSize, iconSize)
        batch.setColor(Color.WHITE)
    }

    /**
     * The chicken row's height at [rowWidth]: a translation that cannot fit its
     * slot wraps and grows the row instead of shrinking past the readable floor
     * or running under the info control.
     */
    private fun chickenRowHeight(
        rhythm: OverlayForm.Rhythm,
        rowWidth: Float,
        label: String,
        checkInset: Float,
        infoSide: Float,
        infoGap: Float,
    ): Float {
        val labelW = (rowWidth - infoSide - infoGap - checkInset).coerceAtLeast(1f)
        glyphLayout.setText(Fonts.button, label, Color.WHITE, labelW, Align.left, true)
        return max(rhythm.rowH, glyphLayout.height + Fonts.px(10f))
    }

    private fun checkRowHeight(
        rhythm: OverlayForm.Rhythm,
        rowWidth: Float,
        label: String,
        checkInset: Float,
    ): Float {
        val labelW = (rowWidth - checkInset).coerceAtLeast(1f)
        glyphLayout.setText(Fonts.button, label, Color.WHITE, labelW, Align.left, true)
        return max(rhythm.rowH, glyphLayout.height + Fonts.px(10f))
    }

    /**
     * Framed exclusive choice: a vertical radio list, painted at the rects the
     * form measured.
     */
    private fun drawRadioGroup(
        rows: List<RadioRow>,
        group: Rect,
        rowRects: List<Rect>,
        batch: SpriteBatch,
        px: Texture,
        pointerWorldX: Float,
        pointerWorldY: Float,
    ) {
        // Group well — recessed frame so options read as one control.
        OverlayChrome.drawPanel(
            batch, px, group.left, group.bottom, group.width, group.height,
            AppPalette.panelDeep,
            AppPalette.tint(AppPalette.controlRim, 0.50f),
            OverlayChrome.buttonRimPx(),
        )

        for ((index, row) in rows.withIndex()) {
            val rect = rowRects.getOrNull(index) ?: continue
            drawRadioRow(
                row = row,
                batch = batch,
                px = px,
                left = rect.left,
                bottom = rect.bottom,
                w = rect.width,
                h = rect.height,
                pointerX = pointerWorldX,
                pointerY = pointerWorldY,
            )
        }
    }

    private fun drawRadioRow(
        row: RadioRow,
        batch: SpriteBatch,
        px: Texture,
        left: Float,
        bottom: Float,
        w: Float,
        h: Float,
        pointerX: Float,
        pointerY: Float,
    ) {
        hits += Hit(
            row.kind,
            left,
            bottom,
            w,
            h,
            roundsValue = row.roundsValue,
            botLevel = row.botLevel,
            hintMode = row.hintMode,
        )
        val hovered =
            !pointerX.isNaN() && !pointerY.isNaN() &&
                hits.last().contains(pointerX, pointerY)
        val selected = row.selected

        if (selected || hovered) {
            val bg = when {
                selected && hovered -> AppPalette.tint(AppPalette.plateSelectedHover, 0.55f)
                selected -> AppPalette.tint(AppPalette.plateSelected, 0.45f)
                else -> AppPalette.tint(AppPalette.plateRaised, 0.45f)
            }
            batch.setColor(bg)
            batch.draw(px, left, bottom, w, h)
            batch.setColor(Color.WHITE)
        }

        // Circular radio outline (square approximation — distinct from chicken checkbox).
        // The disc stays at its nominal size while the row still has room to hold it,
        // so tightening the shared row pitch does not shrink the control itself.
        val disc = min(Fonts.px(18f), (h - Fonts.px(6f)).coerceAtLeast(1f))
        val discLeft = left + Fonts.px(6f)
        val discBottom = bottom + (h - disc) * 0.5f
        val outline = max(1.5f, Fonts.px(2f))
        val rim = when {
            selected -> AppPalette.tint(AppPalette.accent, 0.95f)
            hovered -> AppPalette.tint(AppPalette.inkWarm, 0.90f)
            else -> AppPalette.tint(AppPalette.inkWarm, 0.85f)
        }
        UiPlate.drawFrame(batch, px, discLeft, discBottom, disc, disc, rim, outline)
        if (selected) {
            val inset = Fonts.px(4f)
            batch.setColor(AppPalette.accent)
            batch.draw(
                px,
                discLeft + inset,
                discBottom + inset,
                disc - inset * 2f,
                disc - inset * 2f,
            )
        }
        batch.setColor(Color.WHITE)

        val font = Fonts.button
        val textLeft = discLeft + disc + Fonts.px(14f)
        FittedLabel.draw(
            batch = batch,
            font = font,
            text = row.label,
            left = textLeft,
            centerY = bottom + h * 0.5f,
            maxWidth = (left + w - textLeft).coerceAtLeast(1f),
            color = when {
                selected -> AppPalette.labelInkHover
                hovered -> AppPalette.ink
                else -> AppPalette.inkWarm
            },
        )
    }

    private fun drawCheckRow(
        batch: SpriteBatch,
        px: Texture,
        label: String,
        checked: Boolean,
        left: Float,
        bottom: Float,
        w: Float,
        h: Float,
        kind: HitKind,
        pointerX: Float,
        pointerY: Float,
    ) {
        hits += Hit(kind, left, bottom, w, h)
        val hovered =
            !pointerX.isNaN() && !pointerY.isNaN() &&
                hits.last().contains(pointerX, pointerY)
        // Flat row — no full-width card chrome so it does not look like another segment.
        if (hovered) {
            batch.setColor(AppPalette.plateRaised)
            batch.draw(px, left, bottom, w, h)
            batch.setColor(Color.WHITE)
        }

        val box = Fonts.px(22f)
        val boxLeft = left + Fonts.px(4f)
        val boxBottom = bottom + (h - box) * 0.5f
        // Square checkbox outline (distinct from the segmented rounds control).
        val outline = max(1.5f, Fonts.px(2f))
        UiPlate.drawFrame(
            batch, px, boxLeft, boxBottom, box, box,
            0.90f, 0.88f, 0.78f, 0.95f, outline,
        )
        if (checked) {
            val inset = Fonts.px(5f)
            batch.setColor(AppPalette.success)
            batch.draw(
                px,
                boxLeft + inset,
                boxBottom + inset,
                box - inset * 2f,
                box - inset * 2f,
            )
        }
        batch.setColor(Color.WHITE)

        val font = Fonts.button
        val textLeft = boxLeft + box + Fonts.px(14f)
        val labelW = (left + w - textLeft).coerceAtLeast(1f)
        val ink = if (hovered) AppPalette.inkStrong else AppPalette.ink
        glyphLayout.setText(font, label, ink, labelW, Align.left, true)
        font.draw(
            batch,
            glyphLayout,
            textLeft,
            bottom + (h + glyphLayout.height) * 0.5f,
        )
    }

    private fun drawActionButton(
        batch: SpriteBatch,
        px: Texture,
        label: String,
        left: Float,
        bottom: Float,
        w: Float,
        h: Float,
        pointerX: Float,
        pointerY: Float,
        primary: Boolean,
        kind: HitKind,
        enabled: Boolean = true,
    ) {
        hits += Hit(kind, left, bottom, w, h)
        val hovered = enabled &&
            !pointerX.isNaN() && !pointerY.isNaN() &&
            inRect(pointerX, pointerY, left, bottom, w, h)
        val bg = if (enabled) {
            OverlayChrome.actionFill(hovered = hovered, primary = primary)
        } else {
            AppPalette.buttonFillDisabled
        }
        val rim = if (enabled) OverlayChrome.actionRim() else AppPalette.rimDisabled
        val ink = when {
            !enabled -> AppPalette.inkDisabled
            hovered -> AppPalette.inkStrong
            else -> AppPalette.ink
        }
        val font = Fonts.button
        OverlayChrome.drawButton(
            batch, px, font, label,
            left, bottom, w, h, bg, rim, ink,
        )
    }

    /**
     * The pinned line above Start. The aggregate keeps the percentage rule in
     * one place: 100% is the last moment the bar is meaningful, not an end
     * state, because a downloaded runtime still has to compile.
     */
    private fun neuralNotice(
        draft: LocalGameConfig,
        modelLoad: (LocalModelId) -> NnLoad,
    ): NeuralNotice? {
        val summary = NnLoadSummary.of(draft.neuralModels.map(modelLoad))
        return when {
            summary.busy -> NeuralNotice.Loading(summary.percent)
            summary.failed -> NeuralNotice.Blocked
            else -> null
        }
    }

    /** One label line plus the bar, measured before the card is laid out. */
    private fun neuralNoticeHeight(): Float = Fonts.button.lineHeight + Fonts.px(9f)

    /**
     * The pinned line above Start: a label with the percentage in the strength
     * ink and a progress track under it. It lives outside the scroll body, so a
     * short card cannot scroll its own loading state out of view.
     */
    private fun drawNeuralNotice(
        batch: SpriteBatch,
        px: Texture,
        rect: Rect,
        notice: NeuralNotice,
    ) {
        val font = Fonts.button
        val labelCenterY = rect.top - font.lineHeight * 0.5f
        when (notice) {
            is NeuralNotice.Loading -> {
                val percent = notice.percent
                val label = if (percent != null) {
                    FittedLabel.Label(L10n.get("nn.load.downloading"), " $percent%")
                } else {
                    FittedLabel.Label(L10n.get("nn.load.starting"))
                }
                FittedLabel.draw(
                    batch = batch,
                    font = font,
                    label = label,
                    left = rect.left,
                    centerY = labelCenterY,
                    maxWidth = rect.width,
                    color = AppPalette.inkMuted,
                    suffixColor = AppPalette.strengthInk,
                )
                val barH = Fonts.px(4f)
                batch.setColor(AppPalette.tint(AppPalette.rim, 0.55f))
                batch.draw(px, rect.left, rect.bottom, rect.width, barH)
                batch.setColor(AppPalette.accent)
                batch.draw(
                    px,
                    rect.left,
                    rect.bottom,
                    rect.width * (percent?.let { it / 100f } ?: 0.25f),
                    barH,
                )
                batch.setColor(Color.WHITE)
            }

            NeuralNotice.Blocked -> FittedLabel.draw(
                batch = batch,
                font = font,
                text = L10n.get("nn.load.failed"),
                left = rect.left,
                centerY = rect.centerY,
                maxWidth = rect.width,
                color = AppPalette.warningInk,
            )
        }
    }

    private fun inRect(
        px: Float,
        py: Float,
        left: Float,
        bottom: Float,
        w: Float,
        h: Float,
    ): Boolean =
        px >= left && px <= left + w && py >= bottom && py <= bottom + h

    override fun dispose() {
    }

    /** The label for one radio row: the count, or Unlimited. */
    private fun roundOptionLabel(rounds: Int?): String =
        rounds?.toString() ?: L10n.get("setup.unlimited")

    /** The label for one bot row: the policy's name and, when rated, its strength. */
    private fun botOptionLabel(level: BotLevel, allowChicken: Boolean): FittedLabel.Label = when (level) {
        BotLevel.NOVICE -> rated(L10n.get("setup.bots.novice"), level.rating(allowChicken))
        BotLevel.BEGINNER -> rated(L10n.get("setup.bots.beginner"), level.rating(allowChicken))
        BotLevel.INTERMEDIATE -> rated(L10n.get("setup.bots.intermediate"), level.rating(allowChicken))
        BotLevel.STANDARD -> rated(L10n.get("setup.bots.standard"), level.rating(allowChicken))
        BotLevel.STRONG -> rated(L10n.get("setup.strong"), level.rating(allowChicken))
        is BotLevel.Neural -> modelLabel(level.model)
    }

    /** The label for one hint-mode row: the advice's name and, when rated, its strength. */
    private fun hintOptionLabel(mode: HintMode, allowChicken: Boolean): FittedLabel.Label = when (mode) {
        HintMode.NONE -> FittedLabel.Label(L10n.get("setup.hints.none"))
        HintMode.NOVICE -> botOptionLabel(BotLevel.NOVICE, allowChicken)
        HintMode.BEGINNER -> botOptionLabel(BotLevel.BEGINNER, allowChicken)
        HintMode.INTERMEDIATE -> botOptionLabel(BotLevel.INTERMEDIATE, allowChicken)
        HintMode.STANDARD_BOT -> rated(L10n.get("setup.hints.standard"), BotLevel.STANDARD.rating(allowChicken))
        HintMode.STRONG -> botOptionLabel(BotLevel.STRONG, allowChicken)
        HintMode.OMNISCIENT -> FittedLabel.Label(L10n.get("setup.hints.omniscient"))
        is HintMode.Neural -> modelLabel(mode.model)
    }

    /** The label for one bundled model: its catalog name, with the rating it declares. */
    private fun modelLabel(id: LocalModelId): FittedLabel.Label =
        models[id]?.let { rated(it.label, it.rating) } ?: FittedLabel.Label(id.value)

    /** [name] with the strength it shows: `Strong-1300`, or the bare name when unrated. */
    private fun rated(name: String, rating: Int?): FittedLabel.Label =
        FittedLabel.Label(name, rating?.toString())

    companion object {
        internal const val SELECT_START = "start"
        internal const val SELECT_CANCEL = "cancel"
        internal const val SELECT_CHICKEN_INFO = "chicken-info"

        /** The local setup's radio: 1 / 2 / 4 / Unlimited (`null` = Unlimited). */
        val DEFAULT_ROUND_OPTIONS: List<Int?> = listOf(1, 2, GameConfig.DEFAULT_ROUNDS, null)

        /** Novice, Beginner, Intermediate, Standard, Strong; the draft's default is Beginner. */
        val DEFAULT_BOT_OPTIONS: List<BotLevel> = listOf(
            BotLevel.NOVICE,
            BotLevel.BEGINNER,
            BotLevel.INTERMEDIATE,
            BotLevel.STANDARD,
            BotLevel.STRONG,
        )

        /** Built-in hint choices. The draft defaults to the current bundled NN policy. */
        val DEFAULT_HINT_OPTIONS: List<HintMode> = listOf(
            HintMode.NONE,
            HintMode.NOVICE,
            HintMode.BEGINNER,
            HintMode.INTERMEDIATE,
            HintMode.STANDARD_BOT,
            HintMode.STRONG,
            HintMode.OMNISCIENT,
        )
    }
}

/**
 * The hint picker's display order: the caller's choices with the bundled models
 * inserted before Omniscient. Omniscient is the perfect-information reference,
 * not one more engine in the strength ladder, so it stays last however many
 * models are offered.
 */
private fun hintOptionsWithModels(
    options: List<HintMode>,
    models: Set<LocalModelId>,
): List<HintMode> = buildList {
    addAll(options.filterNot { it == HintMode.OMNISCIENT })
    addAll(models.map { HintMode.Neural(it) })
    addAll(options.filter { it == HintMode.OMNISCIENT })
}
