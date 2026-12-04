package inego.zungjunggame.hints

import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engines.DefaultEngine
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class McPlayoutRunnerTest {
    @Test
    fun playoutWinnerMatchesSettlementWhenTheRecordedWinnerDiffersFromTheActor() {
        val state = GameState()
        state.handScore = 30
        state.winnerSeat = 2
        state.currentPlayer = 1
        val runner = McPlayoutRunner(DefaultEngine())

        assertEquals(McPlayoutResult(90, true, 30), runner.terminalResult(state, 2))
        assertEquals(McPlayoutResult(-30, false, 0), runner.terminalResult(state, 1))
    }

    @Test
    fun copyFromMatchesCopy() {
        val a = GameState.generateRandom(Random(9))
        val b = GameState()
        b.copyFrom(a)
        assertEquals(a.liveWallSize, b.liveWallSize)
        assertEquals(a.currentPlayer, b.currentPlayer)
        assertEquals(a.decisionType, b.decisionType)
        assertEquals(a.handScore, b.handScore)
        for (p in 0 until 4) {
            assertTrue(a.players[p].concealed.contentEquals(b.players[p].concealed))
            assertTrue(
                a.unknownTileCountsByPlayer[p].contentEquals(b.unknownTileCountsByPlayer[p]),
            )
        }
        assertTrue(a.wall.contentEquals(b.wall))
    }
}
