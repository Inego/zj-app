package inego.zungjunggame.render.table

import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.input.InputProfile
import inego.zungjunggame.render.tiles.TileBoard

/**
 * Per-frame pointer hit and hover state over the board's live tiles.
 *
 * Tracks the selectable human hand hit boxes, the hovered/pressed visual ids,
 * and the hovered tile type that lights matching faces across the board.
 */
internal class TablePointerState {
    /** World-space hit boxes for the human's selectable hand tiles (measured on demand). */
    private val handHitsBuffer = ArrayList<HandHit>(16)

    val handHits: List<HandHit> get() = handHitsBuffer

    /** Index into [handHits] under the pointer, or -1. */
    var hoveredHandIndex: Int = -1
        private set

    /** Visual id under the pointer among selectable hand tiles, or -1. */
    var hoveredVisualId: Int = -1
        private set

    /**
     * The hand tile under a held finger while the touch loupe shows its face
     * above the finger; -1 on desktop or when nothing is pressed. That board
     * copy fades and stays at its row pose (no hover lift), so the magnified
     * face is the one the eye reads.
     */
    var pressedVisualId: Int = -1
        private set

    /**
     * Tile type of the visible tile under the pointer — any region, any seat,
     * any turn — or -1. Drives the [inego.zungjunggame.render.tiles.TileFocusGlow.Match] halo.
     */
    var hoveredMatchType: Int = -1
        private set

    val hoveredHand: HandHit? get() = handHitsBuffer.getOrNull(hoveredHandIndex)

    fun clearHover() {
        hoveredHandIndex = -1
        hoveredVisualId = -1
        pressedVisualId = -1
        hoveredMatchType = -1
    }

    fun updateFromBoard(
        board: TileBoard,
        pointerWorldX: Float,
        pointerWorldY: Float,
    ) {
        val previousId = hoveredVisualId
        handHitsBuffer.clear()
        for (info in board.buildHandHits()) {
            handHitsBuffer += info.toHandHit()
        }
        // One hit authority for the whole board: the topmost visible tile under the
        // pointer, whatever its region or whose turn it is.
        val hit = if (pointerWorldX.isNaN() || pointerWorldY.isNaN()) {
            null
        } else {
            board.hitAt(pointerWorldX, pointerWorldY)
        }
        // Only fill empty gaps for hover. Discard hit boxes stay at their exact tile bounds.
        hoveredHandIndex = when {
            hit == null -> gapHoverIndex(pointerWorldX, pointerWorldY, previousId)
            hit.selectableHand -> handHitsBuffer.indexOfFirst { it.visualId == hit.visualId }
            else -> -1
        }
        hoveredVisualId = hoveredHand?.visualId ?: -1
        // Keep the touch loupe and the faded tile underneath it in sync across gaps.
        pressedVisualId = if (hoveredHandIndex >= 0 && InputProfile.detect().usesPressHover) {
            hoveredVisualId
        } else {
            -1
        }
        // Light every other copy of the face under the pointer — own hand, own
        // melds, opponents' open melds, every river. Soft / Win halos keep priority.
        hoveredMatchType = hit?.tileType ?: hoveredHand?.tileType ?: -1
        if (hoveredMatchType >= 0) board.highlightMatches(hoveredMatchType)
    }

    /** Find the two facing edges in world space. Spawn order need not match hand order. */
    private fun gapHoverIndex(x: Float, y: Float, previousId: Int): Int {
        if (x.isNaN() || y.isNaN()) return -1
        var left = -1
        var right = -1
        var leftEdge = Float.NEGATIVE_INFINITY
        var rightEdge = Float.POSITIVE_INFINITY
        for (i in handHitsBuffer.indices) {
            val tile = handHitsBuffer[i]
            if (kotlin.math.abs(y - tile.worldY) > tile.h / 2) continue
            val end = tile.worldX + tile.w / 2
            val start = tile.worldX - tile.w / 2
            if (end < x && end > leftEdge) {
                left = i
                leftEdge = end
            }
            if (start > x && start < rightEdge) {
                right = i
                rightEdge = start
            }
        }
        if (left < 0 || right < 0) return -1
        val midpoint = (leftEdge + rightEdge) / 2
        return when {
            x < midpoint -> left
            x > midpoint -> right
            handHitsBuffer[right].visualId == previousId -> right
            else -> left
        }
    }

    fun hitAt(worldX: Float, worldY: Float, allowsHits: Boolean): HandHit? {
        if (!allowsHits) return null
        // Prefer later tiles (drawn slot is registered last among hand tiles).
        for (i in handHitsBuffer.lastIndex downTo 0) {
            if (handHitsBuffer[i].contains(worldX, worldY)) return handHitsBuffer[i]
        }
        return null
    }
}

/**
 * Resolves world-space tutorial and overlay anchors on the live board:
 * prompted hand tiles, the pending discard, the front live-wall tile, and
 * named `tile.N` / `river.last` / `wall.live` targets.
 */
internal class TableAnchors {
    private var lastLiveWall: HandHit? = null

    fun recordLiveWall(cx: Float, cy: Float, w: Float, h: Float) {
        lastLiveWall = if (w > 0f) {
            HandHit(
                worldX = cx,
                worldY = cy,
                w = w,
                h = h,
                tileType = -1,
                isDrawnSlot = false,
            )
        } else {
            null
        }
    }

    /** Front live-wall marker tile from the last render. */
    fun liveWall(): HandHit? = lastLiveWall

    /** Pending claim discard (accent play halo). Null when that tile is not on the board. */
    fun pendingDiscard(board: TileBoard): HandHit? = board.pendingDiscardHit()?.toHandHit()

    /**
     * World pose of the prompted hand tile (first match), for overlay chrome
     * drawn on top of board-overlay dim bands. Null when nothing is highlighted.
     * When that tile is hovered, matches [TileBoard] hover lift/scale so the
     * leader stays on the face. A tile held under the touch loupe is not lifted
     * (the loupe is the magnified copy), so its anchor is the row pose.
     */
    fun highlightedHand(
        pointer: TablePointerState,
        boardHighlight: BoardHighlight,
        hoverLiftFraction: Float,
        hoverScale: Float,
    ): HandHit? {
        val types = boardHighlight.handAnchorTypes()
        if (types.isEmpty()) return null
        val hit = pointer.handHits.firstOrNull { it.tileType in types } ?: return null
        if (hit.visualId != pointer.hoveredVisualId || hit.visualId == pointer.pressedVisualId) {
            return hit
        }
        return HandHit(
            worldX = hit.worldX,
            worldY = hit.worldY + hit.h * hoverLiftFraction,
            w = hit.w * hoverScale,
            h = hit.h * hoverScale,
            tileType = hit.tileType,
            isDrawnSlot = hit.isDrawnSlot,
            visualId = hit.visualId,
            slotIndex = hit.slotIndex,
        )
    }

    /**
     * World pose for a tutorial [targetId]: `river.last`, `wall.live`, or
     * `tile.N` (You copies, else the pending discard if it is N).
     */
    fun forTarget(
        targetId: String,
        humanSeat: Int,
        board: TileBoard,
        pointer: TablePointerState,
        boardHighlight: BoardHighlight,
        hoverLiftFraction: Float,
        hoverScale: Float,
    ): HandHit? {
        when (targetId) {
            "river.last" -> return pendingDiscard(board)
            "wall.live" -> return liveWall()
        }
        val type = tileTypeFromTarget(targetId)
            ?: return highlightedHand(pointer, boardHighlight, hoverLiftFraction, hoverScale)
        val prompted = highlightedHand(pointer, boardHighlight, hoverLiftFraction, hoverScale)
        if (prompted != null && prompted.tileType == type) return prompted
        board.youCopyHit(humanSeat, type)?.let { return it.toHandHit() }
        return pendingDiscard(board)?.takeIf { it.tileType == type }
    }

    private fun tileTypeFromTarget(targetId: String): Int? {
        if (!targetId.startsWith("tile.")) return null
        return targetId.removePrefix("tile.").toIntOrNull()?.takeIf { it in 0 until NUM_TILE_TYPES }
    }
}

internal fun TileBoard.HandHitInfo.toHandHit(): HandHit =
    HandHit(
        worldX = worldX,
        worldY = worldY,
        w = w,
        h = h,
        tileType = tileType,
        isDrawnSlot = isDrawnSlot,
        visualId = visualId,
        slotIndex = slotIndex,
    )
