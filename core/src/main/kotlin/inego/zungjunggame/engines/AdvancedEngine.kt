package inego.zungjunggame.engines

import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.GameState

/** Keep a Chow or Pung and its follow-up discard under the same Strong policy. */
class AdvancedEngine(
    private val standard: PlayingEngine,
    private val strong: PlayingEngine,
) : PlayingEngine {
    override fun name(): String = "advanced"

    override fun rank(state: GameState, choices: ChoiceList): IntArray {
        val ordinaryTurn = state.decisionType == DecisionType.ActOnHand &&
            (state.lastDrawnPlayer >= 0 || state.lastDiscarder < 0)
        val policy = if (ordinaryTurn) standard else strong
        return policy.rank(state, choices)
    }

    override fun clone(): PlayingEngine = AdvancedEngine(standard.clone(), strong.clone())
}
