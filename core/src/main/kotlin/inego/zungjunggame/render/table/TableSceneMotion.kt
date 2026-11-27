package inego.zungjunggame.render.table

import inego.zungjunggame.render.tiles.SlotKey
import inego.zungjunggame.render.tiles.SlotKind
import inego.zungjunggame.render.tiles.TileBoard
import inego.zungjunggame.render.tiles.TileDrawer
import inego.zungjunggame.render.tiles.TilePose
import inego.zungjunggame.render.wallbuild.WallBuildHandoffFx
import inego.zungjunggame.render.wallbuild.WallBuildHandoffSnapshot
import inego.zungjunggame.session.table.DiscardOrigin
import inego.zungjunggame.session.table.TableViewState
import kotlin.math.PI
import kotlin.math.sin

/**
 * View-local animation and reconciliation state machine for [PlayTableView].
 *
 * Owns the animated board primitives ([TileBoard], [LiveWallMarker],
 * [WallBuildHandoffFx], [ActiveSeatSweep]), consume-once [TableApply] hand
 * transitions, resize/restore snap, deal stagger, prompt outline pulse, and
 * [claimPanelLatched].
 */
internal class TableSceneMotion(
    drawer: TileDrawer,
) {
    val board: TileBoard = TileBoard()
    val liveWallMarker: LiveWallMarker = LiveWallMarker(drawer)
    val activeSeatSweep: ActiveSeatSweep = ActiveSeatSweep()
    val handoffFx: WallBuildHandoffFx = WallBuildHandoffFx()

    /**
     * Once the board is fully idle on a human claim turn, keep the claim panel
     * visible even if a later reconcile briefly restarts a micro-animation.
     * Cleared when the human is no longer deciding a claim.
     */
    var claimPanelLatched: Boolean = false
        private set

    /** True when this frame's tile reconcile has already run via [onMotionPhase]. */
    private var motionReconciled: Boolean = false

    /**
     * Last consume-once [TableApply.id] this widget applied. Empty until the
     * first non-none apply.
     */
    private var lastApplyId: String = ""

    /**
     * When true, the next reconcile treats all spawns as a fresh deal
     * (5 ms stagger from the wall marker). Set by [resetForNewHand].
     */
    private var pendingDealStagger: Boolean = false

    /**
     * When true, the next reconcile snaps every tile to its target after reconcile
     * (no flight from the wall marker). Used when the board rematerializes an
     * existing position — a restored save, or a running online table that was
     * just joined — so the board appears as it was, not as a fresh deal.
     */
    private var pendingSnapLayout: Boolean = false

    /** Last layout viewport size; used to snap tiles on resize instead of flying. */
    private var lastLayoutW: Float = -1f
    private var lastLayoutH: Float = -1f

    /** Elapsed time while a Prompt group is active; drives the outline pulse. */
    private var highlightPulseSec: Float = 0f

    val moveDurationSec: Float get() = board.moveDurationSec

    /**
     * True while any tile is still easing (deal stagger, draw, discard flight, etc.).
     * AI should not apply the next decision until this is false.
     */
    fun isAnimating(): Boolean = board.isBusy()

    /**
     * True while a present is still owed: tiles in flight, the wall handoff,
     * the live-wall shift, the active-seat sweep, or a prompt outline pulse.
     *
     * The active-seat label used to be a fourth source, and it was why the board
     * never settled: a seat is *always* active, so a label that animated made
     * [inego.zungjunggame.features.board.BoardComponent] ask for a frame on every
     * present, and the picture only advanced when unrelated input happened to
     * deliver one. The label is static now — one size, ink only — and the turn is
     * carried by [ActiveSeatSweep] and the felt panel.
     * [ActiveSeatSweep] is included because a turn onto a new seat is finite: once
     * the panel has landed, a settled board stops. It is not part of [isAnimating],
     * so tiles and bots do not wait for it.
     *
     * The live-wall stack is the same kind of finite motion. A take's flight is
     * treated as finished a few milliseconds early, and the card stepping into
     * the front slot is still on its last sample then. That sample has to ask
     * for its own present: once the flight has reported done, nothing else will.
     */
    fun needsFrames(
        hasPromptHighlight: Boolean,
        overlayLeaderActive: Boolean,
    ): Boolean =
        isAnimating() ||
            liveWallMarker.isShifting() ||
            handoffFx.isRunning() ||
            activeSeatSweep.isTurning() ||
            (hasPromptHighlight && !overlayLeaderActive)

    /**
     * Consume a new [TableApply] once and return the applied kind, or
     * [TableApplyKind.None] when the apply is empty or already consumed.
     */
    fun consumeApply(apply: TableApply): TableApplyKind {
        if (apply.id.isEmpty() || apply.kind == TableApplyKind.None || apply.id == lastApplyId) {
            return TableApplyKind.None
        }
        lastApplyId = apply.id
        when (apply.kind) {
            TableApplyKind.Reset -> resetForNewHand()
            TableApplyKind.Restored -> prepareRestoredHand()
            TableApplyKind.WallHandoff -> prepareWallBuildHandoff(
                snapshot = apply.wallHandoff ?: WallBuildHandoffSnapshot.EMPTY,
                humanSeat = apply.humanSeat,
            )
            TableApplyKind.None -> return TableApplyKind.None
        }
        return apply.kind
    }

    fun resetHighlightPulse() {
        highlightPulseSec = 0f
        board.promptPulse = 0f
    }

    /**
     * Reset board motion for a new hand so the next reconcile spawns tiles
     * from the wall marker with deal stagger.
     */
    fun resetForNewHand() {
        board.clear()
        liveWallMarker.reset()
        handoffFx.clear()
        pendingDealStagger = true
        pendingSnapLayout = false
        claimPanelLatched = false
        motionReconciled = false
        activeSeatSweep.snap()
        resetHighlightPulse()
    }

    /**
     * Reset board motion for rematerializing an existing position — a restored
     * save, or the first view of an online table that was already running. Next
     * reconcile places tiles at their layout targets immediately (no deal flight).
     */
    fun prepareRestoredHand() {
        board.clear()
        liveWallMarker.reset()
        board.moveDurationSec = 0.3f
        handoffFx.clear()
        pendingDealStagger = false
        pendingSnapLayout = true
        claimPanelLatched = false
        motionReconciled = false
        activeSeatSweep.snap()
    }

    /**
     * Seed hand tiles at diagram poses, ease to live layout, and run residual
     * wall FX (dead fade + live collapse → marker). [humanSeat] controls which
     * seat is open/selectable.
     */
    fun prepareWallBuildHandoff(
        snapshot: WallBuildHandoffSnapshot,
        humanSeat: Int,
        wallCx: Float = Float.NaN,
        wallCy: Float = Float.NaN,
    ) {
        board.clear()
        liveWallMarker.reset()
        handoffFx.clear()
        pendingDealStagger = false
        pendingSnapLayout = false
        claimPanelLatched = false
        motionReconciled = false
        activeSeatSweep.snap()
        val hands = snapshot.hands
        if (hands.isEmpty()) {
            pendingSnapLayout = true
            return
        }
        val seeds = hands.map { t ->
            val open = t.seat == humanSeat
            TileBoard.SeededTile(
                pose = TilePose(
                    x = t.cx,
                    y = t.cy,
                    rotationDeg = t.rot,
                    w = t.w,
                    h = t.h,
                    open = open,
                ),
                tileType = t.tileType,
                seatIndex = t.seat,
                slotKey = SlotKey(
                    kind = SlotKind.Hand,
                    seat = t.seat,
                    index = t.handIndex,
                ),
                selectableHand = open,
            )
        }
        board.seedAtPoses(seeds)
        // Slightly longer ease so diagram → table handoff reads as continuous.
        board.moveDurationSec = WallBuildHandoffFx.DURATION_SEC
        handoffFx.start(snapshot, wallCx, wallCy)
    }

    /** Advance current→target motion, handoff FX, and the prompt outline pulse. */
    fun advance(
        deltaSec: Float,
        hasPromptHighlight: Boolean,
        overlayLeaderActive: Boolean,
    ) {
        motionReconciled = false
        board.advance(deltaSec)
        activeSeatSweep.advance(deltaSec)
        liveWallMarker.advance(deltaSec, board.moveDurationSec)
        if (hasPromptHighlight && !overlayLeaderActive && deltaSec > 0f) {
            highlightPulseSec += deltaSec
            board.promptPulse =
                (0.5f + 0.5f * sin(highlightPulseSec * PI.toFloat() * 2f / 1.15f))
                    .coerceIn(0f, 1f)
        } else {
            resetHighlightPulse()
        }
        if (handoffFx.advance(deltaSec)) {
            board.moveDurationSec = 0.3f
        }
    }

    /**
     * Prefer this visual for the next discard→river match (human click).
     * Cleared automatically after the following reconcile.
     */
    fun preferVisualForNextMatch(visualId: Int) {
        board.preferredVisualId = visualId
    }

    /**
     * Prefer this discard origin slot for the next discard→river match (opponent / network).
     * Cleared automatically after the following reconcile.
     */
    fun preferDiscardOrigin(origin: DiscardOrigin) {
        board.preferredDiscardOrigin = origin.toSlotKey()
    }

    fun onEmptyMotionPhase() {
        claimPanelLatched = false
        motionReconciled = false
    }

    fun onMotionPhase(view: TableViewState, frame: TableFrameLayout) {
        reconcile(view, frame)
        motionReconciled = true
    }

    fun ensureReconciledForRender(view: TableViewState, frame: TableFrameLayout) {
        val wasMotionReconciled = motionReconciled
        motionReconciled = false
        if (!wasMotionReconciled) {
            reconcile(view, frame)
        }
    }

    private fun reconcile(
        view: TableViewState,
        frame: TableFrameLayout,
    ) {
        val layout = frame.layout
        val screenW = layout.screenW
        val screenH = layout.screenH
        val wallCx = screenW * 0.5f
        val wallCy = layout.feltCenterY
        board.wallSpawnPose = TilePose(
            x = wallCx,
            y = wallCy,
            rotationDeg = 0f,
            w = layout.handW,
            h = layout.handH,
            open = false,
        )
        // One tile leaving the wall starts as the stack's front card.
        board.wallDeparturePose = if (liveWallMarker.willDepartOne(view.liveWallSize)) {
            TilePose(
                x = wallCx,
                y = wallCy,
                rotationDeg = 0f,
                w = layout.handW * LiveWallMarker.TILE_SCALE,
                h = layout.handH * LiveWallMarker.TILE_SCALE,
                open = false,
            )
        } else {
            null
        }
        handoffFx.retargetToCenter(wallCx, wallCy)

        val dealStagger = pendingDealStagger
        pendingDealStagger = false
        board.reconcile(frame.seats.desired, dealStagger = dealStagger)
        liveWallMarker.sync(view.liveWallSize, board.wallSpawnCount)
        applySnapIfNeeded(screenW, screenH)

        if (!view.isHumanClaimTurn) {
            claimPanelLatched = false
        } else if (!board.isBusy()) {
            claimPanelLatched = true
        }
    }

    private fun applySnapIfNeeded(screenW: Float, screenH: Float) {
        val sizeChanged =
            lastLayoutW >= 0f && (screenW != lastLayoutW || screenH != lastLayoutH)
        lastLayoutW = screenW
        lastLayoutH = screenH
        val snap = pendingSnapLayout || sizeChanged
        pendingSnapLayout = false
        if (snap) {
            board.snapAllToTargets()
            activeSeatSweep.snap()
        }
    }
}

/**
 * Maps the session-owned [DiscardOrigin] onto the render table's slot vocabulary.
 * A negative slot is the [DiscardOrigin.DRAWN] sentinel.
 */
internal fun DiscardOrigin.toSlotKey(): SlotKey =
    if (slot < 0) {
        SlotKey(SlotKind.Drawn, seat, 0)
    } else {
        SlotKey(SlotKind.Hand, seat, slot)
    }
