package inego.zungjunggame.practice

import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engine.SeatWinds
import kotlin.random.Random

class PatternSynthesisException(message: String) : Exception(message)

/**
 * Constructive synthesizer of winning terminal hands X (Task 3.1).
 *
 * Regular hands use scorer-derived catalog templates. Every candidate is
 * checked with [Scoring.computeHandScoreDetails] against the required
 * patterns and their minimum counts before a [PracticeRequest] is
 * emitted. Discard targets reserve the exact winning tile in history.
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
        val templates by lazy { PracticeCompatibility.candidates(goals, rng) }
        repeat(MAX_CONSTRUCTIONS) { attempt ->
            val built = when {
                PatternIds.THIRTEEN_TERMINALS in patterns ->
                    tryThirteenTerminals(patterns, difficulty, playerSeat, dealer, allowChickenHands, rng)
                PatternIds.SEVEN_PAIRS in patterns ->
                    trySevenPairs(patterns, difficulty, playerSeat, dealer, allowChickenHands, rng)
                PatternIds.NINE_GATES in patterns ->
                    tryNineGates(patterns, difficulty, playerSeat, dealer, allowChickenHands, rng)
                attempt / 2 >= templates.size -> throw PatternSynthesisException("catalog exhausted for $goals")
                else -> fromTemplate(
                    templates[attempt / 2], goals, difficulty, playerSeat, dealer,
                    allowChickenHands, rng, vary = attempt % 2 == 0,
                )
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
                (1..7).map { suit * 9 + it }.flatMap { listOf(it, it) }.shuffled(rng).take(7)
            }
            PatternIds.MIXED_ONE_SUIT in patterns && PatternIds.MIXED_GREATER_TERMINALS in patterns -> {
                val base = rng.nextInt(3) * 9
                listOf(base, base + 8) + (27..33).shuffled(rng).take(5)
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
        if (types.size != 7 || types.groupingBy { it }.eachCount().values.any { it > 2 }) return null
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

    // A catalog row contains four meld codes followed by eyes, kong and
    // exposure bitsets, and the winning discard (-1 for a draw).
    private fun fromTemplate(
        template: PracticeCompatibility.Template, goals: PracticeGoals, difficulty: PracticeDifficulty,
        playerSeat: Int, dealer: Int, allowChickenHands: Boolean, rng: Random, vary: Boolean,
    ): SynthesizedTarget? {
        val seatWind = SeatWinds.tileForPlayer(playerSeat, dealer)
        fun order(values: List<Int>) = if (vary) values.shuffled(rng) else values
        val suits = order(listOf(0, 1, 2))
        val winds = listOf(seatWind) + order((27..30).filter { it != seatWind })
        val dragons = order(listOf(31, 32, 33))
        val reflect = vary && rng.nextBoolean()
        // Vary ranks consistently across suits so similar sets stay aligned.
        // Keep runs intact, and leave terminal goals at the edges. The scorer
        // rechecks the transformed arrangement before it becomes a request.
        val preserveRanks = goals.patterns.any {
            it == PatternIds.THREE_CONSECUTIVE_TRIPLETS || it == PatternIds.FOUR_CONSECUTIVE_TRIPLETS ||
                it == PatternIds.NINE_TILE_STRAIGHT || it == PatternIds.MIXED_LESSER_TERMINALS ||
                it == PatternIds.PURE_LESSER_TERMINALS || it == PatternIds.MIXED_GREATER_TERMINALS ||
                it == PatternIds.PURE_GREATER_TERMINALS
        }
        fun ranks(last: Int): List<Int> {
            val values = (0..last).toList()
            if (!vary || preserveRanks) return values
            if (PatternIds.NO_TERMINALS in goals.patterns) {
                return listOf(0) + (1 until last).shuffled(rng) + last
            }
            return values.shuffled(rng)
        }
        val setRanks = ranks(8)
        val chowRanks = ranks(6)
        fun tile(t: Int): Int = when {
            t >= 31 -> dragons[t - 31]
            t >= 27 -> winds[t - 27]
            else -> suits[t / 9] * 9 + if (reflect) 8 - setRanks[t % 9] else setRanks[t % 9]
        }
        val concealed = mutableListOf(tile(template.eyes), tile(template.eyes))
        val melds = mutableListOf<RequestMeld>()
        val left = (playerSeat + 3) % 4
        for (i in 0..3) {
            val code = template.melds[i]
            val kong = template.kongs and (1 shl i) != 0
            val open = template.exposed and (1 shl i) != 0
            val chow = code >= 34
            val tiles = if (chow) {
                val rank = chowRanks[(code - 34) % 7]
                val base = suits[(code - 34) / 7] * 9 + if (reflect) 6 - rank else rank
                List(3) { base + it }
            } else List(if (kong) 4 else 3) { tile(code) }
            if (!open && !kong) {
                concealed.addAll(tiles)
                continue
            }
            val kind = when {
                chow -> "chow"
                !open -> "concealed_kong"
                kong -> "kong"
                else -> "pung"
            }
            val from = when {
                !open -> null
                chow -> left
                else -> (playerSeat + rng.nextInt(1, 4)) % 4
            }
            melds += RequestMeld(kind, tiles, if (open) tiles.random(rng) else null, from)
        }
        // Reverse decoding of a supplement starts with the last declared kong.
        val ordered = melds.shuffled(rng).sortedBy { "kong" in it.kind }.mapIndexed { i, m -> m.copy(order = i) }
        val discard = template.discard?.let(::tile)
        val counts = IntArray(NUM_TILE_TYPES)
        for (t in concealed) if (++counts[t] > 4) return null
        for (meld in melds) for (t in meld.tiles) if (++counts[t] > 4) return null
        if (discard != null && !concealed.remove(discard)) return null
        concealed.sort()
        val phase = template.phase
        val win = groundTruthWinningTile(
            goals, playerSeat, dealer, allowChickenHands, concealed, ordered,
            discard != null, discard?.let { listOf(it) } ?: concealed,
        ) ?: return null
        val request = buildRequest(
            goals.patterns, difficulty, playerSeat, dealer, allowChickenHands, concealed, ordered,
            phase, discard?.let { left }, discard?.let { listOf(HistoryEvent(left, it)) }.orEmpty(),
        )
        return SynthesizedTarget(
            request, goals.patterns, playerSeat, dealer, concealed, ordered, phase, discard != null, win,
        )
    }
}
