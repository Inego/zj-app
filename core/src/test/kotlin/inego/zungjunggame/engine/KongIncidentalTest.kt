package inego.zungjunggame.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Win on Kong (9.2) and Robbing a Kong (9.3): legal choices, scoring, settlement.
 */
class KongIncidentalTest {

    @Test
    fun concealedKongSupplementHuIncludesWinOnKong() {
        val state = concealedKongReadyForWinOnSupplement()
        val liveBefore = state.liveWallSize
        state.applyChoice(Choice.concealedKong(Tiles.EAST))

        assertTrue(state.lastDrawWasKongSupplement)
        assertEquals(DecisionType.ActOnHand, state.decisionType)
        assertEquals(0, state.currentPlayer)
        assertEquals(liveBefore - 1, state.liveWallSize)

        val choices = state.enumerateChoices().asList()
        val hu = choices.firstOrNull { it.kind == ChoiceKind.Hu }
        assertTrue(hu != null, "expected Hu on kong supplement")
        assertTrue(hu.huScore() >= 10)
        assertTrue(choices.any { it.kind == ChoiceKind.Discard }, "Hu is optional; discards stay legal")

        state.applyChoice(hu)
        val details = Scoring.computeHandScoreDetails(state)
        assertTrue(details.components.any { it.id == PatternIds.WIN_ON_KONG && it.points == 10 })
        val deltas = state.computeScoreDeltas()
        // Self-draw: each of the other three pays full hand value.
        assertEquals(details.totalScore * 3, deltas[0])
        assertEquals(-details.totalScore, deltas[1])
    }

    @Test
    fun discardAfterKongClearsWinOnKongFlag() {
        val state = concealedKongReadyForWinOnSupplement()
        state.applyChoice(Choice.concealedKong(Tiles.EAST))
        assertTrue(state.lastDrawWasKongSupplement)
        val discard = state.enumerateChoices().asList().first { it.kind == ChoiceKind.Discard }
        state.applyChoice(discard)
        assertFalse(state.lastDrawWasKongSupplement)
        assertEquals(DecisionType.ReactToDiscard, state.decisionType)
    }

    @Test
    fun winOnKongStacksWithFinalDrawWhenSupplementIsSeabed() {
        val state = concealedKongReadyForWinOnSupplement()
        state.liveWallSize = 1
        val drawIndex = LIVE_WALL_DRAWABLE_SIZE - 1
        state.wall[drawIndex] = Tiles.BAMBOO_3
        state.applyChoice(Choice.concealedKong(Tiles.EAST))
        assertEquals(0, state.liveWallSize)
        assertTrue(state.lastDrawWasKongSupplement)
        state.applyChoice(state.enumerateChoices().asList().first { it.kind == ChoiceKind.Hu })
        val ids = Scoring.computeHandScoreDetails(state).components.map { it.id }
        assertTrue(PatternIds.WIN_ON_KONG in ids)
        assertTrue(PatternIds.FINAL_DRAW in ids)
    }

    @Test
    fun promoteKongSkippedRobWindowWhenNobodyCanHu() {
        val state = promoterReadyToPromote(robberCanHu = false)
        val liveBefore = state.liveWallSize
        state.applyChoice(Choice.promoteKong(Tiles.DOT_5))
        assertFalse(state.kongRobWindow)
        assertEquals(PlayerState.PK_OPEN_KONG, state.players[0].pungsKongs[Tiles.DOT_5])
        assertEquals(DecisionType.ActOnHand, state.decisionType)
        assertEquals(0, state.currentPlayer)
        assertTrue(state.lastDrawWasKongSupplement)
        assertEquals(liveBefore - 1, state.liveWallSize)
    }

    @Test
    fun promoteKongOpensRobWindowWhenAnotherSeatCanHu() {
        val state = promoterReadyToPromote(robberCanHu = true)
        state.applyChoice(Choice.promoteKong(Tiles.DOT_5))

        assertTrue(state.kongRobWindow)
        assertEquals(DecisionType.ReactToDiscard, state.decisionType)
        assertEquals(PlayerState.PK_OPEN_PUNG, state.players[0].pungsKongs[Tiles.DOT_5])
        assertEquals(Tiles.DOT_5, state.lastDiscarded)
        assertEquals(0, state.lastDiscarder)
        assertEquals(1, state.currentPlayer)

        val kinds = state.enumerateChoices().asList().map { it.kind }.toSet()
        assertEquals(setOf(ChoiceKind.Pass, ChoiceKind.Hu), kinds)
        assertFalse(ChoiceKind.Pung in kinds)
        assertFalse(ChoiceKind.Chow in kinds)
    }

    @Test
    fun robKongHuScoresNinePointThreeAndPaysAsDiscardWin() {
        val state = promoterReadyToPromote(robberCanHu = true)
        state.applyChoice(Choice.promoteKong(Tiles.DOT_5))
        val hu = state.enumerateChoices().asList().first { it.kind == ChoiceKind.Hu }
        // Seats 2 and 3 have not bid yet; apply Hu then they must still bid... 
        // Rank is collected after all three have reacted. Seat 1 Hu, 2 pass, 3 pass.
        state.applyChoice(hu)
        assertEquals(2, state.currentPlayer)
        state.applyChoice(Choice.pass())
        assertEquals(3, state.currentPlayer)
        state.applyChoice(Choice.pass())

        assertTrue(state.isTerminal())
        assertEquals(1, state.currentPlayer)
        assertTrue(state.kongRobWindow)
        assertEquals(PlayerState.PK_OPEN_PUNG, state.players[0].pungsKongs[Tiles.DOT_5])

        val details = Scoring.computeHandScoreDetails(state)
        assertTrue(details.components.any { it.id == PatternIds.ROBBING_A_KONG && it.points == 10 })
        assertTrue(details.components.none { it.id == PatternIds.FINAL_DISCARD })
        assertTrue(details.components.none { it.id == PatternIds.CHICKEN_HAND })

        val deltas = state.computeScoreDeltas()
        assertEquals(details.totalScore * 3, deltas[1])
        // Win on discard, value typically > 25 with all triplets — discarder (seat 0) pays extra.
        assertTrue(deltas[0] < 0)
        assertEquals(0, deltas[1] + deltas[0] + deltas[2] + deltas[3])
    }

    @Test
    fun robWindowAllPassCompletesKongAndDrawsSupplement() {
        val state = promoterReadyToPromote(robberCanHu = true)
        val liveBefore = state.liveWallSize
        state.applyChoice(Choice.promoteKong(Tiles.DOT_5))
        assertTrue(state.kongRobWindow)
        // Seat 1 can Hu but passes; 2 and 3 pass.
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pass())

        assertFalse(state.kongRobWindow)
        assertEquals(PlayerState.PK_OPEN_KONG, state.players[0].pungsKongs[Tiles.DOT_5])
        assertEquals(DecisionType.ActOnHand, state.decisionType)
        assertEquals(0, state.currentPlayer)
        assertTrue(state.lastDrawWasKongSupplement)
        assertEquals(liveBefore - 1, state.liveWallSize)
        assertTrue(state.discards[0].isEmpty(), "robbed-or-passed promote tile is not a river discard")
    }

    @Test
    fun concealedKongIsNotRobbed() {
        val state = concealedKongReadyForWinOnSupplement()
        state.applyChoice(Choice.concealedKong(Tiles.EAST))
        assertFalse(state.kongRobWindow)
        assertEquals(DecisionType.ActOnHand, state.decisionType)
        assertEquals(PlayerState.PK_CONCEALED_KONG, state.players[0].pungsKongs[Tiles.EAST])
    }

    /**
     * ZJR-011: Win on Kong (9.2) belongs to the seat that drew the supplement.
     * `isWinOnKongContext` keyed only on `decisionType` and `lastDrawWasKongSupplement`,
     * so scoring any seat during another seat's supplement turn added `+10`.
     */
    @Test
    fun winOnKongDoesNotApplyToASeatThatDidNotDrawTheSupplement() {
        val state = kongSupplementTurn()
        val details = Scoring.computeHandScoreDetails(state, winner = 1, includeClaimedDiscard = false)

        assertTrue(
            details.totalScore > 0,
            "seat 1's hand must be a scoring winning shape: ${details.components}",
        )
        assertTrue(
            details.components.none { it.id == PatternIds.WIN_ON_KONG },
            "Win on Kong belongs to the seat that drew the supplement: ${details.components}",
        )

        // The whole +10 is spurious: an otherwise identical turn without a kong
        // supplement scores exactly the same for seat 1.
        val control = kongSupplementTurn()
        control.lastDrawWasKongSupplement = false
        assertEquals(
            Scoring.computeHandScoreDetails(control, winner = 1, includeClaimedDiscard = false).totalScore,
            details.totalScore,
        )

        assertEquals(
            details.totalScore,
            Scoring.computeHandScoreValue(state, winner = 1, includeClaimedDiscard = false),
            "the fast path must agree with the detailed scorer",
        )
    }

    @Test
    fun winOnKongStillAppliesToTheSeatThatDrewTheSupplement() {
        val state = kongSupplementTurn()
        val details = Scoring.computeHandScoreDetails(state, winner = 0, includeClaimedDiscard = false)

        assertTrue(
            details.components.any { it.id == PatternIds.WIN_ON_KONG && it.points == 10 },
            "the supplement drawer keeps Win on Kong: ${details.components}",
        )
        assertEquals(
            details.totalScore,
            Scoring.computeHandScoreValue(state, winner = 0, includeClaimedDiscard = false),
            "the fast path must agree with the detailed scorer",
        )
    }

    /**
     * Seat 0 has just drawn a kong supplement and is deciding on its own hand; seats 0
     * and 1 both hold 123m 456m 789m 222p 55p. `liveWallSize` is mid-wall, so no
     * 9.1 / 9.4 incidental is in play.
     */
    private fun kongSupplementTurn(): GameState {
        val state = GameState()
        state.eastSeat = 0
        state.currentPlayer = 0
        state.decisionType = DecisionType.ActOnHand
        state.liveWallSize = 20
        state.lastDrawnPlayer = 0
        state.lastDrawnTile = Tiles.DOT_5
        state.lastDrawWasKongSupplement = true
        for (seat in 0..1) {
            val hand = state.players[seat]
            for (tile in Tiles.CHAR_1..Tiles.CHAR_9) hand.concealed[tile] = 1
            hand.concealed[Tiles.DOT_2] = 3
            hand.concealed[Tiles.DOT_5] = 2
            hand.activeConcealedTileCount = -1
        }
        return state
    }

    /**
     * ZJR-012 item 9: a Pung / Chow claim must clear [GameState.lastDrawWasKongSupplement].
     * A legal `Discard` / `PromoteKong` already cleared it before the window opened, but a
     * synthetic or hydrated state can reach `applyResolution` with the flag still set and
     * then award a bogus `Win on Kong (+10)`.
     */
    @Test
    fun pungClaimClearsAStaleKongSupplementFlag() {
        val state = staleSupplementWindow()
        state.players[1].concealed[Tiles.DOT_5] = 2

        state.applyResolution(ReactionResolution.Winning(1, Choice.pung(Tiles.DOT_5)))

        assertEquals(DecisionType.ActOnHand, state.decisionType)
        assertFalse(
            state.lastDrawWasKongSupplement,
            "a Pung claim replaces the draw, so no kong supplement can be pending",
        )
    }

    @Test
    fun chowClaimClearsAStaleKongSupplementFlag() {
        val state = staleSupplementWindow()
        state.players[1].concealed[Tiles.DOT_3] = 1
        state.players[1].concealed[Tiles.DOT_4] = 1

        state.applyResolution(ReactionResolution.Winning(1, Choice.chow(Tiles.DOT_3)))

        assertEquals(DecisionType.ActOnHand, state.decisionType)
        assertFalse(
            state.lastDrawWasKongSupplement,
            "a Chow claim replaces the draw, so no kong supplement can be pending",
        )
    }

    @Test
    fun kongClaimStillSetsTheSupplementFlag() {
        val state = staleSupplementWindow()
        state.players[1].concealed[Tiles.DOT_5] = 3
        state.wall[LIVE_WALL_DRAWABLE_SIZE - 40] = Tiles.CHAR_1

        state.applyResolution(ReactionResolution.Winning(1, Choice.kong(Tiles.DOT_5)))

        assertTrue(
            state.lastDrawWasKongSupplement,
            "an exposed kong draws a supplement, which is exactly what the flag means",
        )
    }

    @Test
    fun huClaimLeavesTheSupplementFlagUntouched() {
        val state = staleSupplementWindow()

        state.applyResolution(ReactionResolution.Winning(1, Choice.hu(10)))

        assertTrue(state.isTerminal())
        assertTrue(
            state.lastDrawWasKongSupplement,
            "the Hu branch returns before any flag write and must stay that way",
        )
    }

    /**
     * The reason the flag matters: with the claimer's own seat still named as the last
     * drawer (a synthetic state no legal transition produces), a surviving flag awards
     * `Win on Kong (9.2, +10)` on a turn that began with a claim.
     */
    @Test
    fun aStaleSupplementFlagCannotAwardWinOnKongAfterAClaim() {
        val state = staleSupplementWindow()
        state.lastDrawnPlayer = 1
        state.lastDrawnTile = Tiles.DOT_5
        // 111p 222p 333p 55s in hand plus two 5p to claim with: all triplets once the
        // open pung of 5p lands.
        val hand = state.players[1]
        for (tile in listOf(Tiles.DOT_1, Tiles.DOT_2, Tiles.DOT_3)) hand.concealed[tile] = 3
        hand.concealed[Tiles.BAMBOO_5] = 2
        hand.concealed[Tiles.DOT_5] = 2
        hand.ensureActiveConcealedTiles()

        state.applyResolution(ReactionResolution.Winning(1, Choice.pung(Tiles.DOT_5)))

        val details = Scoring.computeHandScoreDetails(state, winner = 1, includeClaimedDiscard = false)
        assertTrue(
            details.totalScore > 0,
            "seat 1 must hold a scoring winning shape: ${details.components}",
        )
        assertTrue(
            details.components.any { it.id != PatternIds.WIN_ON_KONG },
            "the hand must score on its own, not only through the bogus bonus: ${details.components}",
        )
        assertTrue(
            details.components.none { it.id == PatternIds.WIN_ON_KONG },
            "a claim is not a kong supplement: ${details.components}",
        )
    }

    /**
     * A `ReactToDiscard` window where seat 0 has just discarded 5p, carrying a stale
     * kong-supplement flag that no legal transition could have produced.
     */
    private fun staleSupplementWindow(): GameState {
        val state = GameState()
        state.eastSeat = 0
        state.decisionType = DecisionType.ReactToDiscard
        state.currentPlayer = 1
        state.lastDiscarder = 0
        state.lastDiscarded = Tiles.DOT_5
        state.liveWallSize = 40
        state.lastDrawWasKongSupplement = true
        return state
    }

    @Test
    fun claimedDiscardKongIsNotRobbed() {
        val state = GameState()
        state.decisionType = DecisionType.ReactToDiscard
        state.lastDiscarder = 0
        state.lastDiscarded = Tiles.EAST
        state.liveWallSize = 40
        state.currentPlayer = 1
        state.wall[LIVE_WALL_DRAWABLE_SIZE - 40] = Tiles.CHAR_1
        state.players[1].concealed[Tiles.EAST] = 3
        state.players[1].activeConcealedTileCount = -1

        state.applyChoice(Choice.kong(Tiles.EAST))
        state.applyChoice(Choice.pass())
        state.applyChoice(Choice.pass())

        assertFalse(state.kongRobWindow)
        assertEquals(DecisionType.ActOnHand, state.decisionType)
        assertEquals(1, state.currentPlayer)
        assertEquals(PlayerState.PK_OPEN_KONG, state.players[1].pungsKongs[Tiles.EAST])
        assertTrue(state.lastDrawWasKongSupplement)
    }

    /**
     * Seat 0: 4× East + 111p 222p 33s 99s. Next wall tile is 3-bamboo (completes
     * the third triplet after the concealed kong).
     */
    private fun concealedKongReadyForWinOnSupplement(): GameState {
        val state = GameState()
        state.eastSeat = 0
        state.currentPlayer = 0
        state.decisionType = DecisionType.ActOnHand
        state.allowChickenHands = false
        state.liveWallSize = 40
        state.lastDrawnPlayer = 0
        state.lastDrawnTile = Tiles.EAST
        val drawIndex = LIVE_WALL_DRAWABLE_SIZE - state.liveWallSize
        state.wall[drawIndex] = Tiles.BAMBOO_3
        val hand = state.players[0]
        hand.concealed[Tiles.EAST] = 4
        hand.concealed[Tiles.DOT_1] = 3
        hand.concealed[Tiles.DOT_2] = 3
        hand.concealed[Tiles.BAMBOO_3] = 2
        hand.concealed[Tiles.BAMBOO_9] = 2
        hand.activeConcealedTileCount = -1
        return state
    }

    /**
     * Seat 0 promotes an open pung of 5-dot. When [robberCanHu], seat 1 is waiting
     * on that tile; otherwise seat 1 has a junk hand.
     */
    private fun promoterReadyToPromote(robberCanHu: Boolean): GameState {
        val state = GameState()
        state.eastSeat = 0
        state.currentPlayer = 0
        state.decisionType = DecisionType.ActOnHand
        state.allowChickenHands = false
        state.liveWallSize = 40
        state.lastDrawnPlayer = 0
        state.lastDrawnTile = Tiles.DOT_5
        val drawIndex = LIVE_WALL_DRAWABLE_SIZE - state.liveWallSize
        state.wall[drawIndex] = Tiles.CHAR_9

        val you = state.players[0]
        you.pungsKongs[Tiles.DOT_5] = PlayerState.PK_OPEN_PUNG
        you.pungKongCalledFrom[Tiles.DOT_5] = 2
        you.concealed[Tiles.DOT_5] = 1
        you.concealed[Tiles.CHAR_1] = 2
        you.concealed[Tiles.CHAR_2] = 2
        you.concealed[Tiles.CHAR_3] = 2
        you.concealed[Tiles.BAMBOO_8] = 2
        you.concealed[Tiles.WHITE] = 2
        you.activeConcealedTileCount = -1

        val robber = state.players[1]
        if (robberCanHu) {
            // 111p 222p 333s 444s pair wait 5p — all triplets on the 5p.
            robber.concealed[Tiles.DOT_1] = 3
            robber.concealed[Tiles.DOT_2] = 3
            robber.concealed[Tiles.BAMBOO_3] = 3
            robber.concealed[Tiles.BAMBOO_4] = 3
            robber.concealed[Tiles.DOT_5] = 1
        } else {
            robber.concealed[Tiles.CHAR_1] = 1
            robber.concealed[Tiles.CHAR_9] = 1
            robber.concealed[Tiles.DOT_1] = 1
            robber.concealed[Tiles.DOT_9] = 1
            robber.concealed[Tiles.BAMBOO_1] = 1
            robber.concealed[Tiles.BAMBOO_9] = 1
            robber.concealed[Tiles.EAST] = 1
            robber.concealed[Tiles.SOUTH] = 1
            robber.concealed[Tiles.WEST] = 1
            robber.concealed[Tiles.NORTH] = 1
            robber.concealed[Tiles.RED] = 1
            robber.concealed[Tiles.GREEN] = 1
            robber.concealed[Tiles.WHITE] = 1
        }
        robber.activeConcealedTileCount = -1
        return state
    }
}
