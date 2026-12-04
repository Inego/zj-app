package inego.zungjunggame.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScoringTest {
    @Test
    fun chickenHandScoresOne() {
        // 123456789m 123p 11s — all sequences, open? fully concealed chicken with
        // all sequences + concealed + no terminals?  has terminals (1,9).
        // Use a pure chicken: 234567m 234p 234s 55z  -> wait honors.
        // 234m 567m 234p 567p 88s
        val ps = hand("234m 567m 234p 567p 88s")
        val details = Scoring.computeHandScoreDetails(ps, playerIndex = 0)
        assertTrue(details.totalScore > 0, "expected winning hand, got 0")
        // Concealed Hand 5 + All Sequences 5 + No Terminals 5 = 15
        assertEquals(15, details.totalScore)
    }

    @Test
    fun sevenPairsBaseScore() {
        val ps = hand("11m 22m 33m 44p 55p 66s 77s")
        val details = Scoring.computeHandScoreDetails(ps, playerIndex = 0)
        assertTrue(details.totalScore >= 30)
        assertTrue(details.components.any { it.id == PatternIds.SEVEN_PAIRS })
    }

    @Test
    fun thirteenTerminals() {
        val ps = PlayerState()
        // 13 terminals/honors with one pair (1m)
        val tiles = intArrayOf(
            0, 0, // 1m pair
            8, // 9m
            9, // 1p
            17, // 9p
            18, // 1s
            26, // 9s
            27, 28, 29, 30, // winds
            31, 32, 33, // dragons
        )
        for (t in tiles) ++ps.concealed[t]
        val details = Scoring.computeHandScoreDetails(ps, playerIndex = 0)
        assertEquals(160, details.totalScore)
        assertEquals(PatternIds.THIRTEEN_TERMINALS, details.components.single().id)
    }

    @Test
    fun allTriplets() {
        // 111m 222m 333m 444p 55s
        val ps = hand("111m 222m 333m 444p 55s")
        val details = Scoring.computeHandScoreDetails(ps, playerIndex = 0)
        assertTrue(details.components.any { it.id == PatternIds.ALL_TRIPLETS })
        assertTrue(details.totalScore >= 30)
    }

    @Test
    fun nineGatesScoresOnEachOfTheNineWaits() {
        for (extra in 0..8) {
            val ps = hand("1112345678999m")
            val winningTile = Tiles.CHAR_1 + extra
            ++ps.concealed[winningTile]
            val details = Scoring.computeHandScoreDetails(ps, 0, winningTile = winningTile)
            assertEquals(480, details.totalScore, "winning tile $winningTile")
            assertTrue(details.components.any { it.id == PatternIds.NINE_GATES })
        }
    }

    @Test
    fun nineGatesNeedsTheNineWayWaitNotJustTheShape() {
        // `1111m 2345678999m` is the Nine Gates shape. It is the listed limit only
        // when the winning tile was the extra copy (1m); winning on 2m means the
        // pre-win hand was the one-way wait 1111m 345678m 999m.
        val ps = hand("1111m 2345678999m")

        val nineGates = Scoring.computeHandScoreDetails(ps, 0, winningTile = Tiles.CHAR_1)
        assertEquals(480, nineGates.totalScore)
        assertEquals(PatternIds.NINE_GATES, nineGates.components.single().id)

        val oneWay = Scoring.computeHandScoreDetails(ps, 0, winningTile = Tiles.CHAR_2)
        assertTrue(oneWay.components.none { it.id == PatternIds.NINE_GATES })
        assertEquals(125, oneWay.totalScore)
    }

    @Test
    fun statePassesTheSelfDrawnTileToNineGates() {
        val state = GameState()
        state.eastSeat = 0
        state.liveWallSize = 70
        state.handScore = 480
        state.players[0] = hand("1111m 2345678999m")
        state.lastDrawnPlayer = 0
        state.lastDrawnTile = Tiles.CHAR_1

        assertEquals(480, Scoring.computeHandScoreDetails(state).totalScore)
        assertEquals(
            480,
            Scoring.computeHandScoreValue(state, winner = 0, includeClaimedDiscard = false),
        )

        state.lastDrawnTile = Tiles.CHAR_2
        val details = Scoring.computeHandScoreDetails(state)
        assertTrue(details.components.none { it.id == PatternIds.NINE_GATES })
        assertEquals(125, details.totalScore)
        assertEquals(
            125,
            Scoring.computeHandScoreValue(state, winner = 0, includeClaimedDiscard = false),
        )
    }

    @Test
    fun statePassesTheClaimedDiscardToNineGates() {
        val state = GameState()
        state.eastSeat = 0
        state.liveWallSize = 70
        state.players[0] = hand("1112345678999m")
        state.decisionType = DecisionType.ReactToDiscard
        state.lastDiscarder = 3
        state.lastDiscarded = Tiles.CHAR_1

        assertEquals(
            480,
            Scoring.computeHandScoreDetails(state, winner = 0, includeClaimedDiscard = true)
                .totalScore,
        )

        state.players[0] = hand("1111m 345678m 999m")
        state.lastDiscarded = Tiles.CHAR_2
        val details =
            Scoring.computeHandScoreDetails(state, winner = 0, includeClaimedDiscard = true)
        assertTrue(details.components.none { it.id == PatternIds.NINE_GATES })
        assertEquals(125, details.totalScore)
    }

    @Test
    fun regularAllHonorsDoesNotScoreMixedLesserTerminals() {
        // EEE SSS WWW RRR GG: regular All Honors with no terminal tiles.
        val ps = hand("EEESSSWWWRRRGG")
        val details = Scoring.computeHandScoreDetails(ps, playerIndex = 0, allowChickenHands = false)

        val ids = details.components.map { it.id }
        assertTrue(
            PatternIds.MIXED_LESSER_TERMINALS !in ids,
            "All Honors has no terminal, so 8.1.1 must not score: $ids",
        )
        assertEquals(320, details.totalScore, "components: $ids")
        assertEquals(320, details.uncappedTotal, "components: $ids")
    }

    @Test
    fun openTerminalChowWithHonorsStillScoresMixedLesserTerminals() {
        // 123m (open) + EEE SSS WWW + RR: the chow is the only terminal element.
        val ps = PlayerState()
        ps.openChows[0] = 1
        ps.pungsKongs[Tiles.EAST] = PlayerState.PK_OPEN_PUNG
        ps.pungsKongs[Tiles.SOUTH] = PlayerState.PK_OPEN_PUNG
        ps.pungsKongs[Tiles.WEST] = PlayerState.PK_OPEN_PUNG
        ps.concealed[Tiles.RED] = 2

        val details = Scoring.computeHandScoreDetails(ps, playerIndex = 0, allowChickenHands = false)
        assertTrue(
            details.components.any { it.id == PatternIds.MIXED_LESSER_TERMINALS },
            "a terminal chow plus honors is still Mixed Lesser Terminals: ${details.components}",
        )
    }

    // --- ZJR-007: 320-point Listed Limit hands score only their pattern ---------

    @Test
    fun smallFourWindsScoresOnlyItsListedPattern() {
        // 123m EEE SSS WWW NN
        assertListedLimit(hand("123m EEESSSWWWNN"), PatternIds.SMALL_FOUR_WINDS)
    }

    @Test
    fun allHonorsRegularScoresOnlyItsListedPattern() {
        // EEE SSS WWW RRR GG
        assertListedLimit(hand("EEESSSWWWRRRGG"), PatternIds.ALL_HONORS)
    }

    @Test
    fun allHonorsSevenPairsScoresOnlyItsListedPattern() {
        // EE SS WW NN RR GG BB
        assertListedLimit(hand("EE SS WW NN RR GG BB"), PatternIds.ALL_HONORS)
    }

    @Test
    fun compoundLimitBelowTheListedThresholdKeepsAllPatterns() {
        // Official Ex8 core patterns: Pure One-Suit 80 + Three Consecutive
        // Triplets 100 + Four Concealed Triplets 125 + All Triplets 30 +
        // Concealed Hand 5 = 340, plus No Terminals 5 = 345, capped to 320.
        // No single pattern reaches 320, so nothing is dropped.
        val ps = hand("222p 666p 777p 888p 33p")

        val details = Scoring.computeHandScoreDetails(ps, playerIndex = 0, allowChickenHands = false)
        assertEquals(320, details.totalScore, "components: ${details.components}")
        assertEquals(345, details.uncappedTotal, "components: ${details.components}")
        assertTrue(details.components.size >= 5, "components: ${details.components}")
    }

    @Test
    fun listedLimitHandIgnoresContextualIncidentals() {
        // Final Draw (+10) would stack on an ordinary hand, but a Listed Limit
        // hand scores only its single 320 pattern.
        val state = GameState()
        state.decisionType = DecisionType.ActOnHand
        state.currentPlayer = 0
        state.lastDrawnPlayer = 0
        state.liveWallSize = 0
        state.players[0] = hand("EEESSSWWWRRRGG")

        val details = Scoring.computeHandScoreDetails(state, winner = 0, includeClaimedDiscard = false)
        assertEquals(320, details.totalScore, "components: ${details.components}")
        assertEquals(320, details.uncappedTotal, "components: ${details.components}")
        assertEquals(
            listOf(PatternIds.ALL_HONORS),
            details.components.map { it.id },
            "9.x incidentals do not attach to a Listed Limit hand",
        )
        assertEquals(
            320,
            Scoring.computeHandScoreValue(state, winner = 0, includeClaimedDiscard = false),
        )
    }

    private fun assertListedLimit(ps: PlayerState, expectedId: String) {
        val details = Scoring.computeHandScoreDetails(ps, playerIndex = 0, allowChickenHands = false)
        assertEquals(320, details.totalScore, "components: ${details.components}")
        assertEquals(
            320,
            details.uncappedTotal,
            "a listed limit hand has no uncapped overflow: ${details.components}",
        )
        assertEquals(
            listOf(expectedId),
            details.components.map { it.id },
            "a listed limit hand scores only its single highest pattern",
        )
        assertEquals(320, details.components.single().points)
        assertEquals(
            320,
            Scoring.computeHandScoreValue(ps, playerIndex = 0, allowChickenHands = false),
            "fast path must agree with the detailed scorer",
        )
    }

    // --- Series 4.2: a pung completed by the claimed discard is exposed ---------

    /** A discard-reaction state whose winning tile is [claimed]. */
    private fun claimState(claimed: Int): GameState {
        val state = GameState()
        state.liveWallSize = 20 // not the final discard: keeps 9.x incidentals out
        state.decisionType = DecisionType.ReactToDiscard
        state.lastDiscarder = 0
        state.lastDiscarded = claimed
        return state
    }

    private fun deal(state: GameState, seat: Int, spec: String) {
        hand(spec).concealed.copyInto(state.players[seat].concealed)
    }

    private fun concealedTripletIds(details: HandScoreDetails): List<String> =
        details.components.map { it.id }.filter { it.startsWith(PatternIds.CONCEALED_TRIPLETS) }

    @Test
    fun discardClaimCompletingAPungIsNotAConcealedTriplet() {
        // 234m 11p 55s 678s 999s, winning on 1p. The claim builds 111p, so only 999s is
        // still a triplet built entirely from the wall: series 4.2 owes nothing and the
        // hand is worth Concealed Hand alone.
        val state = claimState(Tiles.DOT_1)
        deal(state, seat = 1, spec = "234m 11p 55s 678s 999s")

        val details = Scoring.computeHandScoreDetails(state, winner = 1, includeClaimedDiscard = true)

        assertEquals(emptyList(), concealedTripletIds(details), "components: ${details.components}")
        assertTrue(details.components.any { it.id == PatternIds.CONCEALED_HAND })
        assertEquals(5, details.totalScore, "components: ${details.components}")
    }

    @Test
    fun discardClaimCompletingAChowKeepsTheWallBuiltTriplets() {
        // 111m 777m 345p 78p 55s, winning on 6p. The claim completes 678p, so both pungs
        // came from the wall and Two Concealed Triplets still scores.
        val state = claimState(Tiles.DOT_6)
        deal(state, seat = 1, spec = "111m 777m 345p 78p 55s")

        val details = Scoring.computeHandScoreDetails(state, winner = 1, includeClaimedDiscard = true)

        assertEquals(listOf(PatternIds.TWO_CONCEALED_TRIPLETS), concealedTripletIds(details))
        assertEquals(10, details.totalScore, "components: ${details.components}")
    }

    @Test
    fun selfDrawKeepsTheWallBuiltTriplets() {
        // The same shape drawn from the wall: nothing is claimed, so 4.2 is untouched.
        val ps = hand("111m 777m 345p 678p 55s")

        val details = Scoring.computeHandScoreDetails(
            ps,
            playerIndex = 0,
            allowChickenHands = false,
        )

        assertEquals(listOf(PatternIds.TWO_CONCEALED_TRIPLETS), concealedTripletIds(details))
        assertEquals(10, details.totalScore, "components: ${details.components}")
    }

    @Test
    fun claimedFourthCopyTakesNothingAwayFromThePung() {
        // 33345m 111p 678p 99s, winning on 3m. The claim completes the 345m chow out of the
        // fourth 3m, leaving three wall tiles for the 333m pung, so both pungs still count.
        val state = claimState(Tiles.CHAR_3)
        deal(state, seat = 1, spec = "33345m 111p 678p 99s")

        val details = Scoring.computeHandScoreDetails(state, winner = 1, includeClaimedDiscard = true)

        assertEquals(listOf(PatternIds.TWO_CONCEALED_TRIPLETS), concealedTripletIds(details))
        assertEquals(10, details.totalScore, "components: ${details.components}")
    }

    private fun hand(spec: String): PlayerState {
        val ps = PlayerState()
        val token = StringBuilder()
        fun flush() {
            if (token.isEmpty()) return
            for (tile in parseToken(token.toString())) ++ps.concealed[tile]
            token.clear()
        }
        for (ch in spec) {
            if (ch.isWhitespace()) {
                flush()
            } else {
                token.append(ch)
            }
        }
        flush()
        return ps
    }

    private fun parseToken(token: String): List<Int> {
        require(token.length >= 2)
        val allLetters = token.all { it.isLetter() }
        if (allLetters) {
            return token.map { honorTile(it) }
        }
        val suit = token.last().lowercaseChar()
        return token.dropLast(1).map { ch ->
            require(ch in '1'..'9')
            suitedTile(suit, ch - '0')
        }
    }

    private fun suitedTile(suit: Char, rank: Int): Int = when (suit) {
        'm', 'c' -> Tiles.CHAR_1 + (rank - 1)
        'p', 'd' -> Tiles.DOT_1 + (rank - 1)
        's', 'b' -> Tiles.BAMBOO_1 + (rank - 1)
        else -> error("bad suit $suit")
    }

    private fun honorTile(ch: Char): Int = when (ch.uppercaseChar()) {
        'E' -> Tiles.EAST
        'S' -> Tiles.SOUTH
        'W' -> Tiles.WEST
        'N' -> Tiles.NORTH
        'R' -> Tiles.RED
        'G' -> Tiles.GREEN
        'B' -> Tiles.WHITE
        else -> error("bad honor $ch")
    }
}
