package inego.zungjunggame.practice

/**
 * Exact port of the Stage-1 token template from Python
 * `training/reverse_completion.py`: [RequestView] (observed pool/reserves),
 * [SamplerState] (structural state machine, legal-option masks, 36-dim step
 * features) and the winning-shape helpers. Pure logic; sampling itself is
 * Task 2.3.
 */

class CompletionRejectedException(message: String) : Exception(message)

val COMPLETION_PHASES6 = listOf(
    "opening", "after_discard", "after_draw", "after_claim", "after_supplement", "terminal",
)

val COMPLETION_KINDS: List<Pair<String, Int>> = listOf(
    "bos" to 1, "phase" to 8, "actor" to 4, "stage" to 70, "terminal_self" to 2,
    "n_melds" to 5, "meld_kind" to 4, "meld_tile" to 34, "meld_claimed" to 34,
    "meld_from" to 4, "hand_tile" to 34, "end" to 1,
)
val COMPLETION_KIND_ORDER: List<String> = COMPLETION_KINDS.map { it.first }
val COMPLETION_OFFSETS: Map<String, Int> = LinkedHashMap<String, Int>().also { map ->
    var offset = 0
    for ((kind, size) in COMPLETION_KINDS) {
        map[kind] = offset
        offset += size
    }
}
val COMPLETION_VOCAB: Int = COMPLETION_KINDS.sumOf { it.second }
val COMPLETION_PAD_TOKEN: Int = COMPLETION_VOCAB
const val COMPLETION_MAX_TOKENS = 320

// ---------------------------------------------------------------- winning shapes

private fun canDecompose(counts: IntArray): Boolean {
    fun rec(): Boolean {
        val i = counts.indexOfFirst { it > 0 }
        if (i < 0) return true
        if (counts[i] >= 3) {
            counts[i] -= 3
            if (rec()) {
                counts[i] += 3
                return true
            }
            counts[i] += 3
        }
        if (i < 27 && i % 9 <= 6 && counts[i + 1] > 0 && counts[i + 2] > 0) {
            counts[i]--; counts[i + 1]--; counts[i + 2]--
            if (rec()) {
                counts[i]++; counts[i + 1]++; counts[i + 2]++
                return true
            }
            counts[i]++; counts[i + 1]++; counts[i + 2]++
        }
        return false
    }
    return rec()
}

fun isWinningShape(countsIn: IntArray, openMelds: Int): Boolean {
    if (openMelds > 4 || countsIn.sum() != (4 - openMelds) * 3 + 2) return false
    for (pair in 0..33) {
        if (countsIn[pair] >= 2) {
            val rest = countsIn.copyOf()
            rest[pair] -= 2
            if (canDecompose(rest)) return true
        }
    }
    if (openMelds == 0) {
        var pairs = 0
        var ok = true
        for (c in countsIn) {
            if (c == 0) continue
            if (c == 2) pairs++
            else if (c == 4) pairs += 2
            else {
                ok = false
                break
            }
        }
        if (ok && pairs == 7) return true
        val terminals = setOf(0, 8, 9, 17, 18, 26, 27, 28, 29, 30, 31, 32, 33)
        if ((0..33).all { t -> t !in terminals || countsIn[t] == 1 || countsIn[t] == 2 } &&
            (0..33).all { t -> t in terminals || countsIn[t] == 0 } &&
            terminals.sumOf { countsIn[it] - 1 } == 1
        ) return true
    }
    return false
}

fun winningWaits(handCounts: IntArray, poolAfter: IntArray, openMelds: Int): Set<Int> {
    val waits = LinkedHashSet<Int>()
    for (w in 0..33) {
        if (poolAfter[w] <= 0) continue
        val counts = handCounts.copyOf()
        counts[w]++
        if (isWinningShape(counts, openMelds)) waits += w
    }
    return waits
}

// ---------------------------------------------------------------- hand sizes

fun seatBase(phase: String, actor: Int, seat: Int, terminalSelf: Boolean = false): Int {
    var base = 13
    if (seat == actor) {
        if (phase == "terminal") {
            base += if (terminalSelf) 1 else 0
        } else if (phase != "after_discard" && phase != "robbing_kong") {
            base += 1
        }
    }
    return base
}

fun meldTilesOf(kind: String, tile: Int): List<Int> = when (kind) {
    "chow" -> listOf(tile, tile + 1, tile + 2)
    "pung" -> List(3) { tile }
    else -> List(4) { tile } // kong / concealed_kong
}

fun rotatedOrder(actor: Int): List<Int> = listOf((actor + 1) % 4, (actor + 2) % 4, (actor + 3) % 4, actor)

// ---------------------------------------------------------------- request view

class RequestView(request: PracticeRequest) {
    val phaseObs: String? = request.target.phase
    val actorObs: Int? = request.target.actingSeat
    val dealer: Int? = request.target.dealer
    val discarder: Int? = request.target.discarder
    val stageLow: Int
    val stageHigh: Int
    val stageExact: Boolean
    val historyEvents: List<Pair<Int, Int>> =
        request.target.history.map { it.seat to it.payload }
    val historyTiles: IntArray = IntArray(34).also { counts ->
        for ((_, t) in historyEvents) counts[t]++
    }
    val handObs: Array<List<Int>?> = arrayOfNulls(4)
    val meldsObs: Array<List<ReverseMeld>?> = arrayOfNulls(4)
    val reserveEvents: MutableList<Pair<Int, Int>>
    val pool0: IntArray

    init {
        val target = request.target
        if (target.liveRemaining != null) {
            val live = target.liveRemaining
            if (live.exact != null) {
                stageLow = live.exact; stageHigh = live.exact; stageExact = true
            } else {
                stageLow = live.min ?: 0
                stageHigh = live.max ?: 69
                stageExact = stageLow == stageHigh
            }
        } else {
            stageLow = 0; stageHigh = 69; stageExact = false
        }
        val pool = IntArray(34) { 4 }
        for (seat in 0..3) {
            val spec = target.seats[seat]
            val hand = spec?.concealed
            val melds = spec?.melds
            handObs[seat] = hand?.sorted()
            if (hand != null) for (tile in hand) pool[tile]--
            if (melds != null) {
                val normalized = mutableListOf<ReverseMeld>()
                for (meld in melds) {
                    val value = normalizeMeld(meld.kind, meld.tiles, meld.claimed, meld.from, meld.order)
                    normalized.add(value)
                    for (tile in value.tiles) pool[tile]--
                }
                meldsObs[seat] = normalized
            }
        }
        reserveEvents = historyEvents.toMutableList()
        for (seat in 0..3) {
            val observed = meldsObs[seat] ?: continue
            for (meld in observed) {
                val from = meld.from
                val claimed = meld.claimed
                if (from != null && claimed != null) {
                    val index = reserveEvents.indexOf(from to claimed)
                    if (index >= 0) reserveEvents.removeAt(index)
                }
            }
        }
        for ((_, t) in reserveEvents) pool[t]--
        if (pool.min() < 0) throw CompletionRejectedException("too many observed copies")
        pool0 = pool
    }

    fun observedTiles(seat: Int): Int {
        var n = 0
        handObs[seat]?.let { n += it.size }
        meldsObs[seat]?.let { melds -> n += melds.sumOf { it.tiles.size } }
        return n
    }

    fun minGenerated(phase: String, actor: Int, terminalSelf: Boolean, seats: List<Int>): Int {
        var total = 0
        for (seat in seats) {
            val base = seatBase(phase, actor, seat, terminalSelf)
            val hand = handObs[seat]
            val melds = meldsObs[seat]
            if (hand != null && melds != null) continue
            if (hand != null) {
                total += base - hand.size
            } else if (melds != null) {
                total += base - 3 * melds.size
            } else {
                total += base
            }
        }
        return total
    }
}

// ---------------------------------------------------------------- sampler state

class SamplerState(val view: RequestView) {
    val reserveEvents: MutableList<Pair<Int, Int>> = view.reserveEvents.toMutableList()
    val pool: IntArray = view.pool0.copyOf()
    var poolSum: Int = pool.sum()
        private set
    var phase: String? = null
        private set
    var actor: Int? = null
        private set
    var stage: Int? = null
        private set
    var terminalSelf: Boolean = false
        private set
    private var tsDone = false
    var order: List<Int>? = null
        private set
    var seatI: Int = -1
        private set
    var seat: Int = -1
        private set
    var nMelds: Int = 0
        private set
    var meldSlotL: Int = 0
        private set
    val meldsDone: MutableList<ReverseMeld> = mutableListOf()
    var curMeld: CurMeld? = null
        private set
    var meldIdx: Int = 0
        private set
    val hand: MutableList<Int> = mutableListOf()
    val hands: MutableMap<Int, List<Int>> = mutableMapOf()
    val meldsBySeat: MutableMap<Int, List<ReverseMeld>> = mutableMapOf()
    var kongLeft: Int = 0
        private set

    class CurMeld(val kind: String) {
        var tile: Int = -1
        var claimed: Int? = null
        var from: Int? = null
    }

    fun futureSeats(): List<Int> = order?.drop(seatI + 1) ?: listOf(0, 1, 2, 3)

    fun futureMin(): Int =
        view.minGenerated(phase!!, actor!!, terminalSelf, futureSeats())

    fun curHandHiddenLeft(): Int =
        if (view.handObs[seat] != null) 0 else meldSlotL - hand.size

    fun curMeldsLeft(): Int = nMelds - meldIdx

    fun afterMeldMin(): Int {
        val handTiles = if (view.handObs[seat] != null) 0 else meldSlotL
        val meldTilesCount = if (view.meldsObs[seat] != null) 0 else 3 * (curMeldsLeft() - 1)
        return handTiles + meldTilesCount + futureMin()
    }

    fun reserveOk(cost: Int, extra: Int = 0): Boolean =
        poolSum - cost >= (stage ?: 0) + extra + afterMeldMin()

    fun nextKind(): String {
        if (phase == null) return "phase"
        if (actor == null) return "actor"
        if (stage == null) return "stage"
        if (phase == "terminal" && seatI < 0 && !tsDone) return "terminal_self"
        if (order == null) order = rotatedOrder(actor!!)
        if (seatI < 0 || seatDone()) return if (seatI + 1 < 4) "n_melds" else "end"
        val cur = curMeld
        if (cur == null) {
            return if (meldIdx < nMelds) "meld_kind" else "hand_tile"
        }
        if (cur.tile < 0) return "meld_tile"
        if (cur.kind == "chow" && cur.claimed == null) return "meld_claimed"
        if (cur.kind != "concealed_kong" && cur.from == null) return "meld_from"
        return "meld_kind" // unreachable; advance() completes ckong/chow chain
    }

    private fun seatDone(): Boolean =
        seat >= 0 && hand.size >= meldSlotL && meldIdx >= nMelds && curMeld == null

    fun stepFeat(kind: String): FloatArray {
        var slots = 0
        var meldsLeft = 0
        if (seat >= 0) {
            if (kind == "hand_tile") {
                slots = meldSlotL - hand.size
            } else if (kind.startsWith("meld_")) {
                slots = meldSlotL
                meldsLeft = curMeldsLeft()
            }
        }
        return FloatArray(36) { i ->
            when {
                i < 34 -> pool[i] / 4f
                i == 34 -> slots / 14f
                else -> meldsLeft / 4f
            }
        }
    }

    fun allowed(kind: String): BooleanArray = when (kind) {
        "phase" -> {
            val out = BooleanArray(8)
            val obs = view.phaseObs
            if (obs != null && obs !in COMPLETION_PHASES6) {
                out[phaseIndexOf(obs)] = true
                out
            } else {
                for (name in COMPLETION_PHASES6) {
                    out[phaseIndexOf(name)] = (0..3).any { a ->
                        terminalOptions(name).any { ts -> pairOk(name, a, ts) }
                    }
                }
                out
            }
        }
        "actor" -> BooleanArray(4) { a ->
            terminalOptions(phase!!).any { ts -> pairOk(phase!!, a, ts) }
        }
        "stage" -> BooleanArray(70) { s -> stageOk(s) }
        "terminal_self" -> booleanArrayOf(
            pairOk("terminal", actor!!, false),
            pairOk("terminal", actor!!, true) && stage != 69,
        )
        "n_melds" -> BooleanArray(5) { n -> nMeldsOk(n) }
        "meld_kind" -> BooleanArray(4) { ki -> meldKindOk(ki) }
        "meld_tile" -> BooleanArray(34) { t -> meldTileOk(t) }
        "meld_claimed" -> {
            val cur = curMeld!!
            val obs = view.meldsObs[seat]
            if (obs != null) {
                val want = obs[meldIdx].claimed
                BooleanArray(34) { i -> i == want }
            } else {
                BooleanArray(34) { i ->
                    i in cur.tile..cur.tile + 2 && shapeCost("chow", cur.tile, claimed = i) != null
                }
            }
        }
        "meld_from" -> {
            val obs = view.meldsObs[seat]
            if (obs != null) {
                val want = obs[meldIdx].from
                BooleanArray(4) { s -> s == want }
            } else if (curMeld!!.kind == "chow") {
                BooleanArray(4) { s -> s == (seat - 1).mod(4) }
            } else {
                val tile = curMeld!!.tile
                val tiles = meldTilesOf(curMeld!!.kind, tile)
                val need = tiles.groupingBy { it }.eachCount()
                val full = need.all { (t, c) -> pool[t] >= c }
                val restOk = pool[tile] >= (need[tile] ?: 0) - 1 &&
                    need.all { (t, c) -> t == tile || pool[t] >= c }
                BooleanArray(4) { s ->
                    s != seat && (full || (restOk && (s to tile) in reserveEvents))
                }
            }
        }
        "hand_tile" -> BooleanArray(34) { t -> handTileOk(t) }
        "end", "bos" -> booleanArrayOf(true)
        else -> throw IllegalArgumentException("unknown kind $kind")
    }

    private fun terminalOptions(phase: String): List<Boolean> =
        if (phase == "terminal") listOf(false, true) else listOf(false)

    private fun phaseIndexOf(name: String): Int {
        val index = REVERSE_PHASES.indexOf(name)
        require(index >= 0) { "unknown phase $name" }
        return index
    }

    private fun stageExists(phase: String, actor: Int, ts: Boolean): Boolean {
        val lo = view.stageLow
        val hi = view.stageHigh
        val cand = when {
            phase == "opening" -> if (lo <= 69 && 69 <= hi) 69 else null
            phase == "after_draw" || phase == "after_supplement" ->
                if (lo <= minOf(hi, 68)) lo else null
            phase == "terminal" && ts -> if (lo <= minOf(hi, 68)) lo else null
            else -> if (lo <= hi) lo else null
        } ?: return false
        val need = view.minGenerated(phase, actor, ts, listOf(0, 1, 2, 3))
        return poolSum - need >= cand
    }

    private fun pairOk(phase: String, actor: Int, ts: Boolean = false): Boolean {
        val v = view
        if (v.phaseObs != null && phase != v.phaseObs) return false
        if (v.actorObs != null && actor != v.actorObs) return false
        val discarder = v.discarder
        if (discarder != null && !(phase == "after_discard" && (actor - 1).mod(4) == discarder)) return false
        if (phase == "opening" && v.dealer != null && actor != v.dealer) return false
        if (!stageExists(phase, actor, ts)) return false
        for (seat in 0..3) {
            val base = seatBase(phase, actor, seat, ts)
            val hand = v.handObs[seat]
            val melds = v.meldsObs[seat]
            if (!melds.isNullOrEmpty() && phase == "opening") return false
            if (hand != null) {
                val deficit = base - hand.size
                if (deficit !in setOf(0, 3, 6, 9, 12)) return false
                if (melds != null && deficit != 3 * melds.size) return false
                if (phase == "opening" && deficit != 0) return false
                if ((phase == "after_claim" || phase == "after_supplement") &&
                    seat == actor && deficit < 3
                ) return false
            } else if (melds != null) {
                if (base - 3 * melds.size < 1) return false
            }
            if ((phase == "after_claim" || phase == "after_supplement") &&
                seat == actor && melds != null && melds.isEmpty()
            ) return false
        }
        return true
    }

    private fun stageOk(s: Int): Boolean {
        if (!(view.stageLow <= s && s <= view.stageHigh)) return false
        if (view.stageExact && s != view.stageLow) return false
        if (phase == "opening" && s != 69) return false
        if ((phase == "after_draw" || phase == "after_supplement") && s == 69) return false
        if (phase == "terminal") {
            val loMin = view.minGenerated("terminal", actor!!, false, listOf(0, 1, 2, 3))
            if (poolSum - loMin < s) return false
        } else {
            val need = view.minGenerated(phase!!, actor!!, false, listOf(0, 1, 2, 3))
            if (poolSum - need < s) return false
        }
        return true
    }

    private fun nMeldsOk(n: Int): Boolean {
        val v = view
        val nextSeat = seatNext()
        val base = seatBase(phase!!, actor!!, nextSeat, terminalSelf)
        val slotL = base - 3 * n
        if (slotL < 1 || n > 4) return false
        if (phase == "opening" && n != 0) return false
        if ((phase == "after_claim" || phase == "after_supplement") && nextSeat == actor && n < 1) return false
        if (v.meldsObs[nextSeat] != null && n != v.meldsObs[nextSeat]!!.size) return false
        if (v.handObs[nextSeat] != null && base - v.handObs[nextSeat]!!.size != 3 * n) return false
        var gen = 0
        if (v.meldsObs[nextSeat] == null) gen += 3 * n
        if (v.handObs[nextSeat] == null) gen += slotL
        val rest = v.minGenerated(
            phase!!, actor!!, terminalSelf, order!!.drop(seatI + 2),
        )
        return poolSum >= (stage ?: 0) + gen + rest
    }

    fun seatNext(): Int = order!![seatI + 1]

    private fun shapeCost(kind: String, tile: Int, claimed: Int? = null): Int? {
        val tiles = meldTilesOf(kind, tile)
        val need = tiles.groupingBy { it }.eachCount().toMutableMap()
        if (kind == "concealed_kong") {
            return if (need.all { (t, c) -> pool[t] >= c }) 4 else null
        }
        val full = need.all { (t, c) -> pool[t] >= c }
        var best: Int? = if (full) tiles.size else null
        val candidates = if (claimed != null) listOf(claimed) else distinctInOrder(tiles)
        for (c in candidates) {
            val frms = if (kind == "chow") listOf((seat - 1).mod(4))
            else (0..3).filter { it != seat }
            if (frms.none { f -> (f to c) in reserveEvents }) continue
            val rest = need.toMutableMap()
            rest[c] = (rest[c] ?: 0) - 1
            if (rest[c] == 0) rest.remove(c)
            if (rest.all { (t, cnt) -> pool[t] >= cnt }) {
                val value = tiles.size - 1
                best = if (best == null) value else minOf(best, value)
            }
        }
        return best
    }

    private fun distinctInOrder(tiles: List<Int>): List<Int> {
        val seen = LinkedHashSet<Int>()
        for (t in tiles) seen += t
        return seen.toList()
    }

    private fun meldKindOk(ki: Int): Boolean {
        val kind = REVERSE_MELDS[ki]
        val obs = view.meldsObs[seat]
        if (obs != null) return kind == obs[meldIdx].kind
        val last = meldIdx == nMelds - 1
        if (last && seat == actor) {
            if (phase == "after_claim" && (kind == "kong" || kind == "concealed_kong")) return false
            if (phase == "after_supplement" && kind != "kong" && kind != "concealed_kong") return false
        }
        val extra = if (kind == "chow" || kind == "pung") 0 else 1
        return (0..33).any { t ->
            if (kind == "chow" && (t >= 27 || t % 9 > 6)) false
            else {
                val cost = shapeCost(kind, t)
                cost != null && reserveOk(cost, extra)
            }
        }
    }

    private fun meldTileOk(t: Int): Boolean {
        val kind = curMeld!!.kind
        val obs = view.meldsObs[seat]
        if (obs != null) return t == obs[meldIdx].tiles[0]
        if (kind == "chow" && (t >= 27 || t % 9 > 6)) return false
        val cost = shapeCost(kind, t) ?: return false
        return reserveOk(cost, if (kind == "kong" || kind == "concealed_kong") 1 else 0)
    }

    private fun handTileOk(t: Int): Boolean {
        val v = view
        v.handObs[seat]?.let { want ->
            return hand.size < want.size && t == want[hand.size]
        }
        if (hand.isNotEmpty() && t < hand.last()) return false
        if (pool[t] < 1) return false
        val restAfter = curHandHiddenLeft() - 1
        if (poolSum - 1 < (stage ?: 0) + restAfter + futureMin()) return false
        val tail = (t..33).sumOf { pool[it] } - 1
        if (tail < restAfter) return false
        if (phase == "terminal" && seat == actor && hand.size == meldSlotL - 1) {
            val counts = IntArray(34)
            for (u in hand) counts[u]++
            counts[t]++
            if (terminalSelf) return isWinningShape(counts, nMelds)
            val poolAfter = pool.copyOf()
            poolAfter[t]--
            for ((_, rt) in reserveEvents) poolAfter[rt]++
            return winningWaits(counts, poolAfter, nMelds).isNotEmpty()
        }
        return true
    }

    fun advance(kind: String, value: Int) {
        when (kind) {
            "bos" -> Unit
            "phase" -> phase = REVERSE_PHASES[value]
            "actor" -> {
                actor = value
                order = rotatedOrder(value)
            }
            "stage" -> stage = value
            "terminal_self" -> {
                terminalSelf = value != 0
                tsDone = true
            }
            "n_melds" -> {
                seatI++
                seat = order!![seatI]
                nMelds = value
                meldIdx = 0
                curMeld = null
                meldsDone.clear()
                hand.clear()
                val base = seatBase(phase!!, actor!!, seat, terminalSelf)
                meldSlotL = base - 3 * value
            }
            "meld_kind" -> curMeld = CurMeld(REVERSE_MELDS[value])
            "meld_tile" -> {
                curMeld!!.tile = value
                if (curMeld!!.kind == "concealed_kong") completeMeld()
            }
            "meld_claimed" -> curMeld!!.claimed = value
            "meld_from" -> {
                curMeld!!.from = value
                completeMeld()
            }
            "hand_tile" -> {
                hand += value
                if (view.handObs[seat] == null) {
                    pool[value]--
                    poolSum--
                }
                if (hand.size >= meldSlotL) {
                    hands[seat] = hand.toList()
                    meldsBySeat[seat] = meldsDone.toList()
                }
            }
            "end" -> Unit
            else -> throw IllegalArgumentException("unknown kind $kind")
        }
    }

    private fun completeMeld() {
        val meld = curMeld!!
        val kind = meld.kind
        val tile = meld.tile
        val tiles = meldTilesOf(kind, tile)
        var claimed: Int? = meld.claimed ?: if (kind == "pung" || kind == "kong") tile else null
        var frm: Int? = meld.from
        if (kind == "chow" && frm == null) frm = (seat - 1).mod(4)
        var record = ReverseMeld(kind, tiles.toMutableList(), claimed, frm, meldsDone.size)
        val obs = view.meldsObs[seat]
        if (obs != null) {
            val src = obs[meldsDone.size]
            record = ReverseMeld(src.kind, src.tiles.toMutableList(), src.claimed, src.from, src.order)
        } else {
            for (t in tiles) {
                pool[t]--
                poolSum--
            }
            if (claimed != null && frm != null) {
                val index = reserveEvents.indexOf(frm to claimed)
                if (index >= 0) {
                    reserveEvents.removeAt(index)
                    pool[claimed]++
                    poolSum++
                }
            }
        }
        meldsDone += record
        meldIdx++
        curMeld = null
    }

    fun toPosition(): CompletionPosition {
        val seats = (0..3).map { seat ->
            val handTiles = view.handObs[seat] ?: hands[seat]
                ?: throw IllegalStateException("seat $seat hand not generated")
            val seatMelds = view.meldsObs[seat] ?: meldsBySeat[seat]
                ?: throw IllegalStateException("seat $seat melds not generated")
            CompletionPositionSeat(handTiles.sorted(), seatMelds)
        }
        return CompletionPosition(
            phase = phase ?: throw IllegalStateException("phase not set"),
            actingSeat = actor ?: throw IllegalStateException("actor not set"),
            liveRemaining = stage ?: throw IllegalStateException("stage not set"),
            seats = seats,
        )
    }
}

data class CompletionPositionSeat(val concealed: List<Int>, val melds: List<ReverseMeld>)

data class CompletionPosition(
    val phase: String,
    val actingSeat: Int,
    val liveRemaining: Int,
    val seats: List<CompletionPositionSeat>,
)

// ---------------------------------------------------------------- token template

data class TemplateSpec(val kind: String, val value: Int, val masked: Boolean)

data class CompletionEncoding(
    val tokens: IntArray,
    val labels: IntArray,
    val kinds: IntArray,
    val nextKinds: IntArray,
    val feats: List<FloatArray>,
)

private fun meldValueTokens(meld: ReverseMeld, seat: Int): List<Pair<String, Int>> {
    val kind = meld.kind
    val tile = meld.tiles[0]
    val out = mutableListOf("meld_tile" to tile)
    if (kind == "chow") out += "meld_claimed" to (meld.claimed ?: tile)
    if (kind != "concealed_kong") out += "meld_from" to (meld.from ?: (seat - 1).mod(4))
    return out
}

fun completionTemplateSpecs(position: CompletionPosition, request: PracticeRequest): List<TemplateSpec> {
    val view = RequestView(request)
    val phase = position.phase
    val actor = position.actingSeat
    val stage = position.liveRemaining
    val specs = mutableListOf(
        TemplateSpec("bos", 0, true),
        TemplateSpec("phase", REVERSE_PHASES.indexOf(phase), view.phaseObs != null),
        TemplateSpec("actor", actor, view.actorObs != null),
    )
    // discarder only constrains the actor at after_discard cuts (no spec emitted)
    specs += TemplateSpec("stage", stage, view.stageExact)
    if (phase == "terminal") {
        val handSeat = position.seats[actor]
        val terminalSelf = handSeat.concealed.size + 3 * handSeat.melds.size == 14
        val bothObs = view.handObs[actor] != null && view.meldsObs[actor] != null
        specs += TemplateSpec("terminal_self", if (terminalSelf) 1 else 0, bothObs)
    }
    for (seat in rotatedOrder(actor)) {
        val seatPos = position.seats[seat]
        val melds = seatPos.melds.map {
            normalizeMeld(it.kind, it.tiles, it.claimed, it.from, it.order)
        }
        val handTiles = seatPos.concealed.sorted()
        val meldsMasked = view.meldsObs[seat] != null
        specs += TemplateSpec("n_melds", melds.size, meldsMasked)
        for (meld in melds) {
            specs += TemplateSpec("meld_kind", REVERSE_MELDS.indexOf(meld.kind), meldsMasked)
            for ((kind, value) in meldValueTokens(meld, seat)) {
                specs += TemplateSpec(kind, value, meldsMasked)
            }
        }
        val handMasked = view.handObs[seat] != null
        for (t in handTiles) specs += TemplateSpec("hand_tile", t, handMasked)
    }
    specs += TemplateSpec("end", 0, false)
    return specs
}

fun encodeCompletion(position: CompletionPosition, request: PracticeRequest): CompletionEncoding {
    val view = RequestView(request)
    val specs = completionTemplateSpecs(position, request)
    val tokens = IntArray(specs.size)
    val labels = IntArray(specs.size)
    val kinds = IntArray(specs.size)
    val nextKinds = IntArray(specs.size)
    val feats = mutableListOf<FloatArray>()
    val state = SamplerState(view)
    for ((i, spec) in specs.withIndex()) {
        tokens[i] = COMPLETION_OFFSETS.getValue(spec.kind) + spec.value
        labels[i] = if (spec.masked) -1 else tokens[i]
        kinds[i] = COMPLETION_KIND_ORDER.indexOf(spec.kind)
        state.advance(spec.kind, spec.value)
        val nextKind = state.nextKind()
        feats += state.stepFeat(nextKind)
        nextKinds[i] = COMPLETION_KIND_ORDER.indexOf(nextKind)
    }
    check(state.pool.min() >= 0) { "negative pool in encodeCompletion" }
    return CompletionEncoding(tokens, labels, kinds, nextKinds, feats)
}
