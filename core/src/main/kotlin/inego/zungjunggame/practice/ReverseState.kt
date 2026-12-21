package inego.zungjunggame.practice

/**
 * Exact port of Python `training/reverse_state.py`: the causal backward running
 * state S_t tracker. Initialized strictly from a cut boundary; each visible step
 * is undone by its exact inverse transition. Conservation is asserted at every
 * snapshot: concealed + meld_tiles + pending_onehot + undone_draws +
 * available_pool == 4 per tile type, all counts >= 0.
 */

data class ReverseMeld(
    var kind: String,
    val tiles: MutableList<Int>,
    val claimed: Int?,
    val from: Int?,
    var order: Int?,
)

data class SeatBoundary(
    val concealed: List<Int>,
    val melds: List<ReverseMeld> = emptyList(),
)

data class ReverseBoundary(
    val phase: String,
    val actingSeat: Int,
    val liveRemaining: Int,
    val seats: List<SeatBoundary>, // exactly 4
)

/** Inference-visible step fields only (Python `visible_step`): event + draw +,
 *  for react steps, source {seat, tile, rob}. */
sealed interface ReverseEvent

data class ActEvent(
    val seat: Int,
    val choiceKind: String,
    val payload: Int,
) : ReverseEvent

/** Bids by seat; null = Python None bid. */
data class ReactEvent(val bids: List<Bid?>) : ReverseEvent

data class Bid(val kind: String, val payload: Int)

data class DrawInfo(val seat: Int, val tile: Int, val kind: String)

data class SourceInfo(val seat: Int, val tile: Int?, val rob: Boolean)

data class VisibleStep(
    val event: ReverseEvent,
    val draw: DrawInfo? = null,
    val source: SourceInfo? = null,
)

/** (34*16 feats as raw counts 0..4, meta [kind, turn, pendingSeat], live). */
data class StateFeatures(val feats: FloatArray, val meta: IntArray, val live: Float) {
    override fun equals(other: Any?): Boolean =
        other is StateFeatures && feats.contentEquals(other.feats) &&
            meta.contentEquals(other.meta) && live == other.live

    override fun hashCode(): Int =
        31 * (31 * feats.contentHashCode() + meta.contentHashCode()) + live.hashCode()
}

/** Port of `reverse_state.parse_tiles` for notation strings ("3m45p"). Lists are
 *  copied as-is by the caller-facing overload. No tile-range validation, as in Python. */
fun parseTilesNotation(value: String): List<Int> {
    val result = mutableListOf<Int>()
    val ranks = mutableListOf<Int>()
    for (char in value.replace(" ", "")) {
        when (char) {
            in '1'..'9' -> ranks += char - '1'
            'm', 'p', 's', 'z' -> {
                require(ranks.isNotEmpty()) { "invalid tile notation '$value'" }
                val base = "mpsz".indexOf(char) * 9
                for (rank in ranks) result += base + rank
                ranks.clear()
            }
            else -> throw IllegalArgumentException("invalid tile notation '$value'")
        }
    }
    require(ranks.isEmpty()) { "invalid tile notation '$value'" }
    return result
}

/** Port of `reverse_state.normalize_meld`: kind lower-cased, tiles sorted. */
fun normalizeMeld(
    kind: String,
    tiles: List<Int>,
    claimed: Int? = null,
    from: Int? = null,
    order: Int? = null,
): ReverseMeld = ReverseMeld(kind.lowercase(), tiles.sorted().toMutableList(), claimed, from, order)

sealed interface ReverseResolution {
    data class AllPass(val rob: Boolean) : ReverseResolution
    data class Winning(val seat: Int, val kind: String, val payload: Int, val rob: Boolean) : ReverseResolution
}

class ReverseState(boundary: ReverseBoundary, pending: Pair<Int, Int>? = null) {
    val concealed: Array<IntArray> = Array(4) { IntArray(NUM_TILES) }
    val meldTiles: Array<IntArray> = Array(4) { IntArray(NUM_TILES) }
    val melds: Array<MutableList<ReverseMeld>> = Array(4) { mutableListOf() }
    var pending: Pair<Int, Int>? = pending
        private set
    var liveRemaining: Int = boundary.liveRemaining
        private set
    var boundaryKind: String = boundary.phase
        private set
    var turnSeat: Int = boundary.actingSeat
        private set
    var actingSeat: Int = boundary.actingSeat
        private set
    var index: Int? = null
    val undoneDraws: IntArray = IntArray(NUM_TILES)
    val undoneDiscards: Array<IntArray> = Array(4) { IntArray(NUM_TILES) }
    var availablePool: IntArray = IntArray(NUM_TILES)
        private set

    init {
        require(boundary.seats.size == 4) { "boundary needs 4 seats" }
        for (seat in 0..3) {
            val spec = boundary.seats[seat]
            for (tile in spec.concealed) concealed[seat][tile]++
            val normalized = spec.melds.map { normalizeMeld(it.kind, it.tiles, it.claimed, it.from, it.order) }
            melds[seat] = normalized.toMutableList()
            for (meld in normalized) for (tile in meld.tiles) meldTiles[seat][tile]++
        }
        availablePool = computeAvailable()
    }

    private constructor(
        srcConcealed: Array<IntArray>, srcMeldTiles: Array<IntArray>,
        srcMelds: Array<MutableList<ReverseMeld>>, srcPending: Pair<Int, Int>?,
        srcLiveRemaining: Int, srcBoundaryKind: String, srcTurnSeat: Int, srcActingSeat: Int,
        srcIndex: Int?, srcUndoneDraws: IntArray, srcUndoneDiscards: Array<IntArray>,
        srcAvailablePool: IntArray,
    ) : this(emptyBoundary()) {
        for (seat in 0..3) {
            srcConcealed[seat].copyInto(concealed[seat])
            srcMeldTiles[seat].copyInto(meldTiles[seat])
            melds[seat] = srcMelds[seat].map { copyMeld(it) }.toMutableList()
            srcUndoneDiscards[seat].copyInto(undoneDiscards[seat])
        }
        srcUndoneDraws.copyInto(undoneDraws)
        srcAvailablePool.copyInto(availablePool)
        pending = srcPending
        liveRemaining = srcLiveRemaining
        boundaryKind = srcBoundaryKind
        turnSeat = srcTurnSeat
        actingSeat = srcActingSeat
        index = srcIndex
    }

    /** Deep copy (Python `_copy`). */
    fun copy(): ReverseState = ReverseState(
        concealed.map { it.copyOf() }.toTypedArray(),
        meldTiles.map { it.copyOf() }.toTypedArray(),
        melds.map { seat -> seat.map { copyMeld(it) }.toMutableList() }.toTypedArray(),
        pending, liveRemaining, boundaryKind, turnSeat, actingSeat, index,
        undoneDraws.copyOf(),
        undoneDiscards.map { it.copyOf() }.toTypedArray(),
        availablePool.copyOf(),
    )

    private fun copyMeld(meld: ReverseMeld): ReverseMeld =
        ReverseMeld(meld.kind, meld.tiles.toMutableList(), meld.claimed, meld.from, meld.order)

    private fun computeAvailable(): IntArray =
        IntArray(NUM_TILES) { tile ->
            val pendingOnehot = if (pending?.second == tile) 1 else 0
            TOTAL_COPIES - (0..3).sumOf { concealed[it][tile] + meldTiles[it][tile] } -
                pendingOnehot - undoneDraws[tile]
        }

    fun checkConservation() {
        val computed = computeAvailable()
        check(computed.contentEquals(availablePool)) {
            "available_pool drift: stored ${availablePool.toList()} computed ${computed.toList()}"
        }
        check(availablePool.all { it >= 0 }) { "negative available_pool" }
        check(concealed.all { row -> row.all { it >= 0 } } &&
            meldTiles.all { row -> row.all { it >= 0 } }) { "negative concealed/meld counts" }
        for (tile in 0 until NUM_TILES) {
            val total = (0..3).sumOf { concealed[it][tile] + meldTiles[it][tile] } +
                (if (pending?.second == tile) 1 else 0) + undoneDraws[tile] + availablePool[tile]
            check(total == TOTAL_COPIES) { "5-bucket conservation broken" }
        }
    }

    fun undoStep(step: VisibleStep): ReverseState {
        step.draw?.let { draw ->
            concealed[draw.seat][draw.tile]--
            check(concealed[draw.seat][draw.tile] >= 0) { "concealed count went negative" }
            undoneDraws[draw.tile]++
            liveRemaining++
        }
        when (val event = step.event) {
            is ActEvent -> {
                undoAct(event, step)
                boundaryKind = "PRE_ACT"
                turnSeat = event.seat
                actingSeat = event.seat
            }
            is ReactEvent -> {
                undoReact(event, step)
                val (source, _, rob) = sourceOf(step)
                boundaryKind = if (rob) "PRE_ROB" else "PRE_DISCARD"
                turnSeat = source.seat
                actingSeat = (source.seat + 1) % 4
            }
        }
        checkConservation()
        return this
    }

    private fun undoAct(event: ActEvent, step: VisibleStep) {
        val seat = event.seat
        val tile = event.payload
        when (event.choiceKind) {
            "Discard" -> {
                if (pending == (seat to tile)) {
                    pending = null
                } else if (pending == null) {
                    availablePool[tile]--
                    undoneDiscards[seat][tile]++
                } else {
                    throw IllegalStateException("pending $pending != discard ${seat to tile}")
                }
                concealed[seat][tile]++
            }
            "Keep", "Hu" -> Unit // terminal only; concealed/melds unchanged by forward Hu
            "ConcealedKong" -> {
                removeMeld(seat, "concealed_kong", List(4) { tile })
                concealed[seat][tile] += 4
            }
            "PromoteKong" -> {
                if (step.draw != null) {
                    val meld = removeMeld(seat, "kong", List(4) { tile })
                    meld.kind = "pung"
                    meld.tiles.clear()
                    meld.tiles += List(3) { tile }
                    melds[seat] += meld
                    meldTiles[seat][tile] += 3 // net -1 (kong 4 -> pung 3)
                    pending = null
                } else {
                    if (pending == (seat to tile)) {
                        pending = null
                    } else if (pending == null) {
                        availablePool[tile]--
                    } else {
                        throw IllegalStateException("pending $pending != promoted ${seat to tile}")
                    }
                }
                concealed[seat][tile]++
            }
            else -> throw IllegalArgumentException("unknown act kind '${event.choiceKind}'")
        }
    }

    private fun undoReact(event: ReactEvent, step: VisibleStep) {
        val resolution = resolutionOf(step)
        val (source, sourceTile, _) = sourceOf(step)
        when (resolution) {
            is ReverseResolution.AllPass -> {
                if (resolution.rob) {
                    val tile = sourceTile ?: pending?.second
                        ?: throw IllegalStateException("rob AllPass without promoted tile")
                    val meld = removeMeld(source.seat, "kong", List(4) { tile })
                    meld.kind = "pung"
                    meld.tiles.clear()
                    meld.tiles += List(3) { tile }
                    melds[source.seat] += meld
                    meldTiles[source.seat][tile] += 3 // net -1 (kong 4 -> pung 3)
                    pending = source.seat to tile
                } else {
                    if (sourceTile == null) {
                        throw IllegalStateException("AllPass undo needs source tile (inference-visible field)")
                    }
                    availablePool[sourceTile]--
                    undoneDiscards[source.seat][sourceTile]++
                    pending = source.seat to sourceTile
                }
            }
            is ReverseResolution.Winning -> {
                if (resolution.kind == "Hu") {
                    if (resolution.rob && sourceTile != null && pending != (source.seat to sourceTile)) {
                        pending?.let { availablePool[it.second]++ }
                        availablePool[sourceTile]--
                        pending = source.seat to sourceTile
                    }
                    return
                }
                val claims = claimMeldTiles(resolution.kind, resolution.payload)
                val claimed = claimedFor(sourceTile, resolution.seat, resolution.kind, resolution.payload, claims)
                removeMeld(resolution.seat, resolution.kind.lowercase(), claims, claimed)
                val rest = claims.toMutableList()
                rest.remove(claimed)
                for (tile in rest) concealed[resolution.seat][tile]++
                pending = source.seat to claimed
            }
        }
    }

    private fun claimedFor(
        sourceTile: Int?, seat: Int, kind: String, payload: Int, meldTilesList: List<Int>,
    ): Int {
        if (kind == "Pung" || kind == "Kong") return payload
        if (sourceTile != null) return sourceTile
        pending?.let { return it.second }
        for (meld in melds[seat].asReversed()) {
            if (meld.kind == "chow" && meld.tiles == claimTilesSorted(meldTilesList) && meld.claimed != null) {
                return meld.claimed
            }
        }
        return payload
    }

    private fun claimTilesSorted(tiles: List<Int>): List<Int> = tiles.sorted()

    private fun claimMeldTiles(kind: String, payload: Int): List<Int> = when (kind) {
        "Pung" -> List(3) { payload }
        "Kong" -> List(4) { payload }
        "Chow" -> listOf(payload, payload + 1, payload + 2)
        else -> throw IllegalArgumentException("unknown claim kind '$kind'")
    }

    private fun removeMeld(seat: Int, kind: String, tiles: List<Int>, claimed: Int? = null): ReverseMeld {
        val want = tiles.sorted()
        val index = melds[seat].indexOfFirst { meld ->
            meld.kind == kind && meld.tiles == want && (claimed == null || meld.claimed == claimed)
        }
        require(index >= 0) { "meld not found: seat=$seat kind=$kind tiles=$want claimed=$claimed" }
        val meld = melds[seat].removeAt(index)
        for (tile in want) meldTiles[seat][tile]--
        return meld
    }

    /** Port of `_state_features`: rotated seats (seat - turn_seat) channels. */
    fun toFeatures(): StateFeatures {
        val turn = turnSeat
        fun rotated(seat: Int) = (turn + seat) % 4
        val feats = FloatArray(NUM_TILES * STATE_CHANNELS)
        for (tile in 0 until NUM_TILES) {
            val base = tile * STATE_CHANNELS
            for (r in 0..3) {
                val seat = rotated(r)
                feats[base + r] = concealed[seat][tile].toFloat()
                feats[base + 4 + r] = meldTiles[seat][tile].toFloat()
                feats[base + 8 + r] = undoneDiscards[seat][tile].toFloat()
            }
            feats[base + 12] = availablePool[tile].toFloat()
            feats[base + 13] = undoneDraws[tile].toFloat()
            if (pending?.second == tile) {
                feats[base + 14] = 1f
                if (boundaryKind == "PRE_ROB") feats[base + 15] = 1f
            }
        }
        val kind = STATE_KINDS.indexOf(boundaryKind)
        val pendingSeat = pending?.first ?: 4
        return StateFeatures(feats, intArrayOf(kind, turn, pendingSeat), liveRemaining.toFloat())
    }

    companion object {
        const val NUM_TILES = 34
        const val NUM_SEATS = 4
        const val TOTAL_COPIES = 4
        const val STATE_CHANNELS = 16
        val STATE_KINDS: List<String> = REVERSE_PHASES + listOf("PRE_ACT", "PRE_ROB", "PRE_DISCARD")

        private fun emptyBoundary(): ReverseBoundary = ReverseBoundary(
            phase = "opening", actingSeat = 0, liveRemaining = 0,
            seats = List(4) { SeatBoundary(emptyList()) },
        )

        /** (seat, tile, rob) for a react step from inference-visible fields.
         *  The recorded-window fallback of Python `_source` is not reachable on
         *  visible steps (window stripped); the bids fallback is kept. */
        fun sourceOf(step: VisibleStep): Triple<SourceInfo, Int?, Boolean> {
            step.source?.let { return Triple(it, it.tile, it.rob) }
            val event = step.event
            if (event is ReactEvent) {
                for ((seat, bid) in event.bids.withIndex()) {
                    if (bid == null) return Triple(SourceInfo(seat, null, false), null, false)
                }
            }
            throw IllegalArgumentException("react step without identifiable source")
        }

        /** Normalized ("AllPass", rob) or ("Winning", seat, kind, payload, rob),
         *  derived from bids + source seat only. */
        fun resolutionOf(step: VisibleStep): ReverseResolution {
            val event = step.event
            if (event !is ReactEvent) return ReverseResolution.AllPass(rob = false)
            val (source, _, rob) = sourceOf(step)
            val rank = mapOf("Hu" to 3, "Pung" to 2, "Kong" to 2, "Chow" to 1)
            var bestSeat = -1
            var bestRank = 0
            var bestChoice: Bid? = null
            for (offset in 1..3) {
                val seat = (source.seat + offset) % NUM_SEATS
                val bid = event.bids.getOrNull(seat)
                if (bid == null || bid.kind == "Pass") continue
                val r = rank[bid.kind] ?: 0
                if (r > bestRank) {
                    bestSeat = seat; bestRank = r; bestChoice = bid
                }
            }
            if (bestSeat < 0) return ReverseResolution.AllPass(rob)
            val choice = bestChoice!!
            return ReverseResolution.Winning(bestSeat, choice.kind, choice.payload, rob)
        }

        /** Snapshots for boundaries cut, cut-1, ..., 0 (Python `track_backward`):
         *  [forward] steps are the forward trace steps; each is undone in place. */
        fun trackBackward(
            boundaries: List<ReverseBoundary>, steps: List<VisibleStep>, cut: Int,
        ): List<ReverseState> {
            val state = ReverseState(boundaries[cut])
            val out = mutableListOf(state.copy().also { it.index = cut })
            for (index in cut - 1 downTo 0) {
                state.undoStep(steps[index])
                out += state.copy().also { it.index = index }
            }
            return out
        }
    }
}
