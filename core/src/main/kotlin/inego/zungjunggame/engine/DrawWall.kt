package inego.zungjunggame.engine

enum class WallMode { SHARED, PERSONAL }

/** Absolute front and exclusive back indices, in seat order. */
class WallCursor(front: IntArray, back: IntArray) {
    internal val front = front.copyOf()
    internal val back = back.copyOf()

    init {
        require(front.size == NUM_PLAYERS && back.size == NUM_PLAYERS)
        for (p in front.indices) {
            require(front[p] in bounds[p]..bounds[p + 1])
            require(back[p] in front[p]..bounds[p + 1])
        }
    }

    companion object {
        private val bounds = intArrayOf(0, 31, 62, 92, LIVE_WALL_DRAWABLE_SIZE)
        fun opening() = WallCursor(bounds.copyOf(NUM_PLAYERS), bounds.copyOfRange(1, bounds.size))
    }
}

/** Shared hands need only a count. Personal hands can lose tiles at either end. */
internal class DrawWall {
    val order = IntArray(WALL_SIZE)
    private val front = IntArray(NUM_PLAYERS)
    private val back = IntArray(NUM_PLAYERS)
    var mode = WallMode.SHARED
        private set
    var remaining = 0
        private set

    fun resetShared(count: Int) {
        require(count in 0..LIVE_WALL_DRAWABLE_SIZE)
        require(mode == WallMode.SHARED)
        remaining = count
    }

    fun restore(count: Int, cursor: WallCursor?) {
        mode = if (cursor == null) WallMode.SHARED else WallMode.PERSONAL
        if (cursor == null) return resetShared(count)
        cursor.front.copyInto(front)
        cursor.back.copyInto(back)
        remaining = front.indices.sumOf { size(it) }
        require(remaining == count) { "Wall count disagrees with quarter cursors" }
    }

    fun snapshot() = if (mode == WallMode.PERSONAL) WallCursor(front, back) else null

    fun copyFrom(other: DrawWall) {
        other.order.copyInto(order)
        mode = other.mode
        remaining = other.remaining
        other.front.copyInto(front)
        other.back.copyInto(back)
    }

    private fun size(p: Int) = back[p] - front[p]

    fun draw(seat: Int): Int {
        check(remaining > 0)
        val index = when {
            mode == WallMode.SHARED -> LIVE_WALL_DRAWABLE_SIZE - remaining
            size(seat) > 0 -> front[seat]++
            else -> {
                var donor = seat
                for (offset in 1 until NUM_PLAYERS) {
                    val p = (seat + NUM_PLAYERS - offset) % NUM_PLAYERS
                    if (size(p) > size(donor)) donor = p
                }
                --back[donor]
            }
        }
        remaining--
        return order[index]
    }

    inline fun forEachUndrawn(includeDead: Boolean, visit: (Int) -> Unit) {
        if (mode == WallMode.SHARED) {
            for (i in LIVE_WALL_DRAWABLE_SIZE - remaining until LIVE_WALL_DRAWABLE_SIZE) visit(i)
        } else {
            for (p in front.indices) for (i in front[p] until back[p]) visit(i)
        }
        if (includeDead) for (i in LIVE_WALL_DRAWABLE_SIZE until WALL_SIZE) visit(i)
    }

    /** Undrawn live-wall indices directly drawable by [seat] (full live wall when shared, own quarter when personal). */
    inline fun forEachSeatUndrawn(seat: Int, visit: (Int) -> Unit) {
        if (mode == WallMode.SHARED) {
            for (i in LIVE_WALL_DRAWABLE_SIZE - remaining until LIVE_WALL_DRAWABLE_SIZE) visit(i)
        } else {
            for (i in front[seat] until back[seat]) visit(i)
        }
    }

    fun sameFuture(other: DrawWall): Boolean {
        if (mode != other.mode || remaining != other.remaining) return false
        if (mode == WallMode.PERSONAL &&
            (!front.contentEquals(other.front) || !back.contentEquals(other.back))) return false
        forEachUndrawn(false) { if (order[it] != other.order[it]) return false }
        return true
    }
}
