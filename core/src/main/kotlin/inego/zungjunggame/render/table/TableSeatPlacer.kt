package inego.zungjunggame.render.table

import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.render.seats.PlayerAreaLayout
import inego.zungjunggame.render.seats.SeatSide
import inego.zungjunggame.render.tiles.DesiredSlot
import inego.zungjunggame.render.tiles.TileFocusGlow
import inego.zungjunggame.render.tiles.TilePose
import inego.zungjunggame.session.table.TableViewState
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Per-seat placement metadata needed by seat labels after tiles are laid out.
 */
data class SeatMeta(
    val seat: Int,
    val side: SeatSide,
    /** World position of the seat's row centre along its edge. */
    val alongCenter: Float,
)

/**
 * Measured world-space tile placements and derived anchors for one table state
 * inside a [TableLayout].
 */
data class SeatSlots(
    val metas: List<SeatMeta>,
    val desired: List<DesiredSlot>,
    /**
     * Absolute seat → its measured `minX, minY, maxX, maxY` over hand, drawn
     * slot and melds. Feeds [ActiveSeatFelt] so the panel wraps the tiles that
     * were actually laid out instead of a re-derived approximation of them.
     */
    val seatBounds: Map<Int, FloatArray> = emptyMap(),
    val pendingDiscardX: Float,
    val pendingDiscardY: Float,
    val humanRowCenterY: Float,
    /**
     * Right edge of the human's rightmost tile or slot — the last meld tile
     * when melds are open, else the parked draw slot (even while it is only
     * reserved) or the last hand tile. NaN when the human row laid nothing
     * out. The above-row seat label right-aligns to this, and the HINT button
     * rests on it, so a parked button keeps its place through a hand's draw
     * cycle: a 13-tile claim turn has no drawn tile, only the reservation.
     */
    val humanRightmostTileX: Float = Float.NaN,
    val winnerHandAnchorX: Float = Float.NaN,
    val winnerHandAnchorY: Float = Float.NaN,
)

/**
 * One frame's resolved table geometry: nominal [layout] plus the [seats]
 * placed inside it. Shared across motion, hit measurement, and paint so all
 * three phases agree on one geometry snapshot.
 */
data class TableFrameLayout(
    val layout: TableLayout,
    val seats: SeatSlots,
)

/**
 * Pure, GL-free seat slot placer: turns a [TableViewState] and [TableLayout]
 * into world-space [DesiredSlot]s, per-seat bounds, and discard/winner anchors.
 */
object TableSeatPlacer {
    fun place(
        view: TableViewState,
        layout: TableLayout,
        live: Boolean,
        revealedSeats: Set<Int> = emptySet(),
        boardHighlight: BoardHighlight = BoardHighlight.None,
        overlayLeaderActive: Boolean = false,
    ): SeatSlots {
        val screenW = layout.screenW
        val screenH = layout.screenH
        val humanDiscarding = view.isHumanDiscardTurn && live
        val winnerSeat = view.winnerSeat

        val seatMetas = ArrayList<SeatMeta>(NUM_PLAYERS)
        val desired = ArrayList<DesiredSlot>(80)
        // World bounds per absolute seat, over that seat's hand / drawn slot / melds
        // only. Measured from the placements themselves, so whatever the tiles end
        // up doing (fit scaling, melds, the parked draw) the box already matches.
        // Indexed by absolute seat; absent entry = that seat laid out nothing.
        val seatBounds = HashMap<Int, FloatArray>(NUM_PLAYERS)
        var pendingDiscardX = Float.NaN
        var pendingDiscardY = Float.NaN
        var humanRowCenterY = Float.NaN
        var winnerHandMinX = Float.POSITIVE_INFINITY
        var winnerHandMaxX = Float.NEGATIVE_INFINITY
        var winnerHandMinY = Float.POSITIVE_INFINITY
        var winnerHandMaxY = Float.NEGATIVE_INFINITY
        var winnerHandCount = 0

        for (relative in 0 until NUM_PLAYERS) {
            val seat = (view.mySeat + relative) % NUM_PLAYERS
            val side = SeatSide.forRelativeSeat(relative)
            val showFaces = relative == 0 || seat == winnerSeat || seat in revealedSeats
            val seatView = view.seats[seat]
            val river = seatView.river
            val (screenAlong, screenOrtho) = when (side) {
                SeatSide.Left, SeatSide.Right -> screenH to screenW
                SeatSide.Bottom, SeatSide.Opposite -> screenW to screenH
            }
            // A longer-side row lives between the two hands that face it. Its
            // budget is that band — the hands' inner edges — not the edge minus
            // the *taller* of the two insets at both ends: the bottom inset
            // must only hold back the bottom end, never shorten the row at the
            // top as well.
            val (nearEdge, farEdge) = when (side) {
                SeatSide.Left, SeatSide.Right ->
                    layout.humanRowTopY to
                        (screenH - layout.edgeInsetOpposite - layout.handH * 0.5f)
                SeatSide.Bottom, SeatSide.Opposite ->
                    (layout.edgeInsetLeft + layout.handH * 0.5f) to
                        (screenW - layout.edgeInsetRight - layout.handH * 0.5f)
            }
            val span = PlayerAreaLayout.availableAlongEdgeSpan(
                screenAlong = screenAlong,
                screenOrtho = screenOrtho,
                nearEdge = nearEdge,
                farEdge = farEdge,
                pad = if (side == SeatSide.Bottom) layout.humanAlongEdgePad else layout.alongEdgePad,
                // A vertical seat shares its edge with the tutorial coach's
                // Back / Next band; the bottom hand does not, so only the
                // left/right rows keep that chrome clear.
                alongFloor = when (side) {
                    SeatSide.Left, SeatSide.Right -> layout.bottomLabelReserve
                    SeatSide.Bottom, SeatSide.Opposite -> 0f
                },
            )
            seatMetas += SeatMeta(seat, side, span.center)
            val edgeInset = layout.edgeInsetFor(side)
            val placements = PlayerAreaLayout.layoutFittingAlongEdge(
                seatView = seatView,
                showHandFaces = showFaces,
                // The human row may be taller than the felt rows (the reclaimed
                // bottom gutter), so it brings its own metrics; the side rivers
                // may take a fourth row where the felt is deep enough for one.
                metrics = when (side) {
                    SeatSide.Bottom -> layout.humanMetrics
                    SeatSide.Left, SeatSide.Right -> layout.sideMetrics
                    SeatSide.Opposite -> layout.metrics
                },
                maxHalfSpan = span.half,
                ownerSeat = seat,
                handSelectable = relative == 0 && humanDiscarding,
            )
            val isWinDiscarder = view.handScore > 0 &&
                view.winSource in 0 until NUM_PLAYERS &&
                view.winnerSeat in 0 until NUM_PLAYERS &&
                view.winSource != view.winnerSeat &&
                seat == view.winSource
            val pendingRiverIndex =
                if ((view.isPendingDiscard || isWinDiscarder) &&
                    (seat == view.lastDiscarder || isWinDiscarder) &&
                    river.isNotEmpty()
                ) {
                    val byType = river.indexOfLast { it == view.lastDiscarded }
                    if (byType >= 0) byType else river.lastIndex
                } else {
                    -1
                }
            val pendingDiscardGlow = pendingRiverIndex >= 0
            val winOnDiscardGlow =
                pendingDiscardGlow &&
                    view.handScore > 0 &&
                    view.lastDiscarded in 0 until NUM_TILE_TYPES
            for (p in placements) {
                val (wx, wy) = side.localToWorld(
                    p.lx, p.ly, screenW, screenH, edgeInset, span.center,
                )
                val rot = side.rotationDeg + p.rotationOffsetDeg
                val riverGlow =
                    pendingDiscardGlow &&
                        p.region == PlayerAreaLayout.Region.River &&
                        p.regionIndex == pendingRiverIndex
                if (p.region != PlayerAreaLayout.Region.River) {
                    // World AABB of the rotated tile, so a sideways claim tile inside
                    // a meld widens the seat's area by the amount it really occupies.
                    // The empty draw reservation is included: it is the slot the area
                    // is defined by, and it is not a tile to reconcile below.
                    val rad = Math.toRadians((rot % 360f).toDouble())
                    val cos = abs(cos(rad)).toFloat()
                    val sin = abs(sin(rad)).toFloat()
                    val halfX = (p.w * 0.5f) * cos + (p.h * 0.5f) * sin
                    val halfY = (p.w * 0.5f) * sin + (p.h * 0.5f) * cos
                    val box = seatBounds[seat]
                    if (box == null) {
                        seatBounds[seat] = floatArrayOf(
                            wx - halfX,
                            wy - halfY,
                            wx + halfX,
                            wy + halfY,
                        )
                    } else {
                        box[0] = min(box[0], wx - halfX)
                        box[1] = min(box[1], wy - halfY)
                        box[2] = max(box[2], wx + halfX)
                        box[3] = max(box[3], wy + halfY)
                    }
                }
                // The HINT button's rest pose is the row's right edge
                // ([SeatSlots.humanRightmostTileX]), so only the centerline is
                // gathered here.
                if (relative == 0 && p.region != PlayerAreaLayout.Region.River) {
                    humanRowCenterY = wy
                }
                if (p.emptyDrawReservation) continue
                if (riverGlow) {
                    pendingDiscardX = wx
                    pendingDiscardY = wy
                }
                if (seat == winnerSeat && p.region != PlayerAreaLayout.Region.River) {
                    winnerHandMinX = min(winnerHandMinX, wx - p.w * 0.5f)
                    winnerHandMaxX = max(winnerHandMaxX, wx + p.w * 0.5f)
                    winnerHandMinY = min(winnerHandMinY, wy - p.h * 0.5f)
                    winnerHandMaxY = max(winnerHandMaxY, wy + p.h * 0.5f)
                    winnerHandCount++
                }
                val focusGlow = when {
                    riverGlow && winOnDiscardGlow -> TileFocusGlow.WinDiscard
                    seat == winnerSeat &&
                        p.region != PlayerAreaLayout.Region.River -> TileFocusGlow.WinHand
                    riverGlow -> TileFocusGlow.Soft
                    p.isDrawnSlot -> TileFocusGlow.Soft
                    else -> TileFocusGlow.None
                }
                val hit = boardHighlight.match(
                    human = relative == 0,
                    region = p.region,
                    tileType = p.tileType,
                    pendingDiscard = riverGlow,
                    open = p.open,
                )
                val tutorialOutline = when {
                    hit == null -> TileFocusGlow.None
                    (hit.glow == TileFocusGlow.Prompt || hit.glow == TileFocusGlow.Secondary) && overlayLeaderActive ->
                        TileFocusGlow.None
                    else -> hit.glow
                }
                desired += DesiredSlot(
                    pose = TilePose(wx, wy, rot, p.w, p.h, open = p.open),
                    tileType = p.tileType,
                    seatIndex = seat,
                    slotKey = slotKeyFor(seat, p),
                    selectableHand = p.selectableHand,
                    isDrawnSlot = p.isDrawnSlot,
                    focusGlow = focusGlow,
                    tutorialOutline = tutorialOutline,
                    tutorialGroupKey =
                        if (tutorialOutline == TileFocusGlow.None || hit == null) 0
                        else hit.groupIndex,
                )
            }
        }

        // The label above the human row right-aligns to the row's real edge, not
        // the nominal band: the rightmost meld tile when melds are open, else the
        // parked draw slot (even while only reserved), else the last hand tile.
        // [seatBounds] already measured exactly that extent, rotation included.
        val humanRightmostTileX = seatBounds[view.mySeat]?.get(2) ?: Float.NaN

        val (winnerHandAnchorX, winnerHandAnchorY) = if (winnerHandCount > 0 && winnerSeat in 0 until NUM_PLAYERS) {
            val relWinner = (winnerSeat - view.mySeat + NUM_PLAYERS) % NUM_PLAYERS
            val winSide = SeatSide.forRelativeSeat(relWinner)
            val midX = (winnerHandMinX + winnerHandMaxX) * 0.5f
            val midY = (winnerHandMinY + winnerHandMaxY) * 0.5f
            when (winSide) {
                SeatSide.Bottom -> midX to winnerHandMaxY
                SeatSide.Opposite -> midX to winnerHandMinY
                SeatSide.Left -> winnerHandMaxX to midY
                SeatSide.Right -> winnerHandMinX to midY
            }
        } else {
            Float.NaN to Float.NaN
        }

        return SeatSlots(
            metas = seatMetas,
            desired = desired,
            seatBounds = seatBounds,
            pendingDiscardX = pendingDiscardX,
            pendingDiscardY = pendingDiscardY,
            humanRowCenterY = humanRowCenterY,
            humanRightmostTileX = humanRightmostTileX,
            winnerHandAnchorX = winnerHandAnchorX,
            winnerHandAnchorY = winnerHandAnchorY,
        )
    }
}
