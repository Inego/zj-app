package inego.zungjunggame.practice

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engine.SeatWinds

/** Checks shared by the session and forward recovery policy. */
internal object PracticeGoalGuard {
    fun huSatisfiesGoals(state: GameState, goals: PracticeGoals, playerSeat: Int): Boolean =
        goals.satisfiedBy(Scoring.computeHandScoreDetails(
            state, playerSeat, includeClaimedDiscard = state.decisionType == DecisionType.ReactToDiscard,
        ))

    /** Project only the tiles in a declaration. Do not draw a hidden kong supplement
     * or consult competing bids. The engine alone decides whether this claim lands. */
    fun declaredHand(state: GameState, seat: Int, choice: Choice): PlayerState? {
        val t = choice.payload
        val hand = state.players[seat]
        return when (choice.kind) {
            ChoiceKind.Chow -> hand.copy().apply {
                recordMeldExposure(PlayerState.MELD_CHOW, t / 9 * 7 + t % 9)
                for (tile in t..t + 2) if (tile != state.lastDiscarded) concealed[tile]--
            }
            ChoiceKind.PromoteKong -> hand.copy().apply {
                promoteMeldToKong(t)
                concealed[t]--
            }
            ChoiceKind.Pung, ChoiceKind.Kong, ChoiceKind.ConcealedKong -> hand.copy().apply {
                val kind = when (choice.kind) {
                    ChoiceKind.Pung -> PlayerState.PK_OPEN_PUNG
                    ChoiceKind.Kong -> PlayerState.PK_OPEN_KONG
                    else -> PlayerState.PK_CONCEALED_KONG
                }
                recordMeldExposure(PlayerState.MELD_SET, t, setState = kind)
                concealed[t] -= when (choice.kind) {
                    ChoiceKind.Pung -> 2
                    ChoiceKind.Kong -> 3
                    else -> 4
                }
            }
            else -> null
        }
    }

    /** A rollout may avoid a bid whose success would break the target. */
    fun allowsBid(state: GameState, goals: PracticeGoals, seat: Int, choice: Choice): Boolean {
        val hand = declaredHand(state, seat, choice) ?: return true
        return PracticeShape(goals, SeatWinds.tileForPlayer(seat, state.eastSeat)).accepts(hand)
    }
}
