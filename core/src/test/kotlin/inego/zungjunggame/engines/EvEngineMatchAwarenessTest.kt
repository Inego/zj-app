package inego.zungjunggame.engines

import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.DeficiencyFast
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.GameplayLoop
import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.engine.Tiles
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Verifies [EvEngine] finite-match awareness across standalone/unlimited play,
 * tied/leading clinching final hands, trailing final hands, and final-hand Hu filtering.
 */
class EvEngineMatchAwarenessTest {

    @Test
    fun standalonePlayMatchesMatchAwareFalse() {
        val aware = EvEngine(EvEngineConfig(matchAware = true))
        val linear = EvEngine(EvEngineConfig(matchAware = false))

        for (seed in 1..40) {
            val state = GameState.generateRandom(Random(seed * 997L), allowChickenHands = true)
            // Explicitly ensure standalone gate (`matchHandsRemaining == 0`) ignores stale scores.
            state.matchScores[0] = -400
            state.matchScores[1] = 200
            state.matchScores[2] = 100
            state.matchScores[3] = 100
            state.matchHandsRemaining = 0

            val choices = state.enumerateChoices()
            if (choices.isEmpty()) continue
            assertContentEquals(
                linear.rank(state, choices),
                aware.rank(state, choices),
                "Standalone (handsRem=0) must match matchAware=false on seed=$seed",
            )
        }
    }

    @Test
    fun clinchFinalHandTakesFastMinDefOverSlowPatternDetour() {
        // 14-tile hand: 2-shanten if discarding Bamboo_9 (stays mixed, fast),
        // vs 3-shanten flush/pattern detour if discarding an off-suit pair tile.
        val tiles = intArrayOf(
            Tiles.CHAR_1, Tiles.CHAR_2, Tiles.CHAR_3,
            Tiles.CHAR_4, Tiles.CHAR_5, Tiles.CHAR_7, Tiles.CHAR_8, Tiles.CHAR_9,
            Tiles.RED, Tiles.RED,
            Tiles.DOT_5, Tiles.DOT_5,
            Tiles.BAMBOO_2, Tiles.BAMBOO_9,
        )

        val state = buildActState(tiles, liveWall = 56)
        // Tied on final hand: any 1-point win clinches sole 1st.
        state.setMatchContext(intArrayOf(0, 0, 0, 0), handsRemaining = 1)

        val engine = EvEngine()
        val choices = state.enumerateChoices()
        val ranked = engine.rank(state, choices)

        val hand = state.players[0]
        val defs = IntArray(NUM_TILE_TYPES)
        DeficiencyFast.discardDeficienciesFast(hand, 0, defs)
        val minDef = (0 until NUM_TILE_TYPES).filter { hand.concealed[it] > 0 }.minOf { defs[it] }

        for (idx in ranked) {
            val c = choices[idx]
            assertEquals(ChoiceKind.Discard, c.kind)
            assertEquals(
                minDef,
                defs[c.tile()],
                "Clinching final hand must not regress shanten from minDef=$minDef (picked tile=${c.tile()}, def=${defs[c.tile()]})",
            )
        }

        // Same invariant when trailing by 3 points (a 1-point win swings +4 and clinches sole 1st).
        state.setMatchContext(intArrayOf(-3, 0, 0, 0), handsRemaining = 1)
        val rankedMinus3 = engine.rank(state, choices)
        for (idx in rankedMinus3) {
            val c = choices[idx]
            assertEquals(ChoiceKind.Discard, c.kind)
            assertEquals(minDef, defs[c.tile()])
        }
    }

    @Test
    fun finalHandHuFilterRespectsStandaloneAndSettlementCases() {
        // Complete 1-point chicken hand on self-draw.
        val tiles = intArrayOf(
            Tiles.CHAR_1, Tiles.CHAR_2, Tiles.CHAR_3,
            Tiles.CHAR_7, Tiles.CHAR_8, Tiles.CHAR_9,
            Tiles.DOT_2, Tiles.DOT_3, Tiles.DOT_4,
            Tiles.BAMBOO_4, Tiles.BAMBOO_5, Tiles.BAMBOO_6,
            Tiles.DOT_8, Tiles.DOT_8,
        )
        val engine = EvEngine()

        // 1. Standalone (rem=0) with huge deficit: always take Hu.
        val stStandalone = buildActState(tiles, liveWall = 30)
        stStandalone.matchScores[0] = -500
        stStandalone.matchScores[1] = 500
        stStandalone.matchHandsRemaining = 0
        val chStandalone = stStandalone.enumerateChoices()
        val huScore = (0 until chStandalone.size)
            .map { chStandalone[it] }
            .first { it.kind == ChoiceKind.Hu }
            .huScore()
        assertTrue(huScore in 1..25, "Expected <=25 self-draw Hu score, got $huScore")
        assertTrue(engine.rank(stStandalone, chStandalone).all { chStandalone[it].kind == ChoiceKind.Hu })

        // 2. Final hand (rem=1), tied [0,0,0,0]: Hu clinches sole 1st -> must take Hu.
        val stTied = buildActState(tiles, liveWall = 30)
        stTied.setMatchContext(intArrayOf(0, 0, 0, 0), handsRemaining = 1)
        val chTied = stTied.enumerateChoices()
        assertTrue(engine.rank(stTied, chTied).all { chTied[it].kind == ChoiceKind.Hu })

        // 3. Final hand (rem=1), trailing by exactly 4*huScore: Hu ties for 1st -> must take Hu.
        val exactTieDeficit = 4 * huScore
        val stTieFirst = buildActState(tiles, liveWall = 30)
        stTieFirst.setMatchContext(intArrayOf(-exactTieDeficit, 0, 0, 0), handsRemaining = 1)
        val chTieFirst = stTieFirst.enumerateChoices()
        assertTrue(engine.rank(stTieFirst, chTieFirst).all { chTieFirst[it].kind == ChoiceKind.Hu })

        // 4. Final hand (rem=1), trailing by 4*huScore + 1 with wall >= 4: guaranteed loss -> decline Hu.
        val losingDeficit = exactTieDeficit + 1
        val stLosing = buildActState(tiles, liveWall = 30)
        stLosing.setMatchContext(intArrayOf(-losingDeficit, 0, 0, 0), handsRemaining = 1)
        val chLosing = stLosing.enumerateChoices()
        assertFalse(engine.rank(stLosing, chLosing).any { chLosing[it].kind == ChoiceKind.Hu })

        // 5. Final hand (rem=1), trailing by 4*huScore + 1 with liveWall < 4: no continuation draw -> take Hu.
        val stLastDraw = buildActState(tiles, liveWall = 3)
        stLastDraw.setMatchContext(intArrayOf(-losingDeficit, 0, 0, 0), handsRemaining = 1)
        val chLastDraw = stLastDraw.enumerateChoices()
        assertTrue(engine.rank(stLastDraw, chLastDraw).all { chLastDraw[it].kind == ChoiceKind.Hu })
    }

    @Test
    fun singleHandMatchOutperformsDefault() {
        val ev = EvEngine()
        val def = DefaultEngine()
        val engines = listOf<PlayingEngine>(ev, def)
        val zeros = IntArray(NUM_PLAYERS)
        var winsA = 0
        var winsB = 0
        var ties = 0
        val games = 2000
        for (g in 0 until games) {
            val pair = g ushr 1
            val seatToEngine = if ((g and 1) == 0) intArrayOf(0, 1, 0, 1) else intArrayOf(1, 0, 1, 0)
            val res = GameplayLoop.playGame(
                engines = engines,
                seatToEngine = seatToEngine,
                initialRng = Random(20261127L + pair * 1009L),
                eastSeat = pair % NUM_PLAYERS,
                allowChickenHands = true,
                matchScores = zeros,
                matchHandsRemaining = 1,
            )
            val maxScore = res.scoreDeltas.max()
            var aTop = false
            var bTop = false
            for (s in 0 until NUM_PLAYERS) {
                if (res.scoreDeltas[s] == maxScore) {
                    if (seatToEngine[s] == 0) aTop = true else bTop = true
                }
            }
            when {
                aTop && !bTop -> winsA++
                bTop && !aTop -> winsB++
                else -> ties++
            }
        }
        val score = (winsA + 0.5 * ties) / games
        println("1-hand match (n=$games): ev-v3=$winsA default=$winsB ties=$ties score=${"%.2f".format(score * 100)}%")
        assertTrue(
            score > 0.51,
            "Expected ev-v3 to beat default in 1-hand clinching match, got ${"%.2f".format(score * 100)}% ($winsA/$winsB/$ties)",
        )
    }

    private fun buildActState(tiles: IntArray, liveWall: Int): GameState {
        val state = GameState()
        state.eastSeat = 0
        state.currentPlayer = 0
        state.decisionType = DecisionType.ActOnHand
        state.liveWallSize = liveWall
        state.allowChickenHands = true

        val hand = state.players[0]
        for (t in tiles) hand.concealed[t]++
        hand.activeConcealedTileCount = -1

        for (p in 0 until NUM_PLAYERS) {
            for (t in 0 until NUM_TILE_TYPES) {
                state.unknownTileCountsByPlayer[p][t] = 4
            }
        }
        for (t in 0 until NUM_TILE_TYPES) {
            state.unknownTileCountsByPlayer[0][t] -= hand.concealed[t]
        }
        return state
    }
}
