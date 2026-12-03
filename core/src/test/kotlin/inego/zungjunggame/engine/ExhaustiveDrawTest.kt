package inego.zungjunggame.engine

import inego.zungjunggame.session.table.drawnTileForDisplay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * End of hand on an exhausted wall.
 *
 * The wall running out is **not** the end of the hand: the seat that drew the
 * **seabed** (the last live wall tile) must still discard the **riverbed**. The other
 * seats may only win on it (Final Discard, 9.1.2) — pung, kong, and chow are not
 * allowed once the live wall is empty. With no win, the riverbed ends the hand as a draw.
 *
 * Regression guard for the bug where the seabed tile stayed parked in the drawer's
 * hand for the whole table to see, because the hand was declared over the moment the
 * wall emptied — which also made 9.1.1 and 9.1.2 unreachable in real play.
 */
class ExhaustiveDrawTest {

    // --- the seabed turn is a real turn ---------------------------------

    @Test
    fun seabedDrawDoesNotEndHand() {
        val state = seabedTurnState()

        assertEquals(0, state.liveWallSize)
        assertFalse(state.isTerminal(), "wall exhaustion alone must not end the hand")
        assertFalse(state.handEnded)
        assertEquals(0, state.seabedPlayer)
        assertEquals(0, state.lastDrawnPlayer)
    }

    @Test
    fun seabedPlayerIsOfferedSelfDrawAndDiscards() {
        val state = seabedTurnState()
        val choices = state.enumerateChoices().asList()

        assertTrue(
            choices.any { it.kind == ChoiceKind.Hu },
            "self-draw on the seabed must be offered, got $choices",
        )
        assertTrue(
            choices.any { it.kind == ChoiceKind.Discard },
            "the seabed player must still be able to discard, got $choices",
        )
    }

    @Test
    fun seabedTileIsTheOneParkedForDisplay() {
        val state = seabedTurnState()
        assertEquals(Tiles.DOT_9, drawnTileForDisplay(state, 0))
    }

    @Test
    fun selfDrawOnSeabedScoresFinalDraw() {
        val state = seabedTurnState()
        val hu = state.enumerateChoices().asList().first { it.kind == ChoiceKind.Hu }

        state.applyChoice(hu)

        val ids = Scoring.computeHandScoreDetails(state).components.map { it.id }
        assertTrue(PatternIds.FINAL_DRAW in ids, "expected Final Draw, got $ids")
        assertTrue(state.isTerminal())
    }

    // --- the riverbed discard ------------------------------------------

    @Test
    fun discardingTheSeabedTileOpensTheRiverbed() {
        val state = seabedTurnState()
        state.applyChoice(Choice.discard(Tiles.DOT_9))

        assertEquals(DecisionType.ReactToDiscard, state.decisionType)
        assertEquals(0, state.liveWallSize)
        assertEquals(0, state.lastDiscarder)
        assertFalse(state.isTerminal(), "the riverbed must stay open for a winning reaction")
        assertEquals(
            emptyList(),
            state.discards[0],
            "the pending discard is not in the river until everyone passes",
        )
    }

    @Test
    fun winOnRiverbedScoresFinalDiscard() {
        val state = riverbedWindowState()
        val hu = state.enumerateChoices().asList().first { it.kind == ChoiceKind.Hu }

        state.applyChoice(hu)
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pass())

        assertTrue(state.isTerminal())
        assertEquals(1, state.winnerSeat)
        val ids = Scoring.computeHandScoreDetails(state).components.map { it.id }
        assertTrue(PatternIds.FINAL_DISCARD in ids, "expected Final Discard, got $ids")
    }

    @Test
    fun unclaimedRiverbedEndsHandAsDraw() {
        val state = seabedTurnState()
        state.applyChoice(Choice.discard(Tiles.DOT_9))
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pass())

        assertTrue(state.isTerminal())
        assertTrue(state.handEnded)
        assertEquals(0, state.handScore, "an exhaustive draw scores nothing")
        assertEquals(Tiles.DOT_9, state.discards[0].last(), "riverbed is finalized into the river")
        assertEquals(-1, drawnTileForDisplay(state, 0))
    }

    // --- fixtures -------------------------------------------------------

    /**
     * Seat 0 has just drawn the seabed: the wall held a single 9p, which completes
     * four triplets and a pair, and seat 3's discard went unclaimed.
     *
     * Seat 1 is the witness, waiting on 9p.
     */
    private fun seabedTurnState(): GameState {
        val state = GameState()
        state.eastSeat = 0
        state.allowChickenHands = false
        state.liveWallSize = 1
        state.wall[LIVE_WALL_DRAWABLE_SIZE - 1] = Tiles.DOT_9

        tripletsAndSingle(state.players[0], Tiles.DOT_9)
        tripletsAndSingle(state.players[1], Tiles.DOT_9)
        for (player in state.players) player.activeConcealedTileCount = -1

        // Everything passes on seat 3's discard, so seat 0 draws the seabed.
        state.currentPlayer = 0
        state.decisionType = DecisionType.ReactToDiscard
        state.lastDiscarder = 3
        state.lastDiscarded = Tiles.EAST
        state.applyResolution(ReactionResolution.AllPass)
        return state
    }

    /** As above, but seat 0 has taken its seabed turn and discarded the 9p riverbed. */
    private fun riverbedWindowState(): GameState {
        val state = seabedTurnState()
        state.applyChoice(Choice.discard(Tiles.DOT_9))
        return state
    }

    /** `111p 222p 111s 222s` plus a lone [single] — a one-tile wait on that tile. */
    private fun tripletsAndSingle(hand: PlayerState, single: Int) {
        hand.concealed[Tiles.DOT_1] = 3
        hand.concealed[Tiles.DOT_2] = 3
        hand.concealed[Tiles.BAMBOO_1] = 3
        hand.concealed[Tiles.BAMBOO_2] = 3
        hand.concealed[single] = 1
    }
}
