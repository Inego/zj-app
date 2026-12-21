package inego.zungjunggame.practice

/** Exact port of Python `reverse_model.encode_request` (zj-server training).
 *  Layout: header row, per-seat rows, 34 tile-count rows, meld records, history rows;
 *  every row padded with -1 to REVERSE_INPUT_SIZES.size (20) columns, nulls become -1. */
object ReverseRequestEncoder {

    fun encodeRequest(request: PracticeRequest): List<IntArray> {
        val target = request.target
        val (low, high) = if (target.liveRemaining != null) bound(target.liveRemaining) else -1 to -1
        val rows = mutableListOf<MutableList<Int?>>()
        rows += mutableListOf(
            0, -1, target.actingSeat, target.dealer, -1,
            target.phase?.let { phaseIndex(it) } ?: -1,
            low, high, target.discarder, -1,
            target.allowChickenHands?.let { if (it) 1 else 0 }, 1,
        )
        val counts = Array(34) { IntArray(8) { -1 } }
        val records = mutableListOf<List<Int?>>()
        for (seat in 0..3) {
            val spec = target.seats[seat]
            val hand = spec?.concealed
            val melds = spec?.melds
            rows += mutableListOf(
                1, -1, seat, -1, -1, -1, -1, -1, -1, -1,
                if (hand != null) 1 else 0, if (melds != null) 1 else 0,
            )
            if (hand != null) {
                val concealed = hand.groupingBy { it }.eachCount()
                for (tile in 0..33) counts[tile][seat] = concealed[tile] ?: 0
            }
            if (melds != null) {
                val exposed = IntArray(34)
                for (meld in melds) {
                    val group = meld.tiles.sorted()
                    for (t in group) exposed[t]++
                    records += listOf(
                        3, group[0], seat, meld.from, meld.claimed,
                        meldKindIndex(meld.kind), -1, -1, meld.order,
                    )
                }
                for (tile in 0..33) counts[tile][4 + seat] = exposed[tile]
            }
        }
        for (tile in 0..33) {
            val row = mutableListOf<Int?>(2, tile)
            repeat(10) { row += -1 }
            for (c in counts[tile]) row += c
            rows += row
        }
        for (record in records) rows += record.toMutableList()
        for (event in target.history) {
            rows += mutableListOf(4, event.payload, event.seat)
        }
        return rows.map { row ->
            IntArray(REVERSE_INPUT_SIZES.size) { i -> if (i < row.size) row[i] ?: -1 else -1 }
        }
    }

    private fun bound(live: LiveRemaining): Pair<Int, Int> =
        if (live.exact != null) live.exact to live.exact
        else (live.min ?: 0) to (live.max ?: 69)

    private fun phaseIndex(phase: String): Int {
        val index = REVERSE_PHASES.indexOf(phase)
        require(index >= 0) { "unknown phase $phase" }
        return index
    }

    private fun meldKindIndex(kind: String): Int {
        val index = REVERSE_MELDS.indexOf(kind)
        require(index >= 0) { "unknown meld kind $kind" }
        return index
    }
}
