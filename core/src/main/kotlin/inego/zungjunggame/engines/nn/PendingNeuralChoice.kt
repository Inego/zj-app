package inego.zungjunggame.engines.nn

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.GameState

/** One outstanding decision per paced opponent picker. */
internal class PendingNeuralChoice {
    private data class Decision(
        val state: GameState,
        val policy: NnPlayingEngine,
        val actor: Int,
        val wall: Int,
        val historySize: Int,
        val choices: List<Choice>,
    )

    private class Request(val decision: Decision) {
        var complete = false
        var best: IntArray? = null
    }

    private var request: Request? = null

    val waiting get() = request?.complete == false
    fun clear() { request = null }

    fun poll(state: GameState, policy: NnPlayingEngine, list: ChoiceList): Choice? {
        val choices = list.asList()
        val decision = Decision(state, policy, state.currentPlayer, state.liveWallSize, state.publicHistory.events.size, choices)
        val existing = request?.takeIf { it.decision == decision }
        val current = existing ?: Request(decision).also {
            request = it
            policy.requestRank(state, list) { best ->
                it.best = best
                it.complete = true
            }
        }
        if (!current.complete) return null
        request = null
        val best = current.best ?: policy.fallbackRank(state, list)
        return list[policy.botIndex(state, list, best)]
    }
}
