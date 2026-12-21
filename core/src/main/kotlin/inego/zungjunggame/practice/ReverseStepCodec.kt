package inego.zungjunggame.practice

import kotlin.random.Random

/**
 * Exact ports from Python `training/reverse_model.py` (field codec) and
 * `training/reverse_infer.py` (`finalize_transitions`, `build_wall`).
 * Reverse rows are the 23-field vectors the Stage-2 decoder emits/consumes.
 */

class ReverseRejectedException(message: String) : Exception(message)

data class BidChoice(val kind: String, val payload: Int)

data class RevDraw(val seat: Int, val tile: Int, val kind: String) // kind: ordinary|supplement

data class RevSource(val seat: Int, val tile: Int, val rob: Boolean = false)

sealed interface RevEvent

data class ActRevEvent(
    val seat: Int,
    val choiceKind: String,
    val payload: Int,
    var origin: String = "unknown",
) : RevEvent

data class ReactRevEvent(val bids: List<BidChoice?>) : RevEvent // exactly 4, source=null

data class PracticeDeal(
    val wallMode: String,
    val dealer: Int,
    val wall: IntArray,
    val allowChickenHands: Boolean,
) {
    override fun equals(other: Any?): Boolean =
        other is PracticeDeal && wallMode == other.wallMode && dealer == other.dealer &&
            wall.contentEquals(other.wall) && allowChickenHands == other.allowChickenHands

    override fun hashCode(): Int {
        var result = wallMode.hashCode()
        result = 31 * result + dealer
        result = 31 * result + wall.contentHashCode()
        return 31 * result + allowChickenHands.hashCode()
    }
}

data class PracticeLine(
    val deal: PracticeDeal,
    val events: List<RevEvent>,
    val start: Int = 0,
    val cut: Int,
)

object ReverseStepCodec {
    val EVENTS = listOf(
        "OPENING", "Discard", "Keep", "Hu", "PromoteKong", "ConcealedKong",
        "DrawWindow", "ClaimWindow", "KongWindow", "EndWindow", "RobWindow",
    )
    val BIDS = listOf<String?>(null, "Pass", "Chow", "Pung", "Kong", "Hu")
    val ORIGINS = listOf("unknown", "hand", "drawn")
    val DRAWS = listOf<String?>(null, "ordinary", "supplement")

    /** Field name -> size, in wire order (reverse_model.FIELDS). Sums to 2301. */
    val FIELDS: List<Pair<String, Int>> = listOf(
        "event" to 11, "seat" to 4, "tile" to 34, "origin" to 3, "draw" to 3,
        "recipient" to 4, "draw_tile" to 34,
    ) + (0..3).flatMap { seat -> listOf("bid$seat" to 6, "payload$seat" to 34) } +
        (0..3).flatMap { seat -> listOf("score_lo$seat" to 256, "score_hi$seat" to 256) }

    const val FIELD_COUNT = 23
    const val TOTAL_LOGITS = 2301
    val FIELD_OFFSETS: Map<String, Int> = LinkedHashMap<String, Int>().also { map ->
        var offset = 0
        for ((name, size) in FIELDS) {
            map[name] = offset
            offset += size
        }
    }
    val DRAW_FIELD_INDEX: Int = FIELDS.indexOfFirst { it.first == "draw" }
    /** Field name -> position in the 23-wide row vector (not logit offset). */
    val FIELD_INDEX: Map<String, Int> = FIELDS.withIndex().associate { (i, field) -> field.first to i }

    private fun nameIndex(list: List<String?>, name: String?): Int {
        val index = list.indexOf(name)
        require(index >= 0) { "unknown category $name" }
        return index
    }

    /** Port of `reverse_model.event_fields`. */
    fun eventFields(event: RevEvent, draw: RevDraw? = null, source: RevSource? = null): IntArray {
        val values = HashMap<String, Int>()
        values["draw"] = nameIndex(DRAWS, draw?.kind)
        if (draw != null) {
            values["recipient"] = draw.seat
            values["draw_tile"] = draw.tile
        }
        val name: String
        val choices: List<Pair<Int, BidChoice?>>
        when (event) {
            is ActRevEvent -> {
                values["seat"] = event.seat
                name = event.choiceKind
                if (name == "Discard") values["origin"] = nameIndex(ORIGINS, event.origin)
                choices = listOf(event.seat to BidChoice(event.choiceKind, event.payload))
            }
            is ReactRevEvent -> {
                val src = requireNotNull(source) { "react event_fields needs source" }
                values["seat"] = src.seat
                values["tile"] = src.tile
                choices = event.bids.mapIndexed { seat, bid -> seat to bid }
                name = when {
                    src.rob -> "RobWindow"
                    draw != null -> if (draw.kind == "ordinary") "DrawWindow" else "KongWindow"
                    choices.any { it.second?.kind == "Chow" || it.second?.kind == "Pung" } &&
                        choices.none { it.second?.kind == "Hu" } -> "ClaimWindow"
                    else -> "EndWindow"
                }
            }
        }
        for ((seat, choice) in choices) {
            if (event is ReactRevEvent) values["bid$seat"] = nameIndex(BIDS, choice?.kind)
            if (choice == null || choice.kind == "Pass") continue
            if (choice.kind == "Hu") {
                values["score_lo$seat"] = choice.payload % 256
                values["score_hi$seat"] = choice.payload / 256
            } else {
                values[if (event is ActRevEvent) "tile" else "payload$seat"] = choice.payload
            }
        }
        values["event"] = nameIndex(EVENTS, name)
        return IntArray(FIELD_COUNT) { i -> values[FIELDS[i].first] ?: -1 }
    }

    /** Port of `reverse_model.decode_step`: (event, draw); OPENING -> (null, null). */
    fun decodeStep(row: IntArray): Pair<RevEvent?, RevDraw?> {
        fun field(name: String): Int = row[FIELD_INDEX.getValue(name)]
        val name = EVENTS[field("event")]
        if (name == "OPENING") return null to null

        fun choice(kind: String?, seat: Int, tile: Int): BidChoice? {
            if (kind == null) return null
            val resolved = if (kind == "Hu") field("score_hi$seat") * 256 + field("score_lo$seat") else tile
            return BidChoice(kind, if (kind == "Pass") 0 else resolved)
        }

        val event: RevEvent = if (name.endsWith("Window")) {
            ReactRevEvent((0..3).map { seat ->
                choice(BIDS[field("bid$seat")], seat, field("payload$seat"))
            })
        } else {
            ActRevEvent(
                seat = field("seat"),
                choiceKind = name,
                payload = choice(name, field("seat"), field("tile"))?.payload ?: 0,
                origin = ORIGINS[maxOf(0, field("origin"))],
            )
        }
        val draw = if (field("draw") != 0) {
            RevDraw(field("recipient"), field("draw_tile"), DRAWS[field("draw")]!!)
        } else null
        return event to draw
    }

    /**
     * Port of `reverse_infer.finalize_transitions`: chronological events+draws
     * from reverse rows (rows[0] is the sentinel, dropped), with discard
     * origin made consistent with the preceding non-Keep draw.
     */
    fun finalizeTransitions(rows: List<IntArray>): Pair<List<RevEvent>, List<RevDraw>> {
        val transitions = rows.drop(1).asReversed().map { decodeStep(it) }
        var previousDraw: RevDraw? = null
        for ((event, draw) in transitions) {
            if (event is ActRevEvent && event.choiceKind == "Keep") continue
            if (event is ActRevEvent && event.choiceKind == "Discard") {
                if (previousDraw != null && previousDraw.tile == event.payload) {
                    event.origin = "drawn"
                } else if (event.origin == "drawn") {
                    event.origin = "hand"
                }
            }
            previousDraw = draw
        }
        val events = transitions.mapNotNull { it.first }
        val draws = transitions.mapNotNull { it.second }
        return events to draws
    }

    /**
     * Port of `reverse_infer.build_wall`: place opening hands (shuffled) into
     * seat quarters, then chronological draws, spilling into the donor quarter
     * with the most remaining slots (first maximum, k in 1..3); leftover slots
     * filled from shuffled remaining tiles.
     */
    fun buildWall(
        hands: List<List<Int>>,
        dealer: Int,
        draws: List<RevDraw>,
        remaining: IntArray,
        rng: Random,
    ): IntArray {
        val starts = intArrayOf(0, 31, 62, 92)
        val ends = intArrayOf(31, 62, 92, 122)
        val wall = arrayOfNulls<Int>(136)
        for (seat in 0..3) {
            val hand = hands[seat].toMutableList()
            if (hand.size != 13 + (if (seat == dealer) 1 else 0)) {
                throw ReverseRejectedException("opening size")
            }
            hand.shuffle(rng)
            var start = starts[seat]
            for (tile in hand) wall[start++] = tile
            starts[seat] = start
        }
        for (draw in draws) {
            val seat = draw.seat
            val index: Int
            if (starts[seat] < ends[seat]) {
                index = starts[seat]
                starts[seat]++
            } else {
                val donor = (1..3).map { (seat - it).mod(4) }
                    .maxByOrNull { ends[it] - starts[it] }!!
                if (starts[donor] == ends[donor]) throw ReverseRejectedException("wall exhausted")
                ends[donor]--
                index = ends[donor]
            }
            wall[index] = draw.tile
        }
        val unused = mutableListOf<Int>()
        for (tile in 0..33) repeat(remaining[tile]) { unused += tile }
        unused.shuffle(rng)
        if (unused.size != wall.count { it == null }) throw ReverseRejectedException("tile conservation")
        return IntArray(136) { i -> wall[i] ?: unused.removeAt(unused.lastIndex) }
    }
}
