package inego.zungjunggame.engine

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * ZJR-009: `enumerateHandActions` order is the canonical order both engines share.
 *
 * `zj-server` scans `0..NUM_TILE_TYPES`, so legal discards come out in ascending
 * tile order with a promoted-kong offer directly behind its own discard. The
 * cached [PlayerState.activeConcealedTiles] list must keep that same order
 * through any mutation history, or choice indices diverge between the engines.
 */
class HandActionOrderTest {

    /** Seat 0 on an ActOnHand turn that started with a wall draw. */
    private fun turnAfterDraw(): GameState {
        val state = GameState()
        state.currentPlayer = 0
        state.decisionType = DecisionType.ActOnHand
        state.liveWallSize = 40
        state.lastDrawnPlayer = 0
        state.lastDrawnTile = Tiles.EAST
        return state
    }

    @Test
    fun choicesAreAscendingAfterADiscardIsTakenBack() {
        val state = turnAfterDraw()
        val hand = state.players[0]
        hand.concealed[Tiles.DOT_1] = 1
        hand.concealed[Tiles.BAMBOO_5] = 1
        hand.concealed[Tiles.EAST] = 1
        hand.pungsKongs[Tiles.BAMBOO_5] = PlayerState.PK_OPEN_PUNG
        hand.ensureActiveConcealedTiles()

        // Real mutation history: the lowest tile leaves the hand and comes back.
        state.undoChoice(state.applyChoiceWithUndo(Choice.discard(Tiles.DOT_1)))

        assertEquals(
            listOf(
                Choice.discard(Tiles.DOT_1),
                Choice.discard(Tiles.BAMBOO_5),
                Choice.promoteKong(Tiles.BAMBOO_5),
                Choice.discard(Tiles.EAST),
            ),
            state.enumerateHandActions(0).asList(),
        )
    }

    @Test
    fun activeConcealedTilesStayAscendingThroughAnyHistory() {
        val ps = PlayerState()
        ps.ensureActiveConcealedTiles()

        fun setCount(tile: Int, count: Int) {
            ps.onConcealedCountChanged(tile, ps.concealed[tile], count)
            ps.concealed[tile] = count
        }

        fun active(): IntArray = ps.activeConcealedTiles.copyOf(ps.activeConcealedTileCount)

        setCount(Tiles.EAST, 1)
        setCount(Tiles.BAMBOO_5, 2)
        setCount(Tiles.DOT_1, 1)
        assertContentEquals(intArrayOf(Tiles.DOT_1, Tiles.BAMBOO_5, Tiles.EAST), active())

        // Removing and re-adding a middle tile must not move the tail in front of it.
        setCount(Tiles.BAMBOO_5, 0)
        setCount(Tiles.BAMBOO_5, 1)
        setCount(Tiles.EAST, 0)
        assertContentEquals(intArrayOf(Tiles.DOT_1, Tiles.BAMBOO_5), active())
    }
}
