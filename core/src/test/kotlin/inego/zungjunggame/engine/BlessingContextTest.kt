package inego.zungjunggame.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Blessing of Heaven (9.4.1) and Blessing of Earth (9.4.2) context guards.
 *
 * Both patterns apply strictly on the untouched opening table:
 * - Blessing of Heaven: the dealer ([GameState.eastSeat], not hardcoded seat `0`) wins on
 *   their opening 14 tiles before any discard, wall draw, or meld (including a concealed kong).
 * - Blessing of Earth: a non-dealer wins on the dealer's very first discard before any
 *   post-deal wall draw or meld by any seat.
 *
 * Regression guard for two bugs discovered in 10M-deal self-play analysis (`aP`/`acP`
 * open-meld Blessing of Earth hands):
 * 1. Checking only `liveWallSize == INITIAL_DECISION_LIVE_WALL_SIZE` allowed a zero-draw
 *    claim chain (East discards -> seat calls pung/chow & discards -> East calls pung/chow
 *    & discards -> win on East's second discard) to trigger Blessing of Earth even though
 *    melds had already been declared.
 * 2. Hardcoding seat `0` instead of `eastSeat` broke both patterns whenever `eastSeat != 0`.
 *
 * Mirrors `blessing_context.rs` in `zj-server/crates/zj-rules`.
 */
class BlessingContextTest {

    @Test
    fun blessingOfHeavenScoresForEveryEastSeatRotation() {
        for (east in 0 until NUM_PLAYERS) {
            val state = freshOpeningState(east)
            concealedAllSequences14(state.players[east])
            invalidateCaches(state)

            val hu = state.enumerateChoices().asList().first { it.kind == ChoiceKind.Hu }
            assertEquals(165, hu.huScore(), "eastSeat=$east: 5 + 5 + 155")

            state.applyChoice(hu)
            val ids = settlementIds(state)
            assertTrue(
                PatternIds.BLESSING_OF_HEAVEN in ids,
                "eastSeat=$east: expected Blessing of Heaven, got $ids",
            )
            assertEquals(165, state.handScore)
        }
    }

    @Test
    fun turnOneConcealedKongSupplementWinIsWinOnKongNotBlessingOfHeaven() {
        val state = freshOpeningState(0)
        val east = state.players[0]
        east.concealed[Tiles.CHAR_1] = 4
        east.concealed[Tiles.CHAR_4] = 1
        east.concealed[Tiles.CHAR_5] = 1
        east.concealed[Tiles.CHAR_6] = 1
        east.concealed[Tiles.DOT_1] = 1
        east.concealed[Tiles.DOT_2] = 1
        east.concealed[Tiles.DOT_3] = 1
        east.concealed[Tiles.DOT_4] = 1
        east.concealed[Tiles.DOT_5] = 1
        east.concealed[Tiles.DOT_6] = 1
        east.concealed[Tiles.DOT_9] = 1
        invalidateCaches(state)

        val nextDrawIndex = LIVE_WALL_DRAWABLE_SIZE - state.liveWallSize
        state.wall[nextDrawIndex] = Tiles.DOT_9

        state.applyChoice(Choice.concealedKong(Tiles.CHAR_1))
        val hu = state.enumerateChoices().asList().first { it.kind == ChoiceKind.Hu }
        state.applyChoice(hu)

        val ids = settlementIds(state)
        assertTrue(PatternIds.WIN_ON_KONG in ids, "expected Win on Kong, got $ids")
        assertFalse(
            PatternIds.BLESSING_OF_HEAVEN in ids,
            "kong supplement must not score Blessing of Heaven, got $ids",
        )
    }

    @Test
    fun blessingOfEarthScoresOnDealersOpeningDiscardForEveryEastSeat() {
        for (east in 0 until NUM_PLAYERS) {
            val winner = (east + 1) % NUM_PLAYERS
            val state = freshOpeningState(east)
            state.players[east].concealed[Tiles.DOT_9] = 1
            concealedAllSequencesWaiting9p(state.players[winner])
            invalidateCaches(state)

            state.applyChoice(Choice.discard(Tiles.DOT_9))
            assertEquals(winner, state.currentPlayer)

            val hu = state.enumerateChoices().asList().first { it.kind == ChoiceKind.Hu }
            assertEquals(165, hu.huScore(), "eastSeat=$east: 5 + 5 + 155")

            state.applyChoice(hu)
            state.applyChoice(Choice.pass())
            state.applyChoice(Choice.pass())

            val ids = settlementIds(state)
            assertTrue(
                PatternIds.BLESSING_OF_EARTH in ids,
                "eastSeat=$east: expected Blessing of Earth, got $ids",
            )
            assertEquals(165, state.handScore)
        }
    }

    @Test
    fun zeroDrawClaimChainBackToEastDoesNotScoreBlessingOfEarthForOpenWinner() {
        val state = freshOpeningState(0)

        // East (seat 0): discards 1m, later pungs 7m, then discards 9p.
        state.players[0].concealed[Tiles.CHAR_1] = 1
        state.players[0].concealed[Tiles.CHAR_7] = 2
        state.players[0].concealed[Tiles.DOT_9] = 1

        // Seat 1: chows East's 1m with 2m+3m, discards 7m, then waits on 9p with
        // open 123m + concealed 456m 123p 456p 9p -> All Sequences (5) only.
        val s1 = state.players[1]
        s1.concealed[Tiles.CHAR_2] = 1
        s1.concealed[Tiles.CHAR_3] = 1
        s1.concealed[Tiles.CHAR_4] = 1
        s1.concealed[Tiles.CHAR_5] = 1
        s1.concealed[Tiles.CHAR_6] = 1
        s1.concealed[Tiles.CHAR_7] = 1
        s1.concealed[Tiles.DOT_1] = 1
        s1.concealed[Tiles.DOT_2] = 1
        s1.concealed[Tiles.DOT_3] = 1
        s1.concealed[Tiles.DOT_4] = 1
        s1.concealed[Tiles.DOT_5] = 1
        s1.concealed[Tiles.DOT_6] = 1
        s1.concealed[Tiles.DOT_9] = 1
        invalidateCaches(state)

        // 1) East's opening discard: 1m. Seat 1 claims Chow (123m).
        state.applyChoice(Choice.discard(Tiles.CHAR_1))
        state.applyChoice(Choice.chow(Tiles.CHAR_1))
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pass())

        // 2) Seat 1 discards 7m. East claims Pung (777m). Reaction order: 2, 3, 0.
        assertEquals(1, state.currentPlayer)
        state.applyChoice(Choice.discard(Tiles.CHAR_7))
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pung(Tiles.CHAR_7))

        // 3) East's second discard: 9p. Wall still untouched, lastDiscarder == 0!
        assertEquals(0, state.currentPlayer)
        state.applyChoice(Choice.discard(Tiles.DOT_9))
        assertEquals(INITIAL_DECISION_LIVE_WALL_SIZE, state.liveWallSize)
        assertEquals(0, state.lastDiscarder)

        val hu = state.enumerateChoices().asList().first { it.kind == ChoiceKind.Hu }
        assertEquals(5, hu.huScore())

        state.applyChoice(hu)
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pass())

        val ids = settlementIds(state)
        assertTrue(PatternIds.ALL_SEQUENCES in ids)
        assertFalse(
            PatternIds.BLESSING_OF_EARTH in ids,
            "second discard after claim chain must not score Blessing of Earth, got $ids",
        )
        assertEquals(5, state.handScore)
    }

    @Test
    fun zeroDrawClaimChainBackToEastDoesNotScoreBlessingOfEarthForConcealedWinner() {
        val state = freshOpeningState(0)

        // East (seat 0): discards 1s, pungs 4s, discards 9p.
        state.players[0].concealed[Tiles.BAMBOO_1] = 1
        state.players[0].concealed[Tiles.BAMBOO_4] = 2
        state.players[0].concealed[Tiles.DOT_9] = 1

        // Seat 1: chows 1s with 2s+3s, discards 4s.
        state.players[1].concealed[Tiles.BAMBOO_2] = 1
        state.players[1].concealed[Tiles.BAMBOO_3] = 1
        state.players[1].concealed[Tiles.BAMBOO_4] = 1

        // Seat 2: untouched concealed hand waiting on 9p (All Sequences + Concealed = 10).
        concealedAllSequencesWaiting9p(state.players[2])
        invalidateCaches(state)

        // 1) East discards 1s -> Seat 1 chows.
        state.applyChoice(Choice.discard(Tiles.BAMBOO_1))
        state.applyChoice(Choice.chow(Tiles.BAMBOO_1))
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pass())

        // 2) Seat 1 discards 4s -> East pungs (reaction order: 2, 3, 0).
        state.applyChoice(Choice.discard(Tiles.BAMBOO_4))
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pung(Tiles.BAMBOO_4))

        // 3) East discards 9p -> Seat 2 (concealed!) wins (reaction order: 1, 2, 3).
        state.applyChoice(Choice.discard(Tiles.DOT_9))
        assertEquals(INITIAL_DECISION_LIVE_WALL_SIZE, state.liveWallSize)
        assertEquals(0, state.lastDiscarder)
        assertEquals(0, state.players[2].meldCount)

        state.applyChoice(Choice.pass()) // seat 1
        val hu = state.enumerateChoices().asList().first { it.kind == ChoiceKind.Hu }
        assertEquals(10, hu.huScore())

        state.applyChoice(hu)
        state.applyChoice(Choice.pass()) // seat 3

        val ids = settlementIds(state)
        assertTrue(PatternIds.ALL_SEQUENCES in ids)
        assertTrue(PatternIds.CONCEALED_HAND in ids)
        assertFalse(
            PatternIds.BLESSING_OF_EARTH in ids,
            "concealed third party winning after claim chain must not score Blessing of Earth, got $ids",
        )
        assertEquals(10, state.handScore)
    }

    @Test
    fun sameTileCachedUnderBlessingOfEarthIsRecomputedAfterClaimChain() {
        val state = freshOpeningState(0)

        // East (seat 0): two 9p (first and second discard), two 7m to pung later.
        val east = state.players[0]
        east.concealed[Tiles.DOT_9] = 2
        east.concealed[Tiles.CHAR_7] = 2
        east.concealed[Tiles.CHAR_1] = 1
        east.concealed[Tiles.CHAR_2] = 1
        east.concealed[Tiles.CHAR_3] = 1
        east.concealed[Tiles.CHAR_4] = 1
        east.concealed[Tiles.CHAR_5] = 1
        east.concealed[Tiles.CHAR_6] = 1
        east.concealed[Tiles.DOT_1] = 1
        east.concealed[Tiles.DOT_2] = 1
        east.concealed[Tiles.DOT_3] = 1
        east.concealed[Tiles.BAMBOO_9] = 1

        // Seat 1: chows East's first 9p with 7p+8p, then discards 7m (East pungs it).
        val s1 = state.players[1]
        s1.concealed[Tiles.DOT_7] = 1
        s1.concealed[Tiles.DOT_8] = 1
        s1.concealed[Tiles.CHAR_7] = 1
        s1.concealed[Tiles.CHAR_1] = 1
        s1.concealed[Tiles.CHAR_2] = 1
        s1.concealed[Tiles.CHAR_3] = 1
        s1.concealed[Tiles.CHAR_4] = 1
        s1.concealed[Tiles.CHAR_5] = 1
        s1.concealed[Tiles.CHAR_6] = 1
        s1.concealed[Tiles.DOT_1] = 1
        s1.concealed[Tiles.DOT_2] = 1
        s1.concealed[Tiles.DOT_3] = 1
        s1.concealed[Tiles.DOT_5] = 1

        // Seat 2: untouched concealed hand waiting on 9p (All Sequences + Concealed = 10).
        concealedAllSequencesWaiting9p(state.players[2])

        // 1) East's opening 9p. Seat 1 claims the chow, but before the claim resolves
        // seat 2 is queried while the table is untouched: Blessing of Earth is legal
        // (10 + 155), and that score enters discardReactionHuCache[2].
        state.applyChoice(Choice.discard(Tiles.DOT_9))
        state.applyChoice(Choice.chow(Tiles.DOT_7))
        assertEquals(2, state.currentPlayer)
        val openingHu = state.enumerateChoices().asList().first { it.kind == ChoiceKind.Hu }
        assertEquals(165, openingHu.huScore(), "opening table: 10 + 155")
        state.applyChoice(Choice.pass()) // seat 2
        state.applyChoice(Choice.pass()) // seat 3

        // 2) Seat 1 discards 7m; East pungs it. Only the claimers' own caches are
        // invalidated, and the wall stays at 69.
        assertEquals(1, state.currentPlayer)
        state.applyChoice(Choice.discard(Tiles.CHAR_7))
        state.applyChoice(Choice.pass()) // seat 2
        state.applyChoice(Choice.pass()) // seat 3
        state.applyChoice(Choice.pung(Tiles.CHAR_7)) // seat 0

        // 3) East discards the second 9p. Every per-seat key field matches the first 9p
        // again, but the table is no longer untouched: the Hu must be 10, not 165.
        assertEquals(0, state.currentPlayer)
        state.applyChoice(Choice.discard(Tiles.DOT_9))
        assertEquals(INITIAL_DECISION_LIVE_WALL_SIZE, state.liveWallSize)
        assertEquals(0, state.lastDiscarder)

        state.applyChoice(Choice.pass()) // seat 1
        assertEquals(2, state.currentPlayer)
        assertEquals(
            10,
            Scoring.computeHandScoreDetails(state, 2, includeClaimedDiscard = true).totalScore,
            "uncached detailed score after the claim chain",
        )

        val hu = state.enumerateChoices().asList().first { it.kind == ChoiceKind.Hu }
        assertEquals(10, hu.huScore(), "stale Blessing of Earth cache hit")

        state.applyChoice(hu)
        state.applyChoice(Choice.pass()) // seat 3

        val ids = settlementIds(state)
        assertTrue(PatternIds.ALL_SEQUENCES in ids)
        assertTrue(PatternIds.CONCEALED_HAND in ids)
        assertFalse(
            PatternIds.BLESSING_OF_EARTH in ids,
            "second 9p after the claim chain must not score Blessing of Earth, got $ids",
        )
        assertEquals(10, state.handScore)
    }

    @Test
    fun nonDealerSeatZeroDiscardAfterClaimIsNotBlessingOfEarth() {
        val state = freshOpeningState(2)

        // East is seat 2: discards East wind.
        state.players[2].concealed[Tiles.EAST] = 1
        // Seat 0 (West) pungs East wind and discards 9p.
        state.players[0].concealed[Tiles.EAST] = 2
        state.players[0].concealed[Tiles.DOT_9] = 1
        state.players[0].concealed[Tiles.SOUTH] = 1
        state.players[0].concealed[Tiles.WEST] = 1
        // Seat 1 (North) waits concealed on 9p.
        concealedAllSequencesWaiting9p(state.players[1])
        invalidateCaches(state)

        // East (seat 2) discards East wind; reaction order 3, 0, 1.
        state.applyChoice(Choice.discard(Tiles.EAST))
        state.applyChoice(Choice.pass()) // seat 3
        state.applyChoice(Choice.pung(Tiles.EAST)) // seat 0
        state.applyChoice(Choice.pass()) // seat 1

        // Seat 0 discards 9p (liveWallSize still 69, lastDiscarder == 0, but eastSeat == 2!).
        assertEquals(0, state.currentPlayer)
        state.applyChoice(Choice.discard(Tiles.DOT_9))
        assertEquals(INITIAL_DECISION_LIVE_WALL_SIZE, state.liveWallSize)
        assertEquals(0, state.lastDiscarder)

        val hu = state.enumerateChoices().asList().first { it.kind == ChoiceKind.Hu }
        assertEquals(10, hu.huScore())

        state.applyChoice(hu)
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pass())

        val ids = settlementIds(state)
        assertFalse(
            PatternIds.BLESSING_OF_EARTH in ids,
            "seat 0 is not East when eastSeat=2, got $ids",
        )
        assertEquals(10, state.handScore)
    }

    // --- fixtures -------------------------------------------------------

    private fun freshOpeningState(eastSeat: Int): GameState {
        val state = GameState()
        state.eastSeat = eastSeat
        state.currentPlayer = eastSeat
        state.decisionType = DecisionType.ActOnHand
        state.liveWallSize = INITIAL_DECISION_LIVE_WALL_SIZE
        state.allowChickenHands = true
        return state
    }

    /** `123m 456m 123p 456p` + pair of `9p` (14 tiles): All Sequences (5) + Concealed (5) = 10. */
    private fun concealedAllSequences14(hand: PlayerState) {
        hand.concealed[Tiles.CHAR_1] = 1
        hand.concealed[Tiles.CHAR_2] = 1
        hand.concealed[Tiles.CHAR_3] = 1
        hand.concealed[Tiles.CHAR_4] = 1
        hand.concealed[Tiles.CHAR_5] = 1
        hand.concealed[Tiles.CHAR_6] = 1
        hand.concealed[Tiles.DOT_1] = 1
        hand.concealed[Tiles.DOT_2] = 1
        hand.concealed[Tiles.DOT_3] = 1
        hand.concealed[Tiles.DOT_4] = 1
        hand.concealed[Tiles.DOT_5] = 1
        hand.concealed[Tiles.DOT_6] = 1
        hand.concealed[Tiles.DOT_9] = 2
    }

    private fun concealedAllSequencesWaiting9p(hand: PlayerState) {
        concealedAllSequences14(hand)
        hand.concealed[Tiles.DOT_9] = 1
    }

    private fun invalidateCaches(state: GameState) {
        for (player in state.players) {
            player.activeConcealedTileCount = -1
        }
    }

    private fun settlementIds(state: GameState): List<String> =
        Scoring.computeHandScoreDetails(state).components.map { it.id }
}
