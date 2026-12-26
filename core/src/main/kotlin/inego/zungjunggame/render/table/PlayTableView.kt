package inego.zungjunggame.render.table

import com.badlogic.gdx.graphics.g2d.GlyphLayout
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.utils.Disposable
import inego.zungjunggame.engine.Choice
import inego.zungjunggame.render.assets.TileAssets
import inego.zungjunggame.render.claim.ClaimActionPanel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.hint.HintButtonOverlay
import inego.zungjunggame.render.seats.SeatLabelDrawer
import inego.zungjunggame.render.tiles.TileDrawer
import inego.zungjunggame.render.ui.ParkChromeGroup
import inego.zungjunggame.render.ui.ParkRelease
import inego.zungjunggame.render.ui.ParkableChrome
import inego.zungjunggame.render.ui.UiChip
import inego.zungjunggame.session.table.TableViewState
import inego.zungjunggame.ui.GestureSurface

/** The board's current input boxes, all measured on demand from the table's state. */
data class BoardHitBoxes(
    val hand: List<HandHit>,
    val claim: List<ClaimActionPanel.ButtonHit>,
    val hint: HintButtonOverlay.Hit?,
    val study: List<inego.zungjunggame.render.hint.StudyCell> = emptyList(),
    val felt: FeltChrome? = null,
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
    private val renderer = TableRenderer(
        drawer = drawer,
        glyphLayout = glyphLayout,
        activeSeatTriangle = activeSeatTriangle,
        winCurveDrawer = winCurveDrawer,
        seatLabels = seatLabels,
        claimPanel = claimPanel,
        hintButton = hintButton,
        sceneMotion = sceneMotion,
        pointerState = pointerState,
        anchors = anchors,
    )

    /**
     * Board chrome the player can drag out of the way: study, HINT and the
     * claim/action row, in tap order so the topmost block gets the press.
     */
    private val parkChrome = ParkChromeGroup(
        listOf(hintButton.study, hintButton, claimPanel),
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

    /** Hint motion needs repaints even on an idle board, but never delays play via [isAnimating]. */
    fun needsFrames(): Boolean =
        hintButton.isSliding() || sceneMotion.needsFrames(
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
        val hoverBoard = live && !hintButton.study.blocksHover(pointerX, pointerY)
        pointerState.updateFromBoard(
            board = sceneMotion.board,
            pointerWorldX = if (hoverBoard) pointerX else Float.NaN,
            pointerWorldY = if (hoverBoard) pointerY else Float.NaN,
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
                rowRightX = seats.humanRightmostTileX,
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
        val study = if (hint != null) hintButton.study.layout(
            inputs.hints, layout, hoveredChoiceForHint(), hintHit = hint, pointerX = pointerX, pointerY = pointerY,
        ) else emptyList()
        return BoardHitBoxes(pointerState.handHits.toList(), claim, hint, study, layout.feltChrome())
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
    // Taps stay unconsumed so the HINT / claim hit regions still resolve,
    // even when the release also reports a new HINT position.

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
    fun restoreParkedChrome(
        hintX: Float,
        hintY: Float,
        claimX: Float,
        claimY: Float,
        studyX: Float = 0f,
        studyY: Float = 0f,
    ) {
        if (parkChrome.parking) return
        hintButton.setPark(hintX, hintY)
        claimPanel.setPark(claimX, claimY)
        hintButton.study.setPark(studyX, studyY)
    }

    private fun clearHover() {
        pointerState.clearHover()
        // The chrome is being replaced (new hand / restored board): drop any
        // park press that was in flight over it. The parks themselves stay.
        parkChrome.cancelPark()
        claimPanel.clear()
        hintButton.clear()
        hintButton.study.clear()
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
        hintButton.advance(deltaSec)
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
     * @return the [TableLayout] painted for this frame, or null when [viewport] is empty.
     */
    fun render(
        batch: SpriteBatch,
        view: TableViewState,
        viewport: TableViewport,
        inputs: TableRenderInputs,
        status: TableStatusInputs = TableStatusInputs.Default,
        pointerWorldX: Float = Float.NaN,
        pointerWorldY: Float = Float.NaN,
    ): TableLayout? {
        if (!viewport.isValid) return null

        applyFrom(inputs)
        inputs.discardOrigin?.let { sceneMotion.preferDiscardOrigin(it) }
        claimPanel.clear()

        val live = interact == TableInteract.Play
        val frame = resolveFrameLayout(view, viewport, live)
        sceneMotion.ensureReconciledForRender(view, frame)

        val hoverBoard = live && !hintButton.study.blocksHover(pointerWorldX, pointerWorldY)
        val hoverX = if (hoverBoard) pointerWorldX else Float.NaN
        val hoverY = if (hoverBoard) pointerWorldY else Float.NaN
        pointerState.updateFromBoard(sceneMotion.board, hoverX, hoverY)
        if (overlayLeaderActive) {
            highlightedHandAnchor()?.visualId?.takeIf { it >= 0 }?.let { preferVisualForNextMatch(it) }
        }

        renderer.render(
            batch = batch,
            view = view,
            frame = frame,
            inputs = inputs,
            status = status,
            pointerWorldX = pointerWorldX,
            pointerWorldY = pointerWorldY,
            live = live,
            highlightLiveWall = highlightLiveWall,
            readyDiscardTypes = readyDiscardTypes,
            tileAspect = tileAspect,
            hoverLiftFraction = hoverLiftFraction,
            hoverScale = hoverScale,
        )
        return frame.layout
    }

    /**
     * Transient hover/hold overlays ([TouchTileMagnifier] and Omniscient breakdown popup).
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
        TableHoverOverlays.render(
            batch = batch,
            drawer = drawer,
            glyphLayout = glyphLayout,
            layout = layout,
            inputs = inputs,
            hoveredHand = pointerState.hoveredHand,
            hoveredClaim = claimPanel.hoveredButtonHit(),
            live = interact == TableInteract.Play,
            pointerWorldX = pointerWorldX,
            pointerWorldY = pointerWorldY,
            tileAspect = tileAspect,
            hoverLiftFraction = hoverLiftFraction,
            hoverScale = hoverScale,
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

