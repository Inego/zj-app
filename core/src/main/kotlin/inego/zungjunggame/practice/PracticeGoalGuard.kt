package inego.zungjunggame.practice

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engine.SeatWinds
import inego.zungjunggame.engine.Tiles

/**
 * The two pure goal checks every practice player policy must agree on: the
 * live [PracticeExerciseSession] and the forward [PracticePathRecovery]
 * rollout both call these exact functions, so a move the session calls
 * goal-breaking is precisely a move the rollout filters out — zero drift.
 */
internal object PracticeGoalGuard {

    /**
     * True when claiming the Hu available in [state] would score every
     * required pattern. Scores the hypothetical Hu PlayerState-style rather
     * than applying it on a GameState copy (mid-reaction-window copies do not
     * score reliably). Discard wins fold the claimed tile in, mirroring
     * Scoring's claimedDiscard convention.
     */
    fun huSatisfiesGoals(state: GameState, goals: PracticeGoals, playerSeat: Int): Boolean {
        val ps = state.players[playerSeat].copy()
        var claimedDiscard = -1
        var winningTile = -1
        if (state.decisionType == DecisionType.ReactToDiscard && state.lastDiscarded >= 0) {
            winningTile = state.lastDiscarded
            if (ps.concealed[winningTile] >= 4) return false
            ps.concealed[winningTile]++
            claimedDiscard = winningTile
        } else if (state.lastDrawnPlayer == playerSeat && state.lastDrawnTile >= 0) {
            winningTile = state.lastDrawnTile
        }
        val details = Scoring.computeHandScoreDetails(
            ps, playerSeat, state.eastSeat,
            allowChickenHands = state.allowChickenHands,
            claimedDiscard = claimedDiscard,
            winningTile = winningTile,
        )
        return goals.satisfiedBy(details)
    }

    /**
     * Why [choice] would break a required pattern, or null when it is safe.
     * Only exposures can break a goal: discards, passes and keeps never
     * violate an invariant.
     */
    fun goalInvariantViolation(
        state: GameState,
        goals: PracticeGoals,
        playerSeat: Int,
        choice: Choice,
    ): String? {
        val req = goals.patterns
        val exposureKinds = setOf(
            ChoiceKind.Chow, ChoiceKind.Pung, ChoiceKind.Kong,
            ChoiceKind.PromoteKong, ChoiceKind.ConcealedKong,
        )
        if (choice.kind !in exposureKinds) return null
        if (goals.minimumValueHonors > 0 && choice.kind != ChoiceKind.PromoteKong) {
            val ps = state.players[playerSeat]
            val seatWind = SeatWinds.tileForPlayer(playerSeat, state.eastSeat)
            fun qualifies(tile: Int) = tile == seatWind || tile in Tiles.RED..Tiles.WHITE
            val committed = ps.pungsKongs.indices.count { ps.pungsKongs[it] > 0 && qualifies(it) }
            val added = if (choice.kind != ChoiceKind.Chow && qualifies(choice.payload)) 1 else 0
            if (committed + added + (4 - ps.meldCount - 1) < goals.minimumValueHonors) {
                return "not enough sets left for the required Value Honors"
            }
        }
        val tiles = if (choice.kind == ChoiceKind.Chow) {
            listOf(choice.payload, choice.payload + 1, choice.payload + 2)
        } else {
            listOf(choice.payload)
        }
        val openExposure = choice.kind != ChoiceKind.ConcealedKong
        val concealedRequired = setOf(
            PatternIds.CONCEALED_HAND, PatternIds.SEVEN_PAIRS, PatternIds.THIRTEEN_TERMINALS,
            PatternIds.NINE_GATES, PatternIds.FOUR_CONCEALED_TRIPLETS,
        )
        if (openExposure && req.any { it in concealedRequired }) {
            return "exposing a meld (${choice.kind} ${choice.payload}) breaks a required concealed pattern"
        }
        if (choice.kind == ChoiceKind.ConcealedKong &&
            req.any { it == PatternIds.SEVEN_PAIRS || it == PatternIds.THIRTEEN_TERMINALS || it == PatternIds.NINE_GATES }
        ) {
            return "declaring a concealed kong breaks the required irregular pattern"
        }
        if (choice.kind == ChoiceKind.Chow &&
            req.any {
                it == PatternIds.ALL_TRIPLETS || it == PatternIds.ALL_HONORS ||
                    it == PatternIds.MIXED_GREATER_TERMINALS || it == PatternIds.PURE_GREATER_TERMINALS
            }
        ) {
            return "claiming a chow breaks a required triplet/pung-shaped pattern"
        }
        if (choice.kind == ChoiceKind.Pung || choice.kind == ChoiceKind.Kong ||
            choice.kind == ChoiceKind.PromoteKong || choice.kind == ChoiceKind.ConcealedKong
        ) {
            if (PatternIds.ALL_SEQUENCES in req) {
                return "exposing a pung/kong breaks ALL_SEQUENCES"
            }
        }
        if (PatternIds.NO_TERMINALS in req && tiles.any { Tiles.isTerminalOrHonor(it) }) {
            return "exposing a terminal/honor meld breaks NO_TERMINALS"
        }
        // Suit commitment comes only from already-exposed melds (see
        // exposedSuits): with none exposed, any single-suit exposure sets
        // the direction and is legal; PURE additionally forbids honors.
        val committedSuits = exposedSuits(state, playerSeat)
        if (PatternIds.PURE_ONE_SUIT in req &&
            tiles.any { it >= 27 || (committedSuits.isNotEmpty() && it / 9 !in committedSuits) }
        ) {
            return "exposing an off-suit/honor meld breaks PURE_ONE_SUIT"
        }
        if (PatternIds.MIXED_ONE_SUIT in req && committedSuits.isNotEmpty() &&
            tiles.any { it < 27 && it / 9 !in committedSuits }
        ) {
            return "exposing a second-suit meld breaks MIXED_ONE_SUIT"
        }
        return null
    }

    /**
     * Suits committed by already-exposed melds only. Concealed tiles are
     * not commitment: an un-discarded 1m in hand must not make a Pin pung
     * look off-suit under PURE_ONE_SUIT (the 1m can still be discarded).
     */
    private fun exposedSuits(state: GameState, playerSeat: Int): Set<Int> {
        val ps = state.players[playerSeat]
        val suits = mutableSetOf<Int>()
        for (i in 0 until ps.meldCount) {
            val value = ps.meldValue[i]
            val tile = if (ps.meldKind[i] == PlayerState.MELD_CHOW) (value / 7) * 9 + (value % 7) else value
            if (tile < 27) suits += tile / 9
        }
        return suits
    }
}
