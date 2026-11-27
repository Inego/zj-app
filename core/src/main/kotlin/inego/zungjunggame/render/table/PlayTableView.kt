package inego.zungjunggame.render.table

import com.badlogic.gdx.graphics.g2d.GlyphLayout
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.utils.Disposable
import inego.zungjunggame.engine.*
import inego.zungjunggame.hints.McHintArmSnapshot
import inego.zungjunggame.hints.OmniscientHintArmSnapshot
import inego.zungjunggame.input.InputProfile
import inego.zungjunggame.render.assets.TileAssets
import inego.zungjunggame.render.claim.ClaimActionPanel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.hint.HintButtonOverlay
import inego.zungjunggame.render.hint.HintUi
import inego.zungjunggame.render.hint.McHintLabels
import inego.zungjunggame.render.hint.OmniscientBreakdownPopup
import inego.zungjunggame.render.hint.OmniscientHintLabels
import inego.zungjunggame.render.seats.SeatLabelDrawer
import inego.zungjunggame.render.seats.SeatSide
import inego.zungjunggame.render.tiles.*
import inego.zungjunggame.render.ui.ParkChromeGroup
import inego.zungjunggame.render.ui.ParkRelease
import inego.zungjunggame.render.ui.ParkableChrome
import inego.zungjunggame.render.ui.UiChip
import inego.zungjunggame.session.hosts.ConnectionStatus
import inego.zungjunggame.session.table.TableViewState
import inego.zungjunggame.ui.GestureSurface
import kotlin.math.*

/** The board's current input boxes, all measured on demand from the table's state. */
data class BoardHitBoxes(
    val hand: List<HandHit>,
    val claim: List<ClaimActionPanel.ButtonHit>,
    val hint: HintButtonOverlay.Hit?,
)

/**
 * Renders a full [TableViewState] as a four-sided table:
 * - human seat along the bottom (open hand)
 * - opponents on left / top / right (closed hands)
 * - discards above each hand toward the center
 * - text-only seat-wind label at each player (never a tile graphic)
 * - live-wall remaining count as a stacked closed-tile marker in the center
 *
 * Also tracks human hand hit boxes for hover highlight / click-to-discard,
 * a claim / action panel for human reactions and special ActOnHand moves,
 * a cross-platform HINT button (same as desktop H) on interactive turns
 * ([HintUi]: UCB-MC best avgΔ; unique → second press plays; multi greys),
 * per-option MC labels (avgΔ + playout count) above choices.
 * Every terminal hand — a win or an exhaustive draw — is summarized by
 * [ScoreBreakdownOverlay], so the board draws no hand-end banner or buttons.
 *
 * [interact] is first-class: [TableInteract.ReadOnly] still draws engine chrome
 * (including Hu) but freezes hover and hits. [overlayLeaderActive] only swaps
 * the prompt outline for an overlay leader — it is not a lock. Hosts publish
 * those values on [TableRenderInputs]; [applyFrom] copies them each frame.
 */
class PlayTableView(
    private val assets: TileAssets = TileAssets(),
    private val drawer: TileDrawer = TileDrawer(assets),
    private val ownsAssets: Boolean = true,
    private val layoutConfig: TableLayoutConfig = TableLayoutConfig(),
) : ParkableChrome, GestureSurface<ParkRelease>, Disposable {
    private val font get() = Fonts.body
    private val glyphLayout = GlyphLayout()
    private val claimPanel = ClaimActionPanel(drawer)
    private val winCurveDrawer = ConnectorCurveDrawer()
    private val activeSeatTriangle = ActiveSeatTriangle()
    private val uiChip = UiChip()
    private val hintButton = HintButtonOverlay(uiChip)
    private val seatLabels = SeatLabelDrawer()
    private val sceneMotion = TableSceneMotion(drawer)
    private val pointerState = TablePointerState()
    private val anchors = TableAnchors()

    /**
     * Board chrome the player can drag out of the way: the HINT button and the
     * claim/action row, in tap order (the HINT button is what a tap there hits
     * first — see the board tap handling), so a press grabs exactly the
     * block a tap would have acted on.
     */
    private val parkChrome = ParkChromeGroup(
        listOf(hintButton, claimPanel),
    )

    /** Accent outline on the live-wall marker (tutorial focus). */
    private var highlightLiveWall: Boolean = false

    /**
     * Tutorial tile outlines for this frame. Empty = none. Any types, any
     * groups, anywhere [BoardHighlight] can match. Prompt groups skip their
     * stroke while [overlayLeaderActive] (discard-preamble leader).
     */
    private var boardHighlight: BoardHighlight = BoardHighlight.None

    /**
     * Hand tile types whose discard leaves a scorable wait. Warm halo only; the
     * wait row is painted by [TouchTileMagnifier].
     */
    private var readyDiscardTypes: Set<Int> = emptySet()

    /**
     * [TableInteract.Play] (default) or [TableInteract.ReadOnly] lecture snapshot.
     */
    private var interact: TableInteract = TableInteract.Play

    /**
     * Overlay is pointing at a prompted hand tile with a leader popup. Skip
     * Prompt outlines on the board; hover still applies so the leader can track.
     */
    private var overlayLeaderActive: Boolean = false

    /**
     * Absolute seat indices whose concealed hands should be drawn face-up
     * (e.g. for tutorial lessons demonstrating claim precedence or opponent hands).
     */
    private var revealedSeats: Set<Int> = emptySet()

    /**
     * Copy this frame's model-derived chrome onto the widget and consume a
     * new [TableRenderInputs.apply] once. Call from motion, measure, and paint
     * so every phase sees the same snapshot.
     */
    private fun applyFrom(inputs: TableRenderInputs) {
        val applied = sceneMotion.consumeApply(inputs.apply)
        if (applied != TableApplyKind.None) {
            cachedFrameLayout = null
            clearHover()
            clearRecommendation()
        }
        interact = inputs.interact
        highlightLiveWall = inputs.highlightLiveWall
        overlayLeaderActive = inputs.overlayLeaderActive
        revealedSeats = inputs.revealedSeats
        boardHighlight = inputs.boardHighlight
        readyDiscardTypes = inputs.discardWaits.readyTypes
        if (boardHighlight.isEmpty) {
            sceneMotion.resetHighlightPulse()
        }
    }

    init {
        Fonts.ensureCreated()
    }

    private val tileAspect: Float get() = layoutConfig.tileAspect

    /** Lift factor for the hovered hand tile (fraction of tile height). */
    var hoverLiftFraction: Float = 0.14f

    /** Scale multiplier for the hovered hand tile. */
    var hoverScale: Float = 1.08f

    /** Index into the current human hand hit list under the pointer, or -1. */
    val hoveredHandIndex: Int get() = pointerState.hoveredHandIndex

    /**
     * Best arm(s) from UCB flat MC ([HintUi]).
     * Cleared when the human acts, a new hand starts, or no highlighted choice remains legal.
     */
    var hintUi: HintUi = HintUi.Off
        private set

    /**
     * Latest MC arm stats for labels above options (refreshed ~1 s by [inego.zungjunggame.Main]).
     * Empty when HINT is off.
     */
    var mcHintArms: List<McHintArmSnapshot> = emptyList()
        private set

    /**
     * Latest Omniscient per-option best scores and pattern breakdowns (refreshed ~1 s).
     * Empty when Omniscient mode is off.
     */
    var omniscientHintArms: List<OmniscientHintArmSnapshot> = emptyList()
        private set

    /** Latest Omniscient search speed in evals/s (0 when idle or unmeasured). */
    var omniscientEvalsPerSec: Float = 0f
        private set

    /**
     * Within-frame cache of the resolved [TableFrameLayout] so [motion],
     * [refreshHits], [claimRowLayout], and [render] reuse one layout + seat
     * placement pass whenever their inputs match. Cleared at the start of every
     * frame in [advance] and on hand/highlight resets.
     */
    private class CachedFrameLayout(
        val view: TableViewState,
        val viewport: TableViewport,
        val interact: TableInteract,
        val revealedSeats: Set<Int>,
        val boardHighlight: BoardHighlight,
        val overlayLeaderActive: Boolean,
        val frame: TableFrameLayout,
    )

    private var cachedFrameLayout: CachedFrameLayout? = null

    private fun resolveFrameLayout(
        view: TableViewState,
        viewport: TableViewport,
        live: Boolean,
    ): TableFrameLayout {
        val cached = cachedFrameLayout
        if (cached != null &&
            cached.view === view &&
            cached.viewport == viewport &&
            cached.interact == interact &&
            cached.revealedSeats == revealedSeats &&
            cached.boardHighlight == boardHighlight &&
            cached.overlayLeaderActive == overlayLeaderActive
        ) {
            return cached.frame
        }
        val layout = TableLayout.compute(viewport, layoutConfig)
        val seats = TableSeatPlacer.place(
            view = view,
            layout = layout,
            live = live,
            revealedSeats = revealedSeats,
            boardHighlight = boardHighlight,
            overlayLeaderActive = overlayLeaderActive,
        )
        val frame = TableFrameLayout(layout, seats)
        cachedFrameLayout = CachedFrameLayout(
            view = view,
            viewport = viewport,
            interact = interact,
            revealedSeats = revealedSeats,
            boardHighlight = boardHighlight,
            overlayLeaderActive = overlayLeaderActive,
            frame = frame,
        )
        return frame
    }

    private fun resolveLayout(viewport: TableViewport): TableLayout {
        val cached = cachedFrameLayout
        if (cached != null && cached.viewport == viewport) {
            return cached.frame.layout
        }
        return TableLayout.compute(viewport, layoutConfig)
    }

    /**
     * True while any tile is still easing (deal stagger, draw, discard flight, etc.).
     * AI should not apply the next decision until this is false.
     */
    fun isAnimating(): Boolean = sceneMotion.isAnimating()

    /** True while any board motion, live-wall shift, sweep, handoff, or prompt pulse owes a frame. */
    fun needsFrames(): Boolean = sceneMotion.needsFrames(
        hasPromptHighlight = boardHighlight.hasPrompt(),
        overlayLeaderActive = overlayLeaderActive,
    )

    /**
     * Recompute every input box for [view] at the current constraints without
     * painting. The human hand boxes come from the board's live tile layout; the
     * claim / HINT boxes are pure functions of the view and this widget's
     * view-local park and claim-latch state. No box is read from a previous
     * [render].
     */
    fun refreshHits(
        view: TableViewState?,
        viewport: TableViewport,
        pointerX: Float,
        pointerY: Float,
        inputs: TableRenderInputs,
    ): BoardHitBoxes {
        applyFrom(inputs)
        val live = interact == TableInteract.Play
        pointerState.updateFromBoard(
            board = sceneMotion.board,
            pointerWorldX = if (live) pointerX else Float.NaN,
            pointerWorldY = if (live) pointerY else Float.NaN,
        )
        if (view == null || !viewport.isValid) {
            return BoardHitBoxes(pointerState.handHits.toList(), emptyList(), null)
        }

        // The claim row's *existence* follows [TableSceneMotion.claimPanelLatched],
        // advanced in [motion] once the board is idle after reconcile.
        val showClaimPanel = view.isHumanClaimTurn && sceneMotion.claimPanelLatched
        val panelChoices = if (showClaimPanel || view.isHumanActOnHandPanel) view.myChoices else null

        val frame = resolveFrameLayout(view, viewport, live)
        val layout = frame.layout
        val seats = frame.seats
        val screenW = layout.screenW
        val screenH = layout.screenH
        val panelTileH = layout.handH * 0.72f
        val anchorY = layout.humanRowTopY + layout.rowGap + panelTileH * 1.15f
        val claimed = if (view.isPendingDiscard) view.lastDiscarded else -1
        val parkArea = layout.parkBounds
        val claim = if (live && panelChoices != null) {
            claimPanel.buttons(claimed, panelChoices, screenW, screenH, anchorY, panelTileH, tileAspect, parkArea)
        } else {
            emptyList()
        }

        val hint = if (inputs.hintsEnabled && live && view.isHumanInteractiveTurn) {
            hintButton.hitBox(
                rowRightX = seats.humanRowRightX,
                rowCenterY = seats.humanRowCenterY,
                handH = layout.humanMetrics.handTileH,
                screenW = screenW,
                screenH = screenH,
                edgeInsetBottom = layout.humanEdgeInsetBottom,
                bounds = parkArea,
            )
        } else {
            null
        }
        return BoardHitBoxes(pointerState.handHits.toList(), claim, hint)
    }

    /** World pose of the prompted hand tile (first match), or null when none is highlighted. */
    fun highlightedHandAnchor(): HandHit? = anchors.highlightedHand(
        pointer = pointerState,
        boardHighlight = boardHighlight,
        hoverLiftFraction = hoverLiftFraction,
        hoverScale = hoverScale,
    )

    /**
     * World pose for a tutorial [targetId]: `river.last`, `wall.live`, or
     * `tile.N` (You copies, else the pending discard if it is N).
     */
    fun anchorForTarget(targetId: String, humanSeat: Int): HandHit? = anchors.forTarget(
        targetId = targetId,
        humanSeat = humanSeat,
        board = sceneMotion.board,
        pointer = pointerState,
        boardHighlight = boardHighlight,
        hoverLiftFraction = hoverLiftFraction,
        hoverScale = hoverScale,
    )

    /**
     * Pure claim / action-row geometry for [view] at this screen size, or null
     * when [view] offers no panel. Computed from the table layout and the
     * panel's inputs; no prior render is needed and nothing is mutated.
     */
    fun claimRowLayout(
        view: TableViewState,
        viewport: TableViewport,
    ): ClaimActionPanel.RowLayout? {
        if (!viewport.isValid) return null
        val layout = resolveLayout(viewport)
        val panelTileH = layout.handH * 0.72f
        val anchorY = layout.humanRowTopY + layout.rowGap + panelTileH * 1.15f
        val claimed = if (view.isPendingDiscard) view.lastDiscarded else -1
        return claimPanel.layoutRow(
            claimedTile = claimed,
            choices = view.myChoices,
            screenW = layout.screenW,
            screenH = layout.screenH,
            anchorY = anchorY,
            tileH = panelTileH,
            tileAspect = tileAspect,
            bounds = layout.parkBounds,
        )
    }

    // ── ParkableChrome ───────────────────────────────────────────────────────
    // HINT button + claim/action row: press either and drag to move it out of the
    // way; a press that never moves is still a tap, which the host dispatches.

    override val parkChromeLabel: String get() = parkChrome.parkChromeLabel

    override fun hitsParkChrome(worldX: Float, worldY: Float): Boolean =
        parkChrome.hitsParkChrome(worldX, worldY)

    override fun onParkPointerDown(worldX: Float, worldY: Float): Boolean =
        parkChrome.onParkPointerDown(worldX, worldY)

    override fun onParkPointerDrag(worldX: Float, worldY: Float) =
        parkChrome.onParkPointerDrag(worldX, worldY)

    override fun onParkPointerUp(worldX: Float, worldY: Float): ParkRelease =
        parkChrome.onParkPointerUp(worldX, worldY)

    override fun cancelPark() = parkChrome.cancelPark()

    // ── GestureSurface<ParkRelease> ──────────────────────────────────────────
    // The pipeline's four calls are the park machine's own: the press claims the
    // block, the drag follows the pointer, and a release resolves what happened.
    // A press that never moved reports [ParkRelease.Tap], which the bridge reads
    // as "not consumed", so the release is re-dispatched as an ordinary tap and
    // the HINT / claim hit regions beneath still resolve.

    override fun onPointerDown(x: Float, y: Float): Boolean = onParkPointerDown(x, y)

    override fun onPointerDrag(x: Float, y: Float): ParkRelease? {
        onParkPointerDrag(x, y)
        return null
    }

    override fun onPointerUp(x: Float, y: Float): ParkRelease = onParkPointerUp(x, y)

    override fun cancelGesture() = cancelPark()

    /**
     * Hand the player's remembered movable-chrome places in (`ui.prefs`). Each
     * block clamps whatever it is given on its next render. A block that owns a
     * live press keeps its own place until the release reports it; handing the
     * stored value in mid-drag would snap the block back under the finger.
     */
    fun restoreParkedChrome(hintX: Float, hintY: Float, claimX: Float, claimY: Float) {
        if (parkChrome.parking) return
        hintButton.setPark(hintX, hintY)
        claimPanel.setPark(claimX, claimY)
    }

    private fun clearHover() {
        pointerState.clearHover()
        // The chrome is being replaced (new hand / restored board): drop any
        // park press that was in flight over it. The parks themselves stay.
        parkChrome.cancelPark()
        claimPanel.clear()
        hintButton.clear()
    }

    fun clearRecommendation() {
        hintUi = HintUi.Off
        mcHintArms = emptyList()
        omniscientHintArms = emptyList()
        omniscientEvalsPerSec = 0f
    }

    /**
     * Apply MC highlight set: unique best → [HintUi.Active] (second press plays);
     * multi-tie → [HintUi.Exhausted] (button greys). Empty clears highlights only
     * (stats labels may still be present).
     */
    fun activateHint(choices: List<Choice>) {
        hintUi = when {
            choices.isEmpty() -> HintUi.Off
            choices.size == 1 -> HintUi.Active(choices)
            else -> HintUi.Exhausted(choices)
        }
    }

    /** Replace per-option MC labels (main thread; from search snapshot). */
    fun setMcHintArms(arms: List<McHintArmSnapshot>) {
        mcHintArms = arms
    }

    /** Replace per-option Omniscient score / breakdown snapshots (main thread). */
    fun setOmniscientHintArms(arms: List<OmniscientHintArmSnapshot>, evalsPerSec: Float = 0f) {
        omniscientHintArms = arms
        omniscientEvalsPerSec = if (arms.isEmpty()) 0f else evalsPerSec
    }

    /**
     * Currently hovered legal choice on the board (hand tile discard or claim
     * button), or null when nothing is hovered. Used to prioritize hovered
     * options in Omniscient search.
     */
    fun hoveredChoiceForHint(): Choice? {
        claimPanel.hoveredChoice()?.let { return it }
        return pointerState.hoveredHand?.let { Choice.discard(it.tileType) }
    }

    /** Advance current→target motion, handoff FX, and the prompt outline pulse. */
    fun advance(deltaSec: Float) {
        cachedFrameLayout = null
        sceneMotion.advance(
            deltaSec = deltaSec,
            hasPromptHighlight = boardHighlight.hasPrompt(),
            overlayLeaderActive = overlayLeaderActive,
        )
    }

    /**
     * Prefer this visual for the next discard→river match (human click).
     * Cleared automatically after the following reconcile.
     */
    fun preferVisualForNextMatch(visualId: Int) {
        sceneMotion.preferVisualForNextMatch(visualId)
    }

    /**
     * Advance board tile reconciliation, layout retargets, and the claim panel latch
     * during the frame's motion phase, before layout measures hit regions.
     */
    fun motion(
        view: TableViewState?,
        viewport: TableViewport,
        inputs: TableRenderInputs,
    ) {
        applyFrom(inputs)
        inputs.discardOrigin?.let { sceneMotion.preferDiscardOrigin(it) }
        if (view == null || !viewport.isValid) {
            sceneMotion.onEmptyMotionPhase()
            cachedFrameLayout = null
            return
        }

        val live = interact == TableInteract.Play
        val frame = resolveFrameLayout(view, viewport, live)
        sceneMotion.onMotionPhase(view, frame)
    }

    /**
     * @param pointerWorldX world X of the mouse/pointer (for hover); NaN to skip
     * @param pointerWorldY world Y of the mouse/pointer (for hover); NaN to skip
     * @param showTurnStatus when false, skip the center action line (board-overlay
     *        coach already owns that space)
     * @return the [TableLayout] painted for this frame, or null when [viewport] is empty.
     */
    fun render(
        batch: SpriteBatch,
        view: TableViewState,
        viewport: TableViewport,
        inputs: TableRenderInputs,
        pointerWorldX: Float = Float.NaN,
        pointerWorldY: Float = Float.NaN,
        showTurnStatus: Boolean = true,
        decisionTimeLeftMs: Long? = null,
        decisionSlackMs: Long? = null,
        decisionBaseMs: Long? = null,
        decisionPreparing: Boolean = false,
        connectionStatus: ConnectionStatus = ConnectionStatus.Local,
        statusFeedback: String? = null,
        shutdownPhase: String? = null,
        shutdownRemainingMs: Long? = null,
        shutdownMessage: String? = null,
    ): TableLayout? {
        if (!viewport.isValid) return null

        applyFrom(inputs)
        inputs.discardOrigin?.let { sceneMotion.preferDiscardOrigin(it) }
        claimPanel.clear()
        hintButton.clear()
        refreshRecommendation(view.myChoices.asList(), view.isHumanInteractiveTurn, inputs.hintsEnabled)

        val live = interact == TableInteract.Play
        val frame = resolveFrameLayout(view, viewport, live)
        val layout = frame.layout
        val seats = frame.seats
        val screenW = layout.screenW
        val screenH = layout.screenH
        val hoverX = if (live) pointerWorldX else Float.NaN
        val hoverY = if (live) pointerWorldY else Float.NaN
        val humanDiscarding = view.isHumanDiscardTurn
        val humanClaiming = view.isHumanClaimTurn
        val humanActPanel = view.isHumanActOnHandPanel
        val wallCx = screenW * 0.5f
        val wallCy = layout.feltCenterY

        sceneMotion.ensureReconciledForRender(view, frame)

        // Under the active seat's own area, before any tile: a brighter felt panel so
        // that seat's hand, melds and label read as one group, and so the eye is
        // carried to whoever must act. Drawn first so every tile, glow, curve and
        // outline above it composites over it.
        //
        // `activeSeat` is not `currentPlayer` while a claim is open — the discarder
        // keeps the emphasis until the claim resolves — which is the same rule the
        // seat label's weight already follows, so the two cues never disagree.
        //
        // The panel wraps the seat's **measured** tile bounds (hand, drawn slot and
        // melds), and runs from there out to that seat's own screen edge, so it covers
        // the gutter the seat label sits in without asking the label for a single
        // font metric. Toward the table, and off both ends of the row, the air is
        // one fifth of the tile height, read from those bounds. Nothing here
        // re-derives the geometry the tiles were laid out with — that is what made
        // an earlier version land beside the hand instead of under it on the side seats.
        //
        // [ActiveSeatSweep] turns that rectangle about the table's centre when the
        // seat changes. The wedge's base is the rectangle's inner edge, so the two
        // move together. The apex is the felt centre, the same point the wall
        // marker sits on.
        val activeSide = SeatSide.forRelativeSeat(view.activeSeat - view.mySeat)
        seats.seatBounds[view.activeSeat]?.let { activeBounds ->
            val safe = layout.safeInsets
            val panel = ActiveSeatFelt.band(activeSide, screenW, screenH, activeBounds, safe)
            if (panel != null) {
                activeSeatTriangle.draw(
                    batch,
                    sceneMotion.activeSeatSweep.sample(
                        activeSide,
                        panel,
                        wallCx,
                        wallCy,
                        sceneMotion.moveDurationSec,
                    ),
                    wallCx,
                    wallCy,
                )
            }
        }

        val showClaimPanel = humanClaiming && sceneMotion.claimPanelLatched
        val humanChoices: ChoiceList? =
            if (showClaimPanel || humanActPanel) view.myChoices else null

        pointerState.updateFromBoard(sceneMotion.board, hoverX, hoverY)
        if (overlayLeaderActive) {
            highlightedHandAnchor()?.visualId?.takeIf { it >= 0 }?.let { preferVisualForNextMatch(it) }
        }

        val recChoices = if (inputs.hintsEnabled) hintUi.highlightedChoices() else emptyList()
        val recDiscardTypes = HashSet<Int>()
        for (c in recChoices) {
            if (c.kind == ChoiceKind.Discard) recDiscardTypes.add(c.tile())
        }

        val isWinOnDiscard = view.winnerSeat in 0 until NUM_PLAYERS &&
            view.winSource in 0 until NUM_PLAYERS &&
            view.winnerSeat != view.winSource &&
            view.handScore > 0

        val hasWinCurve = isWinOnDiscard &&
            !seats.pendingDiscardX.isNaN() &&
            !seats.pendingDiscardY.isNaN() &&
            !seats.winnerHandAnchorX.isNaN() &&
            !seats.winnerHandAnchorY.isNaN() &&
            !sceneMotion.isAnimating()

        val panelTileH = layout.handH * 0.72f
        val anchorY = layout.humanRowTopY + layout.rowGap + panelTileH * 1.15f
        val hasClaimCurve = showClaimPanel &&
            !seats.pendingDiscardX.isNaN() &&
            !seats.pendingDiscardY.isNaN() &&
            !sceneMotion.isAnimating() &&
            humanChoices != null &&
            humanChoices.size > 0

        val hasDiscardCurve = hasWinCurve || hasClaimCurve

        val isDiscardTile: (VisualTile) -> Boolean = { v ->
            v.focusGlow == TileFocusGlow.Soft || v.focusGlow == TileFocusGlow.WinDiscard
        }
        val isNonDiscardTile: (VisualTile) -> Boolean = { v ->
            !isDiscardTile(v)
        }

        if (hasDiscardCurve) {
            // ── Pass 1: Render all board layers EXCEPT the pending discarded tile ──
            drawBoardLayers(batch, recDiscardTypes, drawOutlines = false, filter = isNonDiscardTile)
            sceneMotion.handoffFx.draw(batch, drawer)
            anchors.recordLiveWall(
                cx = wallCx,
                cy = wallCy,
                w = layout.handW * LiveWallMarker.TILE_SCALE,
                h = layout.handH * LiveWallMarker.TILE_SCALE,
            )
            sceneMotion.liveWallMarker.render(
                batch,
                view.liveWallSize,
                wallCx,
                wallCy,
                layout.handW,
                layout.handH,
                alpha = sceneMotion.handoffFx.markerAlpha,
                highlight = highlightLiveWall && sceneMotion.handoffFx.markerAlpha > 0.4f,
                labelScale = layout.chromeScale,
            )
            drawBoardLayers(batch, recDiscardTypes, drawSettled = false, drawFlying = true, drawOutlines = false, filter = isNonDiscardTile)
            drawBoardLayers(
                batch,
                recDiscardTypes,
                drawSettled = true,
                drawFlying = true,
                drawTiles = false,
                drawOutlines = true,
                filter = isNonDiscardTile,
            )

            // ── Pass 2: Render connector curve OVER all other tiles ──
            if (hasWinCurve) {
                val winTileH = layout.handH * 0.72f
                val winStyle = ConnectorCurveDrawer.CurveStyle.forWinOnDiscard(
                    winnerSeat = view.winnerSeat,
                    winSource = view.winSource,
                    playerSeat = view.mySeat,
                )
                winCurveDrawer.drawArc(
                    batch = batch,
                    x0 = seats.pendingDiscardX,
                    y0 = seats.pendingDiscardY,
                    x1 = seats.winnerHandAnchorX,
                    y1 = seats.winnerHandAnchorY,
                    centerRefX = screenW * 0.5f,
                    centerRefY = layout.feltCenterY,
                    style = winStyle,
                    overrideThickness = max(2.5f, winTileH * 0.08f),
                )
            } else if (hasClaimCurve) {
                // Start at the row's *parked* center: the connector has to follow
                // a claim row the player moved (see ClaimActionPanel.parkX).
                val startX = screenW * 0.5f + claimPanel.parkX
                val startY = anchorY + claimPanel.parkY
                val chordLen = hypot(seats.pendingDiscardX - startX, seats.pendingDiscardY - startY)
                val tableCx = screenW * 0.5f
                val tableCy = anchorY + chordLen * 0.5f
                winCurveDrawer.drawArc(
                    batch = batch,
                    x0 = startX,
                    y0 = startY,
                    x1 = seats.pendingDiscardX,
                    y1 = seats.pendingDiscardY,
                    centerRefX = tableCx,
                    centerRefY = tableCy,
                    style = ConnectorCurveDrawer.CurveStyle.CLAIM_DISCARD,
                    overrideThickness = max(2f, panelTileH * 0.07f),
                )
            }

            // ── Pass 3: Render the pending discarded tile ON TOP OF the curve ──
            drawBoardLayers(
                batch,
                recDiscardTypes,
                drawSettled = true,
                drawFlying = true,
                drawTiles = true,
                drawOutlines = true,
                filter = isDiscardTile,
            )
        } else {
            // Settled hands → residual wall FX → marker → in-flight draws →
            // outlines last so a neighbor tile cannot cover the stroke.
            drawBoardLayers(batch, recDiscardTypes, drawOutlines = false)
            sceneMotion.handoffFx.draw(batch, drawer)
            anchors.recordLiveWall(
                cx = wallCx,
                cy = wallCy,
                w = layout.handW * LiveWallMarker.TILE_SCALE,
                h = layout.handH * LiveWallMarker.TILE_SCALE,
            )
            sceneMotion.liveWallMarker.render(
                batch,
                view.liveWallSize,
                wallCx,
                wallCy,
                layout.handW,
                layout.handH,
                alpha = sceneMotion.handoffFx.markerAlpha,
                highlight = highlightLiveWall && sceneMotion.handoffFx.markerAlpha > 0.4f,
                labelScale = layout.chromeScale,
            )
            drawBoardLayers(batch, recDiscardTypes, drawSettled = false, drawFlying = true, drawOutlines = false)
            drawBoardLayers(
                batch,
                recDiscardTypes,
                drawSettled = true,
                drawFlying = true,
                drawTiles = false,
                drawOutlines = true,
            )
        }

        val safe = layout.safeInsets
        for ((seat, side, alongCenter) in seats.metas) {
            val seatView = view.seats[seat]
            val safeInset = when (side) {
                SeatSide.Left -> safe.left
                SeatSide.Right -> safe.right
                // The Opposite label keeps its own gutter below the portrait HUD
                // band, not the bare safe top the band hangs from.
                SeatSide.Opposite -> layout.oppositeGutterTop
                SeatSide.Bottom -> safe.bottom
            }
            seatLabels.draw(
                batch = batch,
                windTile = seatView.seatWindTile,
                // Turn holder, not the seat currently deciding on a claim
                // ([TableViewState.activeSeat]).
                active = seat == view.activeSeat,
                seat = seat,
                side = side,
                screenW = screenW,
                screenH = screenH,
                edgeInset = layout.edgeInsetFor(side),
                alongCenter = alongCenter,
                handH =
                    if (side == SeatSide.Bottom) layout.humanMetrics.handTileH else layout.handH,
                tileGap = layout.tileGap,
                seatScores = inputs.seatScores,
                humanSeat = inputs.humanSeat,
                safeInset = safeInset,
                bottomReserve = layout.bottomLabelReserve,
                // On a landscape Android window the human's gutter went to the
                // tiles, so its label floats above the row instead of sitting in
                // a gutter that no longer exists (or hanging below the row and
                // cropping at the screen bottom).
                aboveRow = if (side == SeatSide.Bottom && layout.humanLabelAbove) {
                    // Right-align with the row as it is really laid out: the last
                    // meld tile when melds are open, else the parked draw slot
                    // (even while only reserved) or the last hand tile. A wide
                    // window can leave the height-capped row short of the band, so
                    // the nominal band edge is not where the tiles end.
                    val rightX = seats.humanRightmostTileX.takeUnless { it.isNaN() }
                        ?: layout.humanLabelRightX
                    SeatLabelDrawer.AboveRow(
                        rightX = rightX,
                        rowEdgeY = layout.humanRowTopY,
                        // The width budget stays the band's, not the measured edge's:
                        // a half-dealt row is narrow, but the label has the whole
                        // strip above the row to itself and must not be squeezed
                        // (and re-ellipsized) as the hand fills.
                        maxWidth = layout.humanLabelWidthBudget,
                    )
                } else {
                    null
                },
            )
        }

        val parkArea = layout.parkBounds
        if (humanChoices != null) {
            claimPanel.render(
                batch = batch,
                view = view,
                choices = humanChoices,
                screenW = screenW,
                screenH = screenH,
                anchorY = anchorY,
                tileH = panelTileH,
                tileAspect = tileAspect,
                pointerWorldX = hoverX,
                pointerWorldY = hoverY,
                recommended = if (inputs.hintsEnabled) recChoices else emptyList(),
                mcHintArms = if (inputs.hintsEnabled && live) mcHintArms else emptyList(),
                omniscientHintArms = if (inputs.hintsEnabled && live) omniscientHintArms else emptyList(),
                discardedTileX = Float.NaN,
                discardedTileY = Float.NaN,
                interactive = live,
                decisionTimeLeftMs = decisionTimeLeftMs,
                decisionSlackMs = decisionSlackMs,
                decisionBaseMs = decisionBaseMs,
                preparing = decisionPreparing,
                bounds = parkArea,
            )
        } else {
            claimPanel.clear()
        }

        val handHits = pointerState.handHits
        if (inputs.hintsEnabled && live) {
            if (omniscientHintArms.isNotEmpty()) {
                OmniscientHintLabels.drawAboveHands(
                    batch = batch,
                    arms = omniscientHintArms,
                    hits = handHits,
                    glyphLayout = glyphLayout,
                ) { hit ->
                    when {
                        hit.visualId == pointerState.pressedVisualId -> hit.worldY + hit.h * 0.5f
                        hit.visualId == pointerState.hoveredVisualId ->
                            hit.worldY + hit.h * (hoverLiftFraction + 0.5f * hoverScale)
                        hit.tileType in recDiscardTypes ->
                            hit.worldY + hit.h * (hoverLiftFraction * 0.85f + 0.5f * 1.05f)
                        else -> hit.worldY + hit.h * 0.5f
                    }
                }
            } else {
                McHintLabels.drawAboveHands(batch, mcHintArms, handHits, glyphLayout)
            }
        }

        if (PatternlessNotice.isApplicable(view, inputs.allowChickenHands) && live) {
            val handCenterX = if (handHits.isNotEmpty()) {
                (handHits.minOf { it.worldX - it.w * 0.5f } + handHits.maxOf { it.worldX + it.w * 0.5f }) * 0.5f
            } else {
                screenW * 0.5f
            }
            val rowCenterY = if (seats.humanRowCenterY.isNaN()) {
                layout.humanEdgeInsetBottom
            } else {
                seats.humanRowCenterY
            }
            val handTop = if (seats.humanRowCenterY.isNaN()) {
                layout.humanRowTopY
            } else {
                rowCenterY + layout.humanMetrics.handTileH * 0.5f
            }
            val gap = if (inputs.hintsEnabled && (mcHintArms.isNotEmpty() || omniscientHintArms.isNotEmpty())) {
                Fonts.px(26f)
            } else {
                Fonts.px(10f)
            }
            PatternlessNotice.draw(
                batch = batch,
                font = font,
                handCenterX = handCenterX,
                bottomY = handTop + gap,
                screenW = screenW,
                scale = layout.chromeScale,
            )
        }

        if (inputs.hintsEnabled && live && view.isHumanInteractiveTurn) {
            hintButton.render(
                batch = batch,
                rowRightX = seats.humanRowRightX,
                rowCenterY = seats.humanRowCenterY,
                handH = layout.humanMetrics.handTileH,
                screenW = screenW,
                screenH = screenH,
                edgeInsetBottom = layout.humanEdgeInsetBottom,
                pointerWorldX = hoverX,
                pointerWorldY = hoverY,
                mode = when (hintUi) {
                    HintUi.Off -> HintButtonOverlay.Mode.Idle
                    is HintUi.Active -> HintButtonOverlay.Mode.Active
                    is HintUi.Exhausted -> HintButtonOverlay.Mode.Exhausted
                },
                metricText = if (omniscientHintArms.isNotEmpty()) {
                    OmniscientHintLabels.formatEvalsPerSec(omniscientEvalsPerSec)
                } else {
                    null
                },
                bounds = parkArea,
            )
        }

        if (showTurnStatus) {
            TurnStatusBanner.draw(
                batch = batch,
                font = font,
                view = view,
                screenW = screenW,
                humanSeat = inputs.humanSeat,
                humanDiscarding = humanDiscarding,
                humanClaiming = showClaimPanel,
                // Bottom-anchored above the wall count, capped by the opposite
                // hand's inner edge. Both are table geometry, so the banner never
                // has to re-derive them; the count may be covered by the card
                // backs above it, so the landing point is the number's top, not
                // the stack's. Measured from where the marker really is
                // (feltCenterY), not the raw pane centre.
                wallCountTopY = sceneMotion.liveWallMarker.countTopY(wallCy, layout.handH, layout.chromeScale),
                feltTopY = screenH - layout.edgeInsetOpposite - layout.handH,
                labelScale = layout.chromeScale,
                decisionTimeLeftMs = decisionTimeLeftMs,
                decisionSlackMs = decisionSlackMs,
                decisionBaseMs = decisionBaseMs,
                decisionPreparing = decisionPreparing,
                connectionStatus = connectionStatus,
                feedback = statusFeedback,
                shutdownPhase = shutdownPhase,
                shutdownRemainingMs = shutdownRemainingMs,
                shutdownMessage = shutdownMessage,
            )
        }
        return layout
    }

    /**
     * Transient hover/hold overlays ([TouchTileMagnifier] and [OmniscientBreakdownPopup]).
     *
     * Painted as a separate pass after board HUD chrome ("Patternless OK", hand
     * counter, menu button) so floating hover popups are never covered by felt HUD
     * labels while still letting parked HINT / claim controls stay behind that HUD.
     */
    fun renderHoverOverlays(
        batch: SpriteBatch,
        layout: TableLayout,
        inputs: TableRenderInputs,
        pointerWorldX: Float = Float.NaN,
        pointerWorldY: Float = Float.NaN,
    ) {
        val screenW = layout.screenW
        val screenH = layout.screenH
        val live = interact == TableInteract.Play
        val hoverX = if (live) pointerWorldX else Float.NaN
        val hoverY = if (live) pointerWorldY else Float.NaN

        val hoveredHand = pointerState.hoveredHand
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
                    // The grown Android-landscape row is already large; the loupe
                    // and its wait row must not scale with it (see
                    // TouchTileMagnifier.ENLARGED_SCALE).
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

        if (inputs.hintsEnabled && live && omniscientHintArms.isNotEmpty() &&
            !hoverX.isNaN() && !hoverY.isNaN()
        ) {
            val hoveredClaim = claimPanel.hoveredButtonHit()
            if (hoveredClaim != null) {
                val arm = omniscientHintArms.firstOrNull {
                    it.choice.kind == hoveredClaim.choice.kind &&
                        it.choice.payload == hoveredClaim.choice.payload
                }
                if (arm != null) {
                    OmniscientBreakdownPopup.draw(
                        batch = batch,
                        drawer = drawer,
                        arm = arm,
                        anchorX = hoveredClaim.cx,
                        anchorTopY = hoveredClaim.cy + hoveredClaim.h * 0.5f + Fonts.px(24f),
                        screenW = screenW,
                        screenH = screenH,
                        humanSeat = inputs.humanSeat,
                        tileAspect = tileAspect,
                        glyphLayout = glyphLayout,
                    )
                }
            } else if (hoveredHand != null) {
                val arm = omniscientHintArms.firstOrNull {
                    it.choice.kind == ChoiceKind.Discard && it.choice.payload == hoveredHand.tileType
                }
                if (arm != null) {
                    val baseTop = hoveredHand.worldY +
                        hoveredHand.h * (hoverLiftFraction + 0.5f * hoverScale)
                    val anchorTopY = if (!magnifierTopY.isNaN()) {
                        magnifierTopY
                    } else {
                        baseTop + Fonts.px(24f)
                    }
                    OmniscientBreakdownPopup.draw(
                        batch = batch,
                        drawer = drawer,
                        arm = arm,
                        anchorX = if (isTouch) pointerWorldX else hoveredHand.worldX,
                        anchorTopY = anchorTopY,
                        screenW = screenW,
                        screenH = screenH,
                        humanSeat = inputs.humanSeat,
                        tileAspect = tileAspect,
                        glyphLayout = glyphLayout,
                    )
                }
            }
        }
    }

    // ── Frame helpers ────────────────────────────────────────────────────────

    private fun refreshRecommendation(
        legalChoices: List<Choice>,
        isHumanInteractive: Boolean,
        hintsEnabled: Boolean,
    ) {
        if (!hintsEnabled || interact != TableInteract.Play || !isHumanInteractive) {
            hintUi = HintUi.Off
            mcHintArms = emptyList()
            omniscientHintArms = emptyList()
            omniscientEvalsPerSec = 0f
            return
        }
        val current = hintUi
        if (current is HintUi.Off && mcHintArms.isEmpty() && omniscientHintArms.isEmpty()) return

        if (mcHintArms.isNotEmpty()) {
            mcHintArms = mcHintArms.filter { arm ->
                legalChoices.any { it.kind == arm.choice.kind && it.payload == arm.choice.payload }
            }
            if (mcHintArms.isEmpty()) {
                hintUi = HintUi.Off
                return
            }
        }
        if (omniscientHintArms.isNotEmpty()) {
            omniscientHintArms = omniscientHintArms.filter { arm ->
                legalChoices.any { it.kind == arm.choice.kind && it.payload == arm.choice.payload }
            }
            if (omniscientHintArms.isEmpty()) {
                omniscientEvalsPerSec = 0f
                hintUi = HintUi.Off
                return
            }
        }

        if (current is HintUi.Off) return

        val source = current.highlightedChoices()
        val still = source.filter { rec ->
            legalChoices.any { it.kind == rec.kind && it.payload == rec.payload }
        }
        hintUi = when {
            still.isEmpty() -> HintUi.Off
            current is HintUi.Exhausted -> HintUi.Exhausted(still)
            else -> HintUi.Active(still)
        }
    }

    private fun drawBoardLayers(
        batch: SpriteBatch,
        recommendedTileTypes: Set<Int>,
        drawSettled: Boolean = true,
        drawFlying: Boolean = false,
        drawTiles: Boolean = true,
        drawOutlines: Boolean = true,
        filter: ((VisualTile) -> Boolean)? = null,
    ) {
        sceneMotion.board.draw(
            batch = batch,
            drawer = drawer,
            hoveredVisualId = pointerState.hoveredVisualId,
            recommendedTileTypes = recommendedTileTypes,
            readyDiscardTypes = readyDiscardTypes,
            hoverLiftFraction = hoverLiftFraction,
            hoverScale = hoverScale,
            pressedVisualId = pointerState.pressedVisualId,
            drawSettled = drawSettled,
            drawFlying = drawFlying,
            drawTiles = drawTiles,
            drawOutlines = drawOutlines,
            filter = filter,
        )
    }

    override fun dispose() {
        activeSeatTriangle.dispose()
        winCurveDrawer.dispose()
        claimPanel.dispose()
        uiChip.dispose()
        if (ownsAssets) assets.dispose()
    }
}

