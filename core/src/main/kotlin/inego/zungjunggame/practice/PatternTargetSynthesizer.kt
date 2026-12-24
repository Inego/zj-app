package inego.zungjunggame.practice

import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engine.SeatWinds
import inego.zungjunggame.engine.Tiles
import kotlin.random.Random

class PatternSynthesisException(message: String) : Exception(message)

/**
 * Constructive synthesizer of winning terminal hands X (Task 3.1).
 *
 * Hands are built set-by-set (mandatory pattern skeletons first, then
 * constraint-guided free sets/pair under 4-copy conservation), never by
 * rejection-sampling raw tile multisets. Every candidate is ground-truth
 * checked with [Scoring.computeHandScoreDetails] against the required
 * patterns and their minimum counts before a [PracticeRequest] is
 * emitted. Terminal shape defaults to a 14-tile self-draw (phase
 * after_draw; after_supplement when a concealed kong was just declared),
 * except NINE_GATES, emitted as a 13-tile discard-win so every legal wait
 * completes it.
 */
object PatternTargetSynthesizer {

    data class SynthesizedTarget(
        val request: PracticeRequest,
        val patterns: Set<String>,
        val playerSeat: Int,
        val dealer: Int,
        val concealed: List<Int>,
        val melds: List<RequestMeld>,
        val phase: String,
        val discardWin: Boolean,
        val winningTile: Int,
    )

    private const val MAX_CONSTRUCTIONS = 300

    fun synthesize(
        patterns: Set<String>,
        difficulty: PracticeDifficulty,
        playerSeat: Int = 0,
        dealer: Int = playerSeat,
        allowChickenHands: Boolean = false,
        rng: Random,
    ): SynthesizedTarget = synthesize(PracticeGoals(patterns), difficulty, playerSeat, dealer, allowChickenHands, rng)

    fun synthesize(
        goals: PracticeGoals,
        difficulty: PracticeDifficulty,
        playerSeat: Int = 0,
        dealer: Int = playerSeat,
        allowChickenHands: Boolean = false,
        rng: Random,
    ): SynthesizedTarget {
        val patterns = goals.patterns
        when (val validation = PatternCatalog.validateCombo(goals)) {
            is ComboValidation.Invalid ->
                throw PatternSynthesisException("invalid combo: ${validation.reason}")
            ComboValidation.Valid -> Unit
        }
        repeat(MAX_CONSTRUCTIONS) {
            val built = when {
                PatternIds.THIRTEEN_TERMINALS in patterns ->
                    tryThirteenTerminals(patterns, difficulty, playerSeat, dealer, allowChickenHands, rng)
                PatternIds.SEVEN_PAIRS in patterns ->
                    trySevenPairs(patterns, difficulty, playerSeat, dealer, allowChickenHands, rng)
                PatternIds.NINE_GATES in patterns ->
                    tryNineGates(patterns, difficulty, playerSeat, dealer, allowChickenHands, rng)
                else -> tryRegular(goals, difficulty, playerSeat, dealer, allowChickenHands, rng)
            }
            if (built != null) return built
        }
        throw PatternSynthesisException("no valid hand for $goals in $MAX_CONSTRUCTIONS constructions")
    }

    /** Rebuilds the scoring [PlayerState] for an emitted target (test/verifier aid). */
    fun synthesizedPlayerState(target: SynthesizedTarget): PlayerState {
        val ps = PlayerState()
        for (tile in target.concealed) ps.concealed[tile]++
        for (meld in target.melds) {
            when (meld.kind) {
                "chow" -> {
                    val first = meld.tiles.min()
                    val chowIndex = (first / 9) * 7 + (first % 9)
                    ps.recordMeldExposure(
                        PlayerState.MELD_CHOW, chowIndex,
                        claimTile = meld.claimed ?: first,
                        from = meld.from ?: (target.playerSeat + 3) % 4,
                    )
                }
                "pung" -> ps.recordMeldExposure(
                    PlayerState.MELD_SET, meld.tiles[0], claimTile = meld.tiles[0],
                    from = meld.from ?: (target.playerSeat + 3) % 4,
                    setState = PlayerState.PK_OPEN_PUNG,
                )
                "kong" -> ps.recordMeldExposure(
                    PlayerState.MELD_SET, meld.tiles[0], claimTile = meld.tiles[0],
                    from = meld.from ?: (target.playerSeat + 3) % 4,
                    setState = PlayerState.PK_OPEN_KONG,
                )
                "concealed_kong" -> ps.recordMeldExposure(
                    PlayerState.MELD_SET, meld.tiles[0],
                    setState = PlayerState.PK_CONCEALED_KONG,
                )
                else -> throw PatternSynthesisException("unknown meld kind ${meld.kind}")
            }
        }
        return ps
    }

    // ------------------------------------------------------------ ground truth

    /** Returns a winning tile for which Scoring emits all required patterns, or null. */
    private fun groundTruthWinningTile(
        goals: PracticeGoals,
        playerSeat: Int,
        dealer: Int,
        allowChickenHands: Boolean,
        concealed: List<Int>,
        melds: List<RequestMeld>,
        discardWin: Boolean,
        winCandidates: List<Int>,
    ): Int? {
        val target = SynthesizedTarget(
            request = PracticeRequest(), patterns = goals.patterns, playerSeat = playerSeat, dealer = dealer,
            concealed = concealed, melds = melds, phase = "", discardWin = discardWin, winningTile = -1,
        )
        val base = synthesizedPlayerState(target)
        for (wt in winCandidates.distinct()) {
            if (wt !in 0 until NUM_TILE_TYPES) continue
            val ps = base.copy()
            var claimedDiscard = -1
            if (discardWin) {
                if (ps.concealed[wt] >= 4) continue
                ps.concealed[wt]++
                claimedDiscard = wt
            }
            val details = Scoring.computeHandScoreDetails(
                ps, playerSeat, dealer,
                allowChickenHands = allowChickenHands,
                claimedDiscard = claimedDiscard,
                winningTile = wt,
            )
            if (goals.satisfiedBy(details)) return wt
        }
        return null
    }

    private fun buildRequest(
        patterns: Set<String>,
        difficulty: PracticeDifficulty,
        playerSeat: Int,
        dealer: Int,
        allowChickenHands: Boolean,
        concealed: List<Int>,
        melds: List<RequestMeld>,
        phase: String,
        discarder: Int?,
        history: List<HistoryEvent> = emptyList(),
    ): PracticeRequest = PracticeRequest(
        target = PracticeTarget(
            seats = mapOf(
                playerSeat to SeatObservation(
                    concealed = concealed.sorted(),
                    melds = melds,
                ),
            ),
            phase = phase,
            actingSeat = playerSeat,
            dealer = if (PatternIds.VALUE_HONOR_SETS in patterns) dealer else null,
            discarder = discarder,
            allowChickenHands = allowChickenHands,
            liveRemaining = LiveRemaining(min = difficulty.liveRange.first, max = difficulty.liveRange.last),
            history = history,
        ),
    )

    // ------------------------------------------------------------ dedicated builders

    private fun tryThirteenTerminals(
        patterns: Set<String>, difficulty: PracticeDifficulty, playerSeat: Int, dealer: Int,
        allowChickenHands: Boolean, rng: Random,
    ): SynthesizedTarget? {
        val types = listOf(0, 8, 9, 17, 18, 26, 27, 28, 29, 30, 31, 32, 33)
        val pairTile = types[rng.nextInt(types.size)]
        val concealed = (types + pairTile).sorted()
        val wt = groundTruthWinningTile(
            PracticeGoals(patterns), playerSeat, dealer, allowChickenHands, concealed, emptyList(),
            discardWin = false, winCandidates = listOf(pairTile),
        ) ?: return null
        return SynthesizedTarget(
            request = buildRequest(patterns, difficulty, playerSeat, dealer, allowChickenHands, concealed, emptyList(), "after_draw", null),
            patterns = patterns, playerSeat = playerSeat, dealer = dealer,
            concealed = concealed, melds = emptyList(), phase = "after_draw",
            discardWin = false, winningTile = wt,
        )
    }

    private fun trySevenPairs(
        patterns: Set<String>, difficulty: PracticeDifficulty, playerSeat: Int, dealer: Int,
        allowChickenHands: Boolean, rng: Random,
    ): SynthesizedTarget? {
        fun suitedTerminalTiles(): List<Int> =
            (0..2).flatMap { suit -> listOf(suit * 9, suit * 9 + 8) }
        val types: List<Int> = when {
            PatternIds.PURE_ONE_SUIT in patterns && PatternIds.NO_TERMINALS in patterns -> {
                val suit = rng.nextInt(3)
                (1..7).map { suit * 9 + it }.shuffled(rng).take(7)
            }
            PatternIds.PURE_ONE_SUIT in patterns -> {
                val suit = rng.nextInt(3)
                (0..8).map { suit * 9 + it }.shuffled(rng).take(7)
            }
            PatternIds.MIXED_ONE_SUIT in patterns -> {
                val suit = rng.nextInt(3)
                val honorCount = rng.nextInt(1, 4)
                (0..8).map { suit * 9 + it }.shuffled(rng).take(7 - honorCount) +
                    (27..33).shuffled(rng).take(honorCount)
            }
            PatternIds.MIXED_GREATER_TERMINALS in patterns -> {
                val terminals = suitedTerminalTiles().shuffled(rng)
                val honors = (27..33).shuffled(rng)
                val termCount = rng.nextInt(2, 6)
                terminals.take(termCount) + honors.take(7 - termCount)
            }
            PatternIds.NO_TERMINALS in patterns -> {
                val pool = (0..2).flatMap { suit -> (1..7).map { suit * 9 + it } }
                pool.shuffled(rng).take(7)
            }
            else -> (0..33).shuffled(rng).take(7)
        }
        if (types.size != 7 || types.distinct().size != 7) return null
        val concealed = types.flatMap { listOf(it, it) }.sorted()
        val wt = groundTruthWinningTile(
            PracticeGoals(patterns), playerSeat, dealer, allowChickenHands, concealed, emptyList(),
            discardWin = false, winCandidates = types,
        ) ?: return null
        return SynthesizedTarget(
            request = buildRequest(patterns, difficulty, playerSeat, dealer, allowChickenHands, concealed, emptyList(), "after_draw", null),
            patterns = patterns, playerSeat = playerSeat, dealer = dealer,
            concealed = concealed, melds = emptyList(), phase = "after_draw",
            discardWin = false, winningTile = wt,
        )
    }

    private fun tryNineGates(
        patterns: Set<String>, difficulty: PracticeDifficulty, playerSeat: Int, dealer: Int,
        allowChickenHands: Boolean, rng: Random,
    ): SynthesizedTarget? {
        val suit = rng.nextInt(3)
        val base = suit * 9
        val concealed = mutableListOf<Int>()
        for (rank in 0..8) repeat(if (rank == 0 || rank == 8) 3 else 1) { concealed += base + rank }
        val sorted = concealed.sorted()
        val wt = groundTruthWinningTile(
            PracticeGoals(patterns), playerSeat, dealer, allowChickenHands, sorted, emptyList(),
            discardWin = true, winCandidates = (0..8).map { base + it },
        ) ?: return null
        val discarder = (playerSeat + 3) % 4
        // Pin the winning discard itself via history: the decoder consumes
        // the pinned history discard verbatim at the after_discard boundary,
        // guaranteeing the discarded tile is a suit tile that completes
        // Nine Gates (any rank does).
        val pinnedHistory = listOf(HistoryEvent(discarder, base + 4))
        return SynthesizedTarget(
            request = buildRequest(patterns, difficulty, playerSeat, dealer, allowChickenHands, sorted, emptyList(), "after_discard", discarder, pinnedHistory),
            patterns = patterns, playerSeat = playerSeat, dealer = dealer,
            concealed = sorted, melds = emptyList(), phase = "after_discard",
            discardWin = true, winningTile = wt,
        )
    }

    // ------------------------------------------------------------ regular builder

    private sealed interface SetSpec {
        val tiles: List<Int>
        data class Chow(val base: Int) : SetSpec {
            override val tiles: List<Int> get() = listOf(base, base + 1, base + 2)
        }
        data class Triplet(val tile: Int) : SetSpec {
            override val tiles: List<Int> get() = listOf(tile, tile, tile)
        }
    }

    private fun tryRegular(
        goals: PracticeGoals, difficulty: PracticeDifficulty, playerSeat: Int, dealer: Int,
        allowChickenHands: Boolean, rng: Random,
    ): SynthesizedTarget? {
        val patterns = goals.patterns
        fun has(id: String) = id in patterns

        val suitFixed: Int? = when {
            has(PatternIds.PURE_ONE_SUIT) || has(PatternIds.MIXED_ONE_SUIT) -> rng.nextInt(3)
            else -> null
        }
        val lesser = has(PatternIds.MIXED_LESSER_TERMINALS) || has(PatternIds.PURE_LESSER_TERMINALS)
        val greater = has(PatternIds.MIXED_GREATER_TERMINALS) || has(PatternIds.PURE_GREATER_TERMINALS)
        val pureTerminalDomain = has(PatternIds.PURE_LESSER_TERMINALS) || has(PatternIds.PURE_GREATER_TERMINALS)

        fun isTerminalTile(tile: Int) = tile < 27 && (tile % 9 == 0 || tile % 9 == 8)
        fun tileDomainOk(tile: Int): Boolean {
            if (has(PatternIds.ALL_HONORS)) return tile >= 27
            if (pureTerminalDomain) {
                if (!isTerminalTile(tile)) return false
            } else if (lesser || greater) {
                if (!(tile >= 27 || isTerminalTile(tile))) return false
            }
            if (has(PatternIds.PURE_ONE_SUIT)) {
                if (tile >= 27 || tile / 9 != suitFixed) return false
            }
            if (has(PatternIds.MIXED_ONE_SUIT)) {
                if (tile < 27 && tile / 9 != suitFixed) return false
            }
            if (has(PatternIds.NO_TERMINALS)) {
                if (tile >= 27 || tile % 9 !in 1..7) return false
            }
            return true
        }
        fun chowDomainOk(base: Int): Boolean {
            if (base < 0 || base > 26 || base % 9 > 6) return false
            // Lesser-terminals chows are exactly 123/789; their middle tiles
            // are simples, so the terminal-or-honor restriction that governs
            // triplet/pair tiles must not be applied per chow tile.
            if (lesser && base % 9 != 0 && base % 9 != 6) return false
            if (greater) return false
            if (has(PatternIds.ALL_HONORS)) return false
            if ((has(PatternIds.PURE_ONE_SUIT) || has(PatternIds.MIXED_ONE_SUIT)) && base / 9 != suitFixed) return false
            if (has(PatternIds.NO_TERMINALS) && base % 9 !in 1..5) return false
            return true
        }

        val counts = IntArray(NUM_TILE_TYPES)
        val sets = mutableListOf<SetSpec>()
        var pairFixed: Int? = null
        var pairNonWind = false
        var identicalBase = -1
        var consecutiveSuit = -1
        var consecutiveStart = -1

        fun addSet(spec: SetSpec): Boolean {
            if (sets.size >= 4) return false
            val need = spec.tiles.groupingBy { it }.eachCount()
            for ((tile, n) in need) if (counts[tile] + n > 4) return false
            for ((tile, n) in need) counts[tile] += n
            sets += spec
            return true
        }
        fun chowBases(): List<Int> = (0..26).filter { it % 9 <= 6 && chowDomainOk(it) }
        fun tripletTiles(): List<Int> = (0..33).filter { tileDomainOk(it) }

        // --- mandatory skeletons ---
        if (has(PatternIds.NINE_TILE_STRAIGHT)) {
            val suit = suitFixed ?: rng.nextInt(3)
            for (offset in listOf(0, 3, 6)) {
                if (!addSet(SetSpec.Chow(suit * 9 + offset))) return null
            }
        }
        if (has(PatternIds.THREE_SIMILAR_SEQUENCES)) {
            val ranks = (0..6).filter { r -> chowDomainOk(r) && chowDomainOk(9 + r) && chowDomainOk(18 + r) }
            if (ranks.isEmpty()) return null
            val r = ranks[rng.nextInt(ranks.size)]
            for (suit in 0..2) if (!addSet(SetSpec.Chow(suit * 9 + r))) return null
        }
        val identicalStartIndex = sets.size
        when {
            has(PatternIds.TWO_IDENTICAL_SEQUENCES) -> {
                val existing = sets.filterIsInstance<SetSpec.Chow>().map { it.base }
                val base = if (existing.isNotEmpty()) existing[rng.nextInt(existing.size)]
                else {
                    val bases = chowBases()
                    if (bases.isEmpty()) return null
                    bases[rng.nextInt(bases.size)]
                }
                identicalBase = base
                if (!addSet(SetSpec.Chow(base)) || !addSet(SetSpec.Chow(base))) return null
            }
            has(PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE) -> {
                val bases = chowBases().shuffled(rng)
                if (bases.size < 2) return null
                val a = bases[0]; val b = bases[1]
                identicalBase = a
                if (!addSet(SetSpec.Chow(a)) || !addSet(SetSpec.Chow(a)) ||
                    !addSet(SetSpec.Chow(b)) || !addSet(SetSpec.Chow(b))
                ) return null
            }
            has(PatternIds.THREE_IDENTICAL_SEQUENCES) -> {
                val bases = chowBases()
                if (bases.isEmpty()) return null
                identicalBase = bases[rng.nextInt(bases.size)]
                repeat(3) { if (!addSet(SetSpec.Chow(identicalBase))) return null }
            }
            has(PatternIds.FOUR_IDENTICAL_SEQUENCES) -> {
                val bases = chowBases()
                if (bases.isEmpty()) return null
                identicalBase = bases[rng.nextInt(bases.size)]
                repeat(4) { if (!addSet(SetSpec.Chow(identicalBase))) return null }
            }
        }
        if (has(PatternIds.SMALL_THREE_SIMILAR_TRIPLETS) || has(PatternIds.THREE_SIMILAR_TRIPLETS)) {
            val ranks = (0..8).filter { r -> (0..2).all { suit -> tileDomainOk(suit * 9 + r) } }
            if (ranks.isEmpty()) return null
            val r = ranks[rng.nextInt(ranks.size)]
            if (has(PatternIds.THREE_SIMILAR_TRIPLETS)) {
                for (suit in 0..2) if (!addSet(SetSpec.Triplet(suit * 9 + r))) return null
            } else {
                val suits = (0..2).shuffled(rng)
                if (!addSet(SetSpec.Triplet(suits[0] * 9 + r)) ||
                    !addSet(SetSpec.Triplet(suits[1] * 9 + r))
                ) return null
                pairFixed = suits[2] * 9 + r
            }
        }
        if (has(PatternIds.THREE_CONSECUTIVE_TRIPLETS) || has(PatternIds.FOUR_CONSECUTIVE_TRIPLETS)) {
            val count = if (has(PatternIds.FOUR_CONSECUTIVE_TRIPLETS)) 4 else 3
            val suits = listOfNotNull(suitFixed).ifEmpty { (0..2).toList() }
            val options = suits.flatMap { suit ->
                (0..(9 - count)).map { start -> suit to start }
            }.filter { (suit, start) -> (0 until count).all { tileDomainOk(suit * 9 + start + it) } }
            if (options.isEmpty()) return null
            val (suit, start) = options[rng.nextInt(options.size)]
            consecutiveSuit = suit
            consecutiveStart = start
            for (i in 0 until count) if (!addSet(SetSpec.Triplet(suit * 9 + start + i))) return null
        }
        if (has(PatternIds.SMALL_THREE_DRAGONS) || has(PatternIds.BIG_THREE_DRAGONS)) {
            val dragons = listOf(31, 32, 33).shuffled(rng)
            if (has(PatternIds.BIG_THREE_DRAGONS)) {
                for (d in dragons) if (!addSet(SetSpec.Triplet(d))) return null
            } else {
                if (!addSet(SetSpec.Triplet(dragons[0])) || !addSet(SetSpec.Triplet(dragons[1]))) return null
                pairFixed = dragons[2]
            }
        }
        val seatWind = SeatWinds.tileForPlayer(playerSeat, dealer)
        if (has(PatternIds.SMALL_THREE_WINDS) || has(PatternIds.BIG_THREE_WINDS) ||
            has(PatternIds.SMALL_FOUR_WINDS) || has(PatternIds.BIG_FOUR_WINDS)
        ) {
            val winds = (Tiles.EAST..Tiles.NORTH).shuffled(rng).sortedBy {
                goals.minimumValueHonors > 0 && it != seatWind
            }
            when {
                has(PatternIds.BIG_FOUR_WINDS) ->
                    for (w in winds) if (!addSet(SetSpec.Triplet(w))) return null
                has(PatternIds.SMALL_FOUR_WINDS) -> {
                    for (w in winds.take(3)) if (!addSet(SetSpec.Triplet(w))) return null
                    pairFixed = winds[3]
                }
                has(PatternIds.BIG_THREE_WINDS) -> {
                    for (w in winds.take(3)) if (!addSet(SetSpec.Triplet(w))) return null
                    pairNonWind = true
                }
                else -> {
                    if (!addSet(SetSpec.Triplet(winds[0])) || !addSet(SetSpec.Triplet(winds[1]))) return null
                    pairFixed = winds[2]
                }
            }
        }
        if (has(PatternIds.ALL_HONORS)) {
            val honors = (27..33).shuffled(rng).take(4)
            for (h in honors) if (!addSet(SetSpec.Triplet(h))) return null
        }
        if (goals.minimumValueHonors > 0) {
            // Count mandatory sets first. A dragon reserved for the eyes cannot
            // also be a set. Later kong assignment preserves the same count.
            val values = listOf(seatWind, Tiles.RED, Tiles.GREEN, Tiles.WHITE)
            val missing = goals.minimumValueHonors - values.count { counts[it] >= 3 }
            if (missing > 0) {
                val candidates = values.filter { counts[it] == 0 && it != pairFixed && tileDomainOk(it) }
                if (candidates.size < missing) return null
                for (tile in candidates.shuffled(rng).take(missing)) {
                    if (!addSet(SetSpec.Triplet(tile))) return null
                }
            }
        }

        // --- free-set planning ---
        val kongTarget = when {
            has(PatternIds.ONE_KONG) -> 1
            has(PatternIds.TWO_KONGS) -> 2
            has(PatternIds.THREE_KONGS) -> 3
            has(PatternIds.FOUR_KONGS) -> 4
            else -> 0
        }
        val concealedTierTarget: Int? = when {
            has(PatternIds.TWO_CONCEALED_TRIPLETS) -> 2
            has(PatternIds.THREE_CONCEALED_TRIPLETS) -> 3
            has(PatternIds.FOUR_CONCEALED_TRIPLETS) -> 4
            else -> null
        }
        val concealedHand = has(PatternIds.CONCEALED_HAND)
        val tripletOnly = has(PatternIds.ALL_TRIPLETS) || greater || has(PatternIds.ALL_HONORS)
        val chowOnly = has(PatternIds.ALL_SEQUENCES)
        var minTriplets = kongTarget
        if (concealedTierTarget != null) minTriplets = maxOf(minTriplets, concealedTierTarget)
        val exactTriplets: Int? = if (concealedHand && concealedTierTarget != null) concealedTierTarget else null

        fun chowFillOk(base: Int): Boolean {
            val existing = sets.filterIsInstance<SetSpec.Chow>().count { it.base == base }
            return when {
                has(PatternIds.TWO_IDENTICAL_SEQUENCES) -> existing == 0
                has(PatternIds.THREE_IDENTICAL_SEQUENCES) -> base != identicalBase
                has(PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE) -> existing == 0
                else -> true
            }
        }
        fun tripletFillOk(tile: Int): Boolean {
            if ((has(PatternIds.SMALL_THREE_WINDS) || has(PatternIds.BIG_THREE_WINDS) ||
                    has(PatternIds.SMALL_FOUR_WINDS) || has(PatternIds.BIG_FOUR_WINDS)) && tile in 27..30
            ) return false
            if ((has(PatternIds.SMALL_THREE_DRAGONS) || has(PatternIds.BIG_THREE_DRAGONS)) && tile >= 31) return false
            if (consecutiveSuit >= 0 && tile / 9 == consecutiveSuit && has(PatternIds.THREE_CONSECUTIVE_TRIPLETS)) {
                val rank = tile % 9
                if (rank == consecutiveStart - 1 || rank == consecutiveStart + 3) return false
            }
            return true
        }

        var fillSlot = 0
        var needsLesserChow = lesser && sets.none { it is SetSpec.Chow }
        while (sets.size < 4) {
            val remainingSlots = 4 - sets.size
            val tripletSetsSoFar = sets.count { it is SetSpec.Triplet }
            var placed = false
            var tries = 0
            while (!placed && tries < 80) {
                tries++
                val wantTriplet = when {
                    tripletOnly -> true
                    chowOnly -> false
                    exactTriplets != null -> tripletSetsSoFar < exactTriplets
                    needsLesserChow && fillSlot == 0 -> false
                    minTriplets - tripletSetsSoFar >= remainingSlots -> true
                    else -> rng.nextBoolean()
                }
                if (wantTriplet) {
                    val candidates = tripletTiles().filter { tripletFillOk(it) }.shuffled(rng)
                    for (tile in candidates) {
                        if (addSet(SetSpec.Triplet(tile))) { placed = true; break }
                    }
                } else {
                    val candidates = chowBases().filter { chowFillOk(it) }.shuffled(rng)
                    for (base in candidates) {
                        if (addSet(SetSpec.Chow(base))) { placed = true; break }
                    }
                }
            }
            if (!placed) return null
            if (sets.last() is SetSpec.Chow) needsLesserChow = false
            fillSlot++
        }
        if (lesser && sets.none { it is SetSpec.Chow }) return null
        if (exactTriplets != null && sets.count { it is SetSpec.Triplet } != exactTriplets) return null

        // --- pair ---
        val needHonorTile = (has(PatternIds.MIXED_ONE_SUIT) || has(PatternIds.MIXED_LESSER_TERMINALS) ||
            has(PatternIds.MIXED_GREATER_TERMINALS)) &&
            sets.flatMap { it.tiles }.none { it >= 27 }
        val pairTile: Int = if (pairFixed != null) {
            val fixed = pairFixed
            if (counts[fixed] + 2 > 4) return null
            fixed
        } else {
            val candidates = (0..33).filter { tile ->
                tileDomainOk(tile) && counts[tile] + 2 <= 4 &&
                    (!needHonorTile || tile >= 27) &&
                    (!pairNonWind || tile !in 27..30)
            }
            if (candidates.isEmpty()) return null
            candidates[rng.nextInt(candidates.size)]
        }
        counts[pairTile] += 2

        // --- meld assignment ---
        val tripletIndices = sets.withIndex().filter { it.value is SetSpec.Triplet }.map { it.index }
        val kongSafe = tripletIndices.filter { idx ->
            val tile = (sets[idx] as SetSpec.Triplet).tile
            counts[tile] == 3 // the fourth copy becomes the kong tile
        }
        if (kongSafe.size < kongTarget) return null
        val kongSets = kongSafe.shuffled(rng).take(kongTarget).toSet()
        val openPungs = mutableSetOf<Int>()
        // Kongs are emitted as concealed kongs at an after_supplement
        // boundary (the canonical post-declaration state): they count as
        // concealed triplets here. Excess concealed triplets become open
        // pungs to hit an exact tier target.
        var concealedTriplets = tripletIndices.size
        if (concealedTierTarget != null) {
            while (concealedTriplets > concealedTierTarget) {
                val convertible = tripletIndices.firstOrNull { it !in kongSets && it !in openPungs }
                    ?: return null
                openPungs += convertible
                concealedTriplets--
            }
            if (concealedTriplets != concealedTierTarget) return null
        }

        // Three identical chows declared as open chow melds: concealed, the
        // same tiles re-decompose as three consecutive concealed triplets
        // (135 pts) beating the identical decomposition (130), so Scoring
        // would drop the 5.1.3 component. As melds they are counted from
        // openChows regardless of the concealed decomposition. (Not used
        // under CONCEALED_HAND, where the combo must stay concealed.)
        val identicalCount = when {
            has(PatternIds.THREE_IDENTICAL_SEQUENCES) -> 3
            has(PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE) -> 4
            has(PatternIds.FOUR_IDENTICAL_SEQUENCES) -> 4
            has(PatternIds.TWO_IDENTICAL_SEQUENCES) -> 2
            else -> 0
        }
        val openChowIndices: Set<Int> =
            if (has(PatternIds.THREE_IDENTICAL_SEQUENCES) && !concealedHand) {
                (identicalStartIndex until identicalStartIndex + identicalCount).toSet()
            } else emptySet()

        val concealedTiles = mutableListOf<Int>()
        val melds = mutableListOf<RequestMeld>()
        var anyConcealedKong = false
        sets.forEachIndexed { idx, spec ->
            when (spec) {
                is SetSpec.Chow -> {
                    if (idx in openChowIndices) {
                        // Open melds must carry a concrete `from`: a null
                        // from makes CompletionTemplate's meld_from mask
                        // all-false ("empty mask for meld_from") and Stage 1
                        // can never complete. Chows are claimed from the
                        // left-hand player; order is the meld slot index.
                        melds += RequestMeld(
                            "chow", spec.tiles, spec.tiles[rng.nextInt(spec.tiles.size)],
                            from = (playerSeat + 3) % 4, order = melds.size,
                        )
                    } else {
                        concealedTiles += spec.tiles
                    }
                }
                is SetSpec.Triplet -> {
                    val t = spec.tile
                    if (idx in kongSets) {
                        anyConcealedKong = true
                        melds += RequestMeld(
                            "concealed_kong", List(4) { t }, claimed = null, from = null, order = melds.size,
                        )
                    } else if (idx in openPungs) {
                        val from = (playerSeat + 1 + rng.nextInt(3)) % 4
                        melds += RequestMeld("pung", List(3) { t }, t, from = from, order = melds.size)
                    } else {
                        concealedTiles += spec.tiles
                    }
                }
            }
        }
        concealedTiles += pairTile
        concealedTiles += pairTile

        val phase = if (anyConcealedKong) "after_supplement" else "after_draw"
        val sortedConcealed = concealedTiles.sorted()
        val wt = groundTruthWinningTile(
            goals, playerSeat, dealer, allowChickenHands, sortedConcealed, melds,
            discardWin = false, winCandidates = sortedConcealed,
        ) ?: return null
        return SynthesizedTarget(
            request = buildRequest(patterns, difficulty, playerSeat, dealer, allowChickenHands, sortedConcealed, melds, phase, null),
            patterns = patterns, playerSeat = playerSeat, dealer = dealer,
            concealed = sortedConcealed, melds = melds, phase = phase,
            discardWin = false, winningTile = wt,
        )
    }
}
