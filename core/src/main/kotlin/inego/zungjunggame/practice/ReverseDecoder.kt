package inego.zungjunggame.practice

import kotlin.math.exp
import kotlin.random.Random
import kotlin.time.TimeSource

/**
 * Port of Python `Decoder.propose` (training/reverse_infer.py) for the
 * production path: Stage-1 sampled S_cut + state-conditioned Stage-2 v2 with
 * KV-cached step decoding and the fused origin table. No oracle/legacy
 * branches, no subprocess waits (terminal waits are computed in-process).
 */
class ReverseDecoder(
    private val backend: ReverseInferenceBackend,
    private val sampler: Stage1Sampler,
    private val kvCache: Stage2EncodeResult,
    private val request: PracticeRequest,
    private val rng: Random,
    private val originStrategy: String = "predicted",
) {
    init {
        require(originStrategy in ORIGIN_STRATEGIES) { "unknown origin strategy $originStrategy" }
    }

    var tokens: Int = 0
        private set

    // Per-attempt state (reset in propose).
    private var tracker: ReverseState? = null
    private val rows = mutableListOf<IntArray>()
    private val stateEmbeds = mutableListOf<F32Tensor>()
    private val stateTiles = mutableListOf<F32Tensor>()
    private var hands: MutableList<MutableList<Int>> = mutableListOf()
    private var melds: MutableList<MutableList<ReverseMeld>> = mutableListOf()
    private var pool: IntArray = IntArray(34)
    private var free: Array<IntArray> = Array(4) { IntArray(34) }
    private var claims: IntArray = IntArray(4)
    private val history = mutableListOf<HistoryEvent>()
    private val forcedDraw = mutableMapOf<Int, Int>()
    private var left: Int = 0

    // KV session state.
    private var selfK: F32Tensor? = null
    private var selfV: F32Tensor? = null
    private var kvStage: Long = 0
    private var kvCumDraws: Long = 0
    private var kvProcessed: Int = 0
    private var kvLast: Stage2StepResult? = null

    private fun emptyCache(): F32Tensor {
        val shape = kvCache.crossK.shape
        return F32Tensor(intArrayOf(shape[0], shape[1], shape[2], 0, shape[4]), FloatArray(0))
    }

    private fun appendStateEmbed() {
        val feature = tracker!!.toFeatures()
        val result = backend.stage2State(feature.feats, feature.meta, feature.live)
        stateEmbeds += result.stateEmbed
        stateTiles += result.stateTiles
    }

    /** Field logit slices for the next row (score_* excluded, as in Python). */
    fun predict(tileHint: Int? = null): Map<String, FloatArray> {
        tokens++
        while (kvProcessed < rows.size) {
            val row = rows[kvProcessed]
            if (row[ReverseStepCodec.DRAW_FIELD_INDEX] > 0) kvCumDraws++
            val out = backend.stage2Step(
                prevRow = row,
                stage = kvStage,
                cumDraws = kvCumDraws,
                pos = kvProcessed.toLong(),
                stateEmbed = stateEmbeds[kvProcessed],
                stateTiles = stateTiles[kvProcessed],
                selfK = selfK!!, selfV = selfV!!,
                crossK = kvCache.crossK, crossV = kvCache.crossV, maskAdd = kvCache.maskAdd,
            )
            selfK = out.newK
            selfV = out.newV
            kvLast = out
            kvProcessed++
        }
        val last = kvLast ?: throw IllegalStateException("kv predict with no processed rows")
        val out = LinkedHashMap<String, FloatArray>()
        for ((name, size) in ReverseStepCodec.FIELDS) {
            if (name.startsWith("score_")) continue
            val offset = ReverseStepCodec.FIELD_OFFSETS.getValue(name)
            out[name] = last.logits.copyOfRange(offset, offset + size)
        }
        out["tile"] = last.tileLogits
        out["draw_tile"] = last.drawTileLogits
        val originRow = if (tileHint != null) tileHint else 35
        out["origin"] = last.originAll.copyOfRange(originRow * 3, originRow * 3 + 3)
        return out
    }

    fun emit(event: RevEvent, draw: RevDraw? = null, source: RevSource? = null) {
        rows += ReverseStepCodec.eventFields(event, draw, source)
        val trk = tracker ?: return
        val visibleEvent: inego.zungjunggame.practice.ReverseEvent = when (event) {
            is ActRevEvent -> ActEvent(event.seat, event.choiceKind, event.payload)
            is ReactRevEvent -> ReactEvent(event.bids.map { bid ->
                bid?.let { Bid(it.kind, it.payload) }
            })
        }
        val step = VisibleStep(
            event = visibleEvent,
            draw = draw?.let { DrawInfo(it.seat, it.tile, it.kind) },
            source = if (event is ReactRevEvent) {
                // Python emit hardcodes rob=False on tracker-visible steps.
                SourceInfo(source!!.seat, source.tile, false)
            } else null,
        )
        try {
            trk.undoStep(step)
        } catch (error: IllegalStateException) {
            throw ReverseRejectedException("state tracker: ${error.message}")
        } catch (error: IllegalArgumentException) {
            throw ReverseRejectedException("state tracker: ${error.message}")
        }
        appendStateEmbed()
    }

    fun winningTiles(seat: Int): Set<Int> {
        val counts = IntArray(34)
        for (tile in hands[seat]) counts[tile]++
        val remaining = IntArray(34) { maxOf(0, pool[it]) }
        return winningWaits(counts, remaining, melds[seat].size)
    }

    fun draw(scores: Map<String, FloatArray>, seat: Int, kind: String): RevDraw {
        val hand = hands[seat]
        val forced = if (originStrategy == "joint") forcedDraw.remove(seat) else null
        val tile: Int
        if (forced != null) {
            if (forced !in hand) throw ReverseRejectedException("forced draw unavailable")
            tile = forced
        } else {
            tile = Stage1Sampler.sampleFromHead(rng, hand.toList(), scores.getValue("draw_tile"))
        }
        hand.remove(tile)
        free[seat][tile] = minOf(free[seat][tile], hand.count { it == tile })
        left--
        if (left < 0) throw ReverseRejectedException("supplement exceeds draw budget")
        return RevDraw(seat, tile, kind)
    }

    fun discard(seat: Int, tile: Int? = null, reserved: Boolean = false) {
        var tileValue: Int
        var originScores: FloatArray? = null
        if (tile == null) {
            val scores = predict()
            originScores = scores.getValue("origin")
            val last = history.lastOrNull()
            if (last != null && last.seat == seat) {
                tileValue = last.payload
                history.removeAt(history.lastIndex)
            } else {
                tileValue = Stage1Sampler.sampleFromHead(
                    rng, (0..33).filter { pool[it] > 0 }, scores.getValue("tile"),
                )
            }
        } else {
            tileValue = tile
            val last = history.lastOrNull()
            if (last != null && last.seat == seat && last.payload == tileValue) {
                history.removeAt(history.lastIndex)
            }
        }
        if (!reserved) {
            if (pool[tileValue] == 0) throw ReverseRejectedException("discard supply")
            pool[tileValue]--
        }
        hands[seat] += tileValue
        if (originStrategy == "predicted" || originStrategy == "joint") {
            originScores = predict(tileValue).getValue("origin")
        }
        val event = ActRevEvent(seat, "Discard", tileValue)
        event.origin = chooseOrigin(originScores, originStrategy)
        if (originStrategy == "joint" && event.origin == "drawn") {
            forcedDraw[seat] = tileValue
        }
        emit(event)
    }

    private fun chooseOrigin(originScores: FloatArray?, strategy: String): String = when (strategy) {
        "baseline" -> "hand"
        "unknown" -> "unknown"
        "predicted", "joint" -> {
            val scores = requireNotNull(originScores)
            val picked = Stage1Sampler.sampleFromHead(rng, listOf(1, 2), scores)
            ReverseStepCodec.ORIGINS[picked]
        }
        else -> throw IllegalArgumentException("unknown origin strategy $strategy")
    }

    fun hiddenClaim(seat: Int, scores: Map<String, FloatArray>, phase: String?): Boolean {
        if (phase == "after_draw" || phase == "after_supplement" || phase == "opening" ||
            melds[seat].isNotEmpty()
        ) return false
        if (free[seat].sum() < 3 || claims[seat] >= 4 || left == 69) return false
        val dealer = request.target.dealer
        val delta: Int? = if (dealer == null) null else (seat - left - dealer).mod(4)
        val forced = delta != null && delta != 0 && left <= 6 && melds.all { it.isEmpty() }
        if (delta == 0 && melds.all { it.isEmpty() }) return false
        if (!forced) {
            val options = listOf(
                ReverseStepCodec.EVENTS.indexOf("DrawWindow"),
                ReverseStepCodec.EVENTS.indexOf("ClaimWindow"),
            )
            if (Stage1Sampler.sampleFromHead(rng, options, scores.getValue("event")) == options[0]) return false
        }
        val source = if (delta != null && delta != 0) (seat - delta).mod(4) else (seat - 1).mod(4)
        val freeElements = mutableListOf<Int>()
        for (t in 0..33) repeat(free[seat][t]) { freeElements += t }
        val returned = freeElements.shuffled(rng).take(3)
        val available = IntArray(34) { pool[it] }
        for (t in returned) available[t]++
        val candidates = mutableListOf<Pair<String, List<Int>>>()
        for (tile in 0..33) {
            if (available[tile] >= 3) candidates += "pung" to List(3) { tile }
            if ((seat - source).mod(4) == 1 && tile < 27 && tile % 9 <= 6 &&
                (0..2).all { available[tile + it] > 0 }
            ) {
                candidates += "chow" to listOf(tile, tile + 1, tile + 2)
            }
        }
        if (candidates.isEmpty()) return false
        val weights = DoubleArray(candidates.size) { i ->
            val (kind, group) = candidates[i]
            val bidIndex = ReverseStepCodec.BIDS.indexOf(kind.replaceFirstChar { it.titlecase() })
            scores.getValue("bid$seat")[bidIndex].toDouble() +
                scores.getValue("payload$seat")[group[0]].toDouble()
        }
        val (kind, group) = candidates[sampleIndex(rng, weights)]
        for (tile in returned) {
            hands[seat].remove(tile)
            free[seat][tile]--
        }
        pool = available
        for (tile in group) pool[tile]--
        claims[seat]++
        melds[seat] += ReverseMeld(kind, group.toMutableList(), null, source, null)
        return true
    }

    private fun sampleIndex(rng: Random, scores: DoubleArray): Int {
        val high = scores.max()
        val weights = DoubleArray(scores.size) { exp(scores[it] - high) }
        return Stage1Sampler.sampleByWeights(rng, scores.indices.toList(), weights)
    }

    fun undoMeld(seat: Int, scores: Map<String, FloatArray>): Int {
        val group = melds[seat].removeAt(melds[seat].lastIndex)
        val kind = group.kind
        val groupTiles = group.tiles.sorted().toMutableList()
        val draw = if ("kong" in kind) draw(scores, seat, "supplement") else null
        if (kind == "concealed_kong") {
            hands[seat].addAll(groupTiles)
            emit(ActRevEvent(seat, "ConcealedKong", groupTiles[0]), draw)
            return seat
        }
        val source = group.from ?: if (kind == "chow") (seat - 1).mod(4)
        else Stage1Sampler.sampleFromHead(rng, (0..3).filter { it != seat }, scores.getValue("seat"))
        val claimed = group.claimed
            ?: Stage1Sampler.sampleFromHead(rng, groupTiles.toList(), scores.getValue("tile"))
        val bid = BidChoice(kind.replaceFirstChar { it.titlecase() }, groupTiles[0])
        groupTiles.remove(claimed)
        hands[seat].addAll(groupTiles)
        emit(reaction(source, seat, bid), draw, RevSource(source, claimed))
        discard(source, claimed, reserved = true)
        return source
    }

    fun takeMeld(seat: Int, scores: Map<String, FloatArray>, phase: String?): Boolean {
        if (melds[seat].isEmpty()) return false
        val kind = melds[seat].last().kind
        if (phase == "after_draw") return false
        if (phase == "after_claim") return "kong" !in kind
        if (phase == "after_supplement") return "kong" in kind
        if (left < 4 * melds[seat].size) return true
        val name = when (kind) {
            "kong" -> "KongWindow"
            "concealed_kong" -> "ConcealedKong"
            else -> "ClaimWindow"
        }
        val allowed = listOf(
            ReverseStepCodec.EVENTS.indexOf("DrawWindow"),
            ReverseStepCodec.EVENTS.indexOf(name),
        )
        return Stage1Sampler.sampleFromHead(rng, allowed, scores.getValue("event")) == allowed[1]
    }

    fun propose(allowChicken: Boolean): Pair<PracticeLine, List<RevDraw>> {
        val position = try {
            sampler.sample(request, rng)
        } catch (error: CompletionRejectedException) {
            throw ReverseRejectedException("completion: ${error.message}")
        }
        val stage = position.liveRemaining
        left = 69 - stage
        kvStage = stage.toLong()
        rows.clear()
        rows += IntArray(ReverseStepCodec.FIELD_COUNT) { -1 }
        forcedDraw.clear()
        selfK = emptyCache()
        selfV = emptyCache()
        kvCumDraws = 0
        kvProcessed = 0
        kvLast = null
        stateEmbeds.clear()
        stateTiles.clear()
        history.clear()
        history += request.target.history

        // Oracle S_cut initialisation (tracker + decoder melds are separate copies).
        val boundary = ReverseBoundary(
            phase = position.phase,
            actingSeat = position.actingSeat,
            liveRemaining = stage,
            seats = position.seats.map { SeatBoundary(it.concealed, it.melds) },
        )
        tracker = ReverseState(boundary)
        val trk = tracker!!
        hands = position.seats.map { it.concealed.toMutableList() }.toMutableList()
        melds = position.seats.map { seatPos ->
            seatPos.melds.map {
                normalizeMeld(it.kind, it.tiles, it.claimed, it.from, it.order)
            }.toMutableList()
        }.toMutableList()
        pool = IntArray(34) { tile ->
            4 - (0..3).sumOf { trk.concealed[it][tile] + trk.meldTiles[it][tile] }
        }
        var phase: String? = position.phase
        var seat = position.actingSeat
        val terminalSelf = phase == "terminal" &&
            (hands[seat].size + 3 * melds[seat].size == 14)
        free = Array(4) { IntArray(34) }
        claims = IntArray(4) { melds[it].size }
        appendStateEmbed()

        if (phase == "after_discard") {
            seat = (seat - 1).mod(4)
            discard(seat)
        } else if (phase == "terminal") {
            if (terminalSelf) {
                emit(ActRevEvent(seat, "Hu", 0))
                phase = "after_draw"
            } else {
                val scores = predict()
                val source = Stage1Sampler.sampleFromHead(
                    rng, (0..3).filter { it != seat }, scores.getValue("seat"),
                )
                val waits = winningTiles(seat)
                val claimed: Int
                val lastHistory = history.lastOrNull()
                if (lastHistory != null && lastHistory.seat == source) {
                    claimed = lastHistory.payload
                    if (claimed !in waits) {
                        throw ReverseRejectedException("history tile does not complete the winner hand")
                    }
                } else {
                    val reserved = IntArray(34)
                    for (e in history) reserved[e.payload]++
                    val options = waits.filter { pool[it] > reserved[it] }
                    if (options.isEmpty()) throw ReverseRejectedException("no winning tile available")
                    claimed = Stage1Sampler.sampleFromHead(rng, options, scores.getValue("tile"))
                }
                if (pool[claimed] == 0) throw ReverseRejectedException("winning tile supply")
                pool[claimed]--
                emit(reaction(source, seat, BidChoice("Hu", 0)), null, RevSource(source, claimed))
                discard(source, claimed, reserved = true)
                seat = source
                phase = null
            }
        }
        while (left > 0 || melds.any { it.isNotEmpty() }) {
            var scores = predict()
            if (takeMeld(seat, scores, phase) || hiddenClaim(seat, scores, phase)) {
                forcedDraw.remove(seat)
                seat = undoMeld(seat, scores)
            } else if (left > 0) {
                if (rows.last()[ReverseStepCodec.FIELD_INDEX.getValue("event")] ==
                    ReverseStepCodec.EVENTS.indexOf("Discard") && left < 69
                ) {
                    val fours = hands[seat].groupingBy { it }.eachCount()
                        .filterValues { it == 4 }.keys.sortedDescending()
                    for (tile in fours) {
                        emit(ActRevEvent(seat, "Keep", tile))
                        scores = predict()
                    }
                }
                val draw = draw(scores, seat, "ordinary")
                seat = (seat - 1).mod(4)
                val lastHistory = history.lastOrNull()
                val tile = if (lastHistory != null && lastHistory.seat == seat) {
                    lastHistory.payload
                } else {
                    val reserved = IntArray(34)
                    for (e in history) reserved[e.payload]++
                    Stage1Sampler.sampleFromHead(
                        rng, (0..33).filter { pool[it] > reserved[it] }, scores.getValue("tile"),
                    )
                }
                emit(reaction(seat), draw, RevSource(seat, tile))
                discard(seat, tile)
            } else {
                throw ReverseRejectedException("unreversed meld")
            }
            phase = null
        }
        if (history.isNotEmpty()) throw ReverseRejectedException("unmatched discard history")
        val dealer = seat
        val targetDealer = request.target.dealer
        if (targetDealer != null && targetDealer != dealer) {
            throw ReverseRejectedException("dealer mismatch")
        }
        val (events, draws) = ReverseStepCodec.finalizeTransitions(rows)
        val wall = ReverseStepCodec.buildWall(hands, dealer, draws, pool, rng)
        val deal = PracticeDeal(
            wallMode = "personal",
            dealer = dealer,
            wall = wall,
            allowChickenHands = request.target.allowChickenHands ?: allowChicken,
        )
        return PracticeLine(deal, events, start = 0, cut = events.size) to draws
    }

    companion object {
        val ORIGIN_STRATEGIES = listOf("baseline", "unknown", "predicted", "joint")

        fun act(seat: Int, name: String, tile: Int): ActRevEvent = ActRevEvent(seat, name, tile, "unknown")

        fun reaction(source: Int, winner: Int? = null, bid: BidChoice? = null): ReactRevEvent {
            val bids = MutableList<BidChoice?>(4) { seat ->
                if (seat == source) null else BidChoice("Pass", 0)
            }
            if (winner != null) bids[winner] = bid
            return ReactRevEvent(bids)
        }
    }
}

/** Full Kotlin+ORT generation entry point (port of `reconstruct`'s loop). */
object ReverseGenerator {
    data class GenerateResult(
        val status: String,
        val traces: List<PracticeVerifier.VerifiedTrace>,
        val attemptsUsed: Int,
        val rejections: Map<String, Int>,
        val elapsedMs: Long,
        val tokens: Int,
    )

    fun generate(
        backend: ReverseInferenceBackend,
        request: PracticeRequest,
        seed: Long,
        maxAttempts: Int = 150,
        allowChickenDefault: Boolean = true,
        originStrategy: String = "predicted",
        samples: Int = 1,
    ): GenerateResult {
        val started = TimeSource.Monotonic.markNow()
        val rng = Random(seed)
        val encoded = ReverseRequestEncoder.encodeRequest(request)
        val flatInputs = IntArray(encoded.size * 20)
        for ((i, row) in encoded.withIndex()) row.copyInto(flatInputs, i * 20)
        val stage1Cache = backend.stage1Encode(flatInputs, encoded.size, 20)
        val stage2Cache = backend.stage2Encode(flatInputs, encoded.size, 20)
        val sampler = Stage1Sampler(backend, stage1Cache)
        val decoder = ReverseDecoder(backend, sampler, stage2Cache, request, rng, originStrategy)

        val accepted = mutableListOf<PracticeVerifier.VerifiedTrace>()
        val seen = mutableSetOf<String>()
        val rejections = LinkedHashMap<String, Int>()
        var used = 0
        for (attempt in 1..maxAttempts) {
            used = attempt
            try {
                val (line, draws) = decoder.propose(allowChickenDefault)
                val verified = PracticeVerifier.verify(request, line, draws)
                val key = dedupKey(verified)
                if (key in seen) throw ReverseRejectedException("duplicate")
                seen += key
                accepted += verified
                if (accepted.size >= samples) break
            } catch (error: ReverseRejectedException) {
                val reason = error.message?.substringBefore(":")?.trim().orEmpty().ifEmpty { "rejected" }
                rejections[reason] = (rejections[reason] ?: 0) + 1
            }
        }
        return GenerateResult(
            status = if (accepted.size >= samples) "verified" else "budget_exhausted",
            traces = accepted,
            attemptsUsed = used,
            rejections = rejections,
            elapsedMs = (TimeSource.Monotonic.markNow() - started).inWholeMilliseconds,
            tokens = decoder.tokens,
        )
    }

    private fun dedupKey(trace: PracticeVerifier.VerifiedTrace): String {
        val sb = StringBuilder()
        for (seat in 0..3) {
            sb.append(trace.openingConcealed[seat].joinToString(",")).append('|')
        }
        sb.append(PracticeTraceSerializer.eventsToJson(trace.events))
        return sb.toString()
    }
}
