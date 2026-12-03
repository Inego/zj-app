package inego.zungjunggame.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Regression tests for ZJR-001: Seven Pairs must not short-circuit higher-scoring regular
 * 4-sets+pair decompositions (Freedom of Count: concealed 5.1.4 Four Identical Sequences
 * and 5.1.2 Two Identical Sequences Twice), while still preferring Seven Pairs whenever
 * Seven Pairs outscores every regular decomposition.
 */
class SevenPairsRegularOverlapTest {
    @Test
    fun concealedFourIdenticalSequencesBeatsSevenPairs() {
        // 1111m 2222m 3333m 99p: Seven Pairs = 30 vs Four Identical Sequences = 480.
        assertAllScorersAgree(
            ps = hand("1111m 2222m 3333m 99p"),
            expectedScore = 480,
            expectedPatterns = listOf(PatternIds.FOUR_IDENTICAL_SEQUENCES),
        )
    }

    @Test
    fun pureOneSuitFourIdenticalSequencesBeatsSevenPairs() {
        // 2222m 3333m 4444m 55m: Seven Pairs + No Terminals + Pure One Suit = 115 vs 480.
        assertAllScorersAgree(
            ps = hand("2222m 3333m 4444m 55m"),
            expectedScore = 480,
            expectedPatterns = listOf(PatternIds.FOUR_IDENTICAL_SEQUENCES),
        )
    }

    @Test
    fun concealedTwoIdenticalSequencesTwiceBeatsSevenPairs() {
        // 112233m 445566p 99s: Seven Pairs = 30 vs Concealed 5 + All Sequences 5 + 5.1.2 60 = 70.
        val ps = hand("112233m 445566p 99s")
        val expected = listOf(
            PatternIds.CONCEALED_HAND,
            PatternIds.ALL_SEQUENCES,
            PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE,
        )
        assertAllScorersAgree(ps = ps, expectedScore = 70, expectedPatterns = expected)
        // Discard completion still qualifies for Concealed Hand (no open melds).
        assertAllScorersAgree(
            ps = ps,
            claimedDiscard = Tiles.BAMBOO_9,
            expectedScore = 70,
            expectedPatterns = expected,
        )
    }

    @Test
    fun concealedTwoIdenticalSequencesTwiceWithBonusPatternsBeatsSevenPairs() {
        // Pure Lesser Terminals: 5 + 5 + 60 + 50 = 120 vs Seven Pairs = 30.
        assertAllScorersAgree(
            ps = hand("112233m 778899p 99s"),
            expectedScore = 120,
            expectedPatterns = listOf(
                PatternIds.CONCEALED_HAND,
                PatternIds.ALL_SEQUENCES,
                PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE,
                PatternIds.PURE_LESSER_TERMINALS,
            ),
        )

        // Pure One Suit: 5 + 5 + 80 + 60 = 150 vs Seven Pairs + Pure One Suit = 110.
        assertAllScorersAgree(
            ps = hand("112233m 445566m 77m"),
            expectedScore = 150,
            expectedPatterns = listOf(
                PatternIds.CONCEALED_HAND,
                PatternIds.ALL_SEQUENCES,
                PatternIds.PURE_ONE_SUIT,
                PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE,
            ),
        )

        // No Terminals: 5 + 5 + 5 + 60 = 75 vs Seven Pairs + No Terminals = 35.
        assertAllScorersAgree(
            ps = hand("223344m 556677p 88s"),
            expectedScore = 75,
            expectedPatterns = listOf(
                PatternIds.CONCEALED_HAND,
                PatternIds.ALL_SEQUENCES,
                PatternIds.NO_TERMINALS,
                PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE,
            ),
        )
    }

    @Test
    fun sevenPairsStillWinsWhenHigherThanRegularDecomposition() {
        // 1111m 22m 33m 4444m 99s: regular (111m 123m 234m 444m 99s) = 10 (or 5 on 1m claim),
        // while Seven Pairs = 30.
        val mixed = hand("1111m 22m 33m 4444m 99s")
        assertAllScorersAgree(
            ps = mixed,
            expectedScore = 30,
            expectedPatterns = listOf(PatternIds.SEVEN_PAIRS),
        )
        assertAllScorersAgree(
            ps = mixed,
            claimedDiscard = Tiles.CHAR_1,
            expectedScore = 30,
            expectedPatterns = listOf(PatternIds.SEVEN_PAIRS),
        )

        // Pure One Suit: Seven Pairs = 110 vs regular = 90.
        assertAllScorersAgree(
            ps = hand("1111m 22m 33m 4444m 99m"),
            expectedScore = 110,
            expectedPatterns = listOf(PatternIds.SEVEN_PAIRS, PatternIds.PURE_ONE_SUIT),
        )

        // No Terminals: Seven Pairs = 35 vs regular = 15.
        assertAllScorersAgree(
            ps = hand("2222m 33m 44m 5555m 88s"),
            expectedScore = 35,
            expectedPatterns = listOf(PatternIds.SEVEN_PAIRS, PatternIds.NO_TERMINALS),
        )
    }

    @Test
    fun nonOverlappingSevenPairsRemainsUnchangedAcrossAllScorers() {
        assertAllScorersAgree(
            ps = hand("11m 22m 33m 44p 55p 66s 77s"),
            expectedScore = 30,
            expectedPatterns = listOf(PatternIds.SEVEN_PAIRS),
        )
        assertAllScorersAgree(
            ps = hand("EE SS WW NN RR GG BB"),
            expectedScore = 320,
            expectedPatterns = listOf(PatternIds.SEVEN_PAIRS, PatternIds.ALL_HONORS),
        )
    }

    @Test
    fun stateScoringAgreesWithContextualBonusesOnOverlappingHands() {
        // Final Draw (+10) stacks on Two Identical Sequences Twice (70) -> 80.
        val state = GameState()
        state.decisionType = DecisionType.ActOnHand
        state.currentPlayer = 0
        state.lastDrawnPlayer = 0
        state.liveWallSize = 0
        state.players[0].copyFrom(hand("112233m 445566p 99s"))

        val details = Scoring.computeHandScoreDetails(state, winner = 0, includeClaimedDiscard = false)
        assertEquals(80, details.totalScore, "components=${details.components}")
        assertEquals(80, Scoring.computeHandScoreValue(state, winner = 0, includeClaimedDiscard = false))
        assertTrue(details.components.any { it.id == PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE })
        assertTrue(details.components.any { it.id == PatternIds.FINAL_DRAW })

        // Four Identical Sequences (480) is a listed limit: Final Draw does not stack.
        state.players[0].copyFrom(hand("1111m 2222m 3333m 99p"))
        val limitDetails = Scoring.computeHandScoreDetails(state, winner = 0, includeClaimedDiscard = false)
        assertEquals(480, limitDetails.totalScore, "components=${limitDetails.components}")
        assertEquals(480, Scoring.computeHandScoreValue(state, winner = 0, includeClaimedDiscard = false))
        assertEquals(listOf(PatternIds.FOUR_IDENTICAL_SEQUENCES), limitDetails.components.map { it.id })
    }

    private fun assertAllScorersAgree(
        ps: PlayerState,
        claimedDiscard: Int = -1,
        expectedScore: Int,
        expectedPatterns: List<String>,
    ) {
        val details = Scoring.computeHandScoreDetails(
            ps = ps,
            playerIndex = 0,
            eastSeat = 0,
            allowChickenHands = false,
            claimedDiscard = claimedDiscard,
        )
        assertEquals(expectedScore, details.totalScore, "detailed mismatch: ${details.components}")
        assertEquals(expectedPatterns, details.components.map { it.id }, "patterns: ${details.components}")

        val fast = Scoring.computeHandScoreValue(
            ps = ps,
            playerIndex = 0,
            eastSeat = 0,
            allowChickenHands = false,
            claimedDiscard = claimedDiscard,
        )
        assertEquals(expectedScore, fast, "computeHandScoreValue mismatch")

        val knownFalse = Scoring.computeKnownWinningScoreValue(
            ps = ps,
            playerIndex = 0,
            eastSeat = 0,
            allowChickenHands = false,
            claimedDiscard = claimedDiscard,
            knownNoMelds = false,
        )
        assertEquals(expectedScore, knownFalse, "computeKnownWinningScoreValue(knownNoMelds=false) mismatch")

        val knownTrue = Scoring.computeKnownWinningScoreValue(
            ps = ps,
            playerIndex = 0,
            eastSeat = 0,
            allowChickenHands = false,
            claimedDiscard = claimedDiscard,
            knownNoMelds = true,
        )
        assertEquals(expectedScore, knownTrue, "computeKnownWinningScoreValue(knownNoMelds=true) mismatch")
    }

    private fun hand(spec: String): PlayerState {
        val ps = PlayerState()
        for (token in spec.trim().split(' ').filter { it.isNotEmpty() }) {
            if (token.all { it.isLetter() }) {
                for (ch in token) ++ps.concealed[honorTile(ch)]
            } else {
                val suit = token.last().lowercaseChar()
                for (i in 0 until token.length - 1) {
                    val rank = token[i] - '0'
                    require(rank in 1..9) { "bad rank in $token" }
                    ++ps.concealed[suitedTile(suit, rank)]
                }
            }
        }
        return ps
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
