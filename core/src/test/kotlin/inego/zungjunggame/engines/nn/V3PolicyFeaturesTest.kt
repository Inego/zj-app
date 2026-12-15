package inego.zungjunggame.engines.nn

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.PublicHandHistory
import org.junit.Assert.assertEquals
import org.junit.Test

class V3PolicyFeaturesTest {
    private fun plane(features: FloatArray, channel: Int, tile: Int): Int =
        kotlin.math.round(features[channel * NUM_TILE_TYPES + tile] * 255f).toInt()

    private fun scale(value: Int, max: Int): Int = (255 * value.coerceAtMost(max) + max / 2) / max

    @Test
    fun first96ChannelsMatchV2Exactly() {
        val state = GameState()
        state.currentPlayer = 0
        state.decisionType = DecisionType.ActOnHand
        state.players[0].concealed[0] = 2
        state.players[0].concealed[1] = 1
        state.players[0].concealed[2] = 1
        val choices = ChoiceList().apply { pushBack(Choice.discard(0)) }

        val v2 = V2PolicyFeatures.encode(state, choices)
        val v3 = V3PolicyFeatures.encode(state, choices)
        assertEquals(V3PolicyFeatures.SIZE, v3.size)
        for (i in v2.indices) {
            assertEquals("Mismatch at index $i", v2[i], v3[i], 0f)
        }
    }

    @Test
    fun tracksTsumogiriStreakPendingDiscardAndPassedTiles() {
        val state = GameState()
        state.currentPlayer = 0
        state.decisionType = DecisionType.ReactToDiscard
        state.kongRobWindow = false
        state.lastDiscarder = 2
        state.lastDiscarded = 9

        // Mirror Rust test `tracks_tsumogiri_streak_post_meld_discard_and_passed_tiles`:
        // 1: seat 1 tedashi 5
        // 2: seat 1 tsumogiri 6
        // 3: seat 1 tsumogiri 7
        // 4: seat 2 tedashi 8 (resolved -> passed by seat 1 after seat 1's tedashi)
        // 5: seat 2 tsumogiri 9 (in-flight pending reaction -> must NOT be marked passed yet)
        state.publicHistory.restore(
            complete = true,
            events = listOf(
                PublicHandHistory.Event.Discard(1, 5, PublicHandHistory.DiscardOrigin.Hand),
                PublicHandHistory.Event.Discard(1, 6, PublicHandHistory.DiscardOrigin.Drawn),
                PublicHandHistory.Event.Discard(1, 7, PublicHandHistory.DiscardOrigin.Drawn),
                PublicHandHistory.Event.Discard(2, 8, PublicHandHistory.DiscardOrigin.Hand),
                PublicHandHistory.Event.Discard(2, 9, PublicHandHistory.DiscardOrigin.Drawn),
            ),
        )
        val choices = ChoiceList().apply { pushBack(Choice.pass()) }
        val f = V3PolicyFeatures.encode(state, choices)

        // Seat 1 is relative +1 -> base channel 96.
        assertEquals(scale(2, 12), plane(f, 96, 0)) // tsumogiri_streak == 2
        assertEquals(scale(2, 18), plane(f, 97, 0)) // turns_since_tedashi == 2
        assertEquals(scale(3, 24), plane(f, 98, 0)) // total_discards == 3
        assertEquals(scale(1, 24), plane(f, 99, 0)) // tedashi_discards == 1
        assertEquals(scale(1, 4), plane(f, 102, 5)) // tedashi count on tile 5
        assertEquals(scale(1, 4), plane(f, 103, 6)) // tsumogiri count on tile 6
        assertEquals(255, plane(f, 105, 8)) // tile 8 resolved after seat 1's last tedashi
        assertEquals(0, plane(f, 105, 9)) // tile 9 is still pending reaction
        assertEquals(5, plane(f, 132, 0)) // current event count == 5
        assertEquals(4, plane(f, 134, 8)) // latest resolved global discard of tile 8 at ordinal 4
        assertEquals(0, plane(f, 134, 9)) // tile 9 not resolved yet
    }

    @Test
    fun postMeldDiscardAndConcealedKongBehavior() {
        val state = GameState()
        state.currentPlayer = 0
        state.decisionType = DecisionType.ActOnHand
        state.players[0].concealed[0] = 1
        state.players[1].pungsKongs[2] = PlayerState.PK_OPEN_PUNG
        state.players[2].pungsKongs[3] = PlayerState.PK_CONCEALED_KONG

        state.publicHistory.restore(
            complete = true,
            events = listOf(
                PublicHandHistory.Event.Discard(0, 2, PublicHandHistory.DiscardOrigin.Hand), // ord 1
                PublicHandHistory.Event.Meld(1, concealed = false), // ord 2
                PublicHandHistory.Event.Discard(1, 14, PublicHandHistory.DiscardOrigin.Hand), // ord 3 (post-meld)
                PublicHandHistory.Event.Discard(2, 20, PublicHandHistory.DiscardOrigin.Hand), // ord 4 (passed by seat 1 after open meld)
                PublicHandHistory.Event.Meld(2, concealed = true), // ord 5 (concealed kong -> no open meld signal)
            ),
        )
        val choices = ChoiceList().apply { pushBack(Choice.discard(0)) }
        val f = V3PolicyFeatures.encode(state, choices)

        // Seat 1 (rel +1, base 96): firstOpen=2, lastOpen=2, postMeldDiscard[14]=true, passedAfterOpenMeld[20]=true
        assertEquals(2, plane(f, 100, 0)) // first_open == 2
        assertEquals(2, plane(f, 101, 0)) // last_open == 2
        assertEquals(255, plane(f, 104, 14)) // post_meld_discard[14]
        assertEquals(255, plane(f, 106, 20)) // passed_after_open_meld[20]
        // Seat 2 (rel +2, base 108): concealed kong must NOT set first_open/last_open
        assertEquals(0, plane(f, 112, 0))
        assertEquals(0, plane(f, 113, 0))
        // Table-wide: totalOppMelds == 1 (only exposed melds), self tedashi[2] == 1
        assertEquals(scale(1, 12), plane(f, 133, 0))
        assertEquals(scale(1, 4), plane(f, 135, 2))
    }

    @Test
    fun openChowsAreCenterAnchoredForSchema3() {
        val state = GameState()
        state.currentPlayer = 0
        state.decisionType = DecisionType.ActOnHand
        state.players[0].concealed[0] = 1
        state.players[0].openChows[0] = 1 // 1m-2m-3m -> center 2m (tile 1)
        state.players[1].openChows[6] = 2 // 7m-8m-9m x2 -> center 8m (tile 7)
        val choices = ChoiceList().apply { pushBack(Choice.discard(0)) }

        val f = V3PolicyFeatures.encode(state, choices)
        assertEquals(0, plane(f, 7, 0))
        assertEquals(scale(1, 4), plane(f, 7, 1))
        assertEquals(0, plane(f, 18, 6))
        assertEquals(scale(2, 4), plane(f, 18, 7))
    }
}
