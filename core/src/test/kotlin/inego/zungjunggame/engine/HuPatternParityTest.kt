package inego.zungjunggame.engine

import com.badlogic.gdx.utils.JsonReader
import com.badlogic.gdx.utils.JsonValue
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(Parameterized::class)
class HuPatternParityTest(private val fixture: NamedCase) {
    @Test
    fun scoresMatchTheSharedFixture() {
        val case = fixture.json
        val player = case.get("player_state")
        val winner = case.getInt("player_index")
        val eastSeat = case.getInt("east_seat")
        val allowChickenHands = case.getBoolean("allow_chicken_hands")
        val claimed = player.getInt("claimed", -1)
        val winningTile = case.getInt("winning_tile", claimed)
        val expectedTotal = case.getInt("expected_total_score")
        val context = case.get("context")

        val details: HandScoreDetails
        val fastScore: Int
        if (context == null) {
            val hand = PlayerState()
            loadHand(player, hand)
            details = Scoring.computeHandScoreDetails(hand, winner, eastSeat, allowChickenHands, claimed, winningTile)
            fastScore = Scoring.computeHandScoreValue(hand, winner, eastSeat, allowChickenHands, claimed, winningTile)
        } else {
            val state = GameState()
            state.currentPlayer = winner
            state.eastSeat = eastSeat
            state.allowChickenHands = allowChickenHands
            state.liveWallSize = context.getInt("live_wall_size")
            state.lastDiscarder = context.getInt("last_discarder", -1)
            state.seabedPlayer = context.getInt("seabed_player", -1)
            state.kongRobWindow = context.getBoolean("kong_rob_window", false)
            state.lastDrawWasKongSupplement = context.getBoolean("last_draw_was_kong_supplement", false)
            val hand = state.players[winner]
            loadHand(player, hand)
            val isClaim = claimed >= 0
            if (isClaim) {
                state.decisionType = DecisionType.ReactToDiscard
                state.lastDiscarded = claimed
                // Fixtures record the completed hand. The table scorer adds the claim itself.
                --hand.concealed[claimed]
            } else {
                state.decisionType = DecisionType.ActOnHand
                if (winningTile >= 0) {
                    state.lastDrawnPlayer = winner
                    state.lastDrawnTile = winningTile
                }
            }
            val hu = state.enumerateChoices().find { it.kind == ChoiceKind.Hu }
            assertEquals(expectedTotal.takeIf { it > 0 }, hu?.huScore(), "legal Hu score")
            details = Scoring.computeHandScoreDetails(state, winner, isClaim)
            fastScore = Scoring.computeHandScoreValue(state, winner, isClaim)
        }

        assertEquals(details.totalScore, fastScore, "fast and detailed scores")
        assertEquals(expectedTotal, details.totalScore, "total score")
        assertEquals(case.getInt("expected_uncapped_total"), details.uncappedTotal, "uncapped total")
        val expectedPatterns = case.get("expected_patterns").map {
            HandScoreComponent(it.getString("id"), it.getInt("points"), it.get("format_args").asIntArray().toList())
        }
        assertEquals(expectedPatterns, details.components, "score breakdown")
    }

    private fun loadHand(player: JsonValue, hand: PlayerState) {
        player.get("concealed").asIntArray().copyInto(hand.concealed)
        player.get("open_chows").asIntArray().copyInto(hand.openChows)
        player.get("pungs_kongs").asIntArray().copyInto(hand.pungsKongs)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> {
            val stream = checkNotNull(HuPatternParityTest::class.java.getResourceAsStream("/hu_patterns.json"))
            return stream.bufferedReader().use { reader ->
                JsonReader().parse(reader).map { arrayOf<Any>(NamedCase(it)) }
            }
        }
    }

    // JUnit uses the parameter's string form in each result, so failures identify the case.
    class NamedCase(val json: JsonValue) {
        override fun toString(): String = json.getString("name")
    }
}
