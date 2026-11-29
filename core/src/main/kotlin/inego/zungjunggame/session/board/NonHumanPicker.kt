package inego.zungjunggame.session.board

import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engines.nn.NnPlayingEngine
import inego.zungjunggame.engines.PlayingEngine

/**
 * Applies one decision for a non-human seat (or a scripted force).
 *
 * Free play uses [EngineNonHumanPicker] (the live game's policy via
 * [BoardController]). Tutorials may install a fixed / constrained picker without
 * changing the turn stepper loop in [NonHumanTurnStepper].
 */
fun interface NonHumanPicker {
    /**
     * Apply exactly one choice for the current decision (if possible).
     * @return true if [GameState.applyChoice] ran
     */
    fun applyOne(state: GameState): Boolean

    val waitingForChoice: Boolean get() = false
}

/**
 * Free-play non-human policy: trivial pass-only shortcut, else the host's live
 * [PlayingEngine] pick among [BoardController.allowedChoices] (identity gate
 * unless a lesson gate is installed).
 *
 * [engine] is a provider, not a value: the host resolves the level from the
 * live game every decision, so Start and restore need no picker reinstall.
 */
class EngineNonHumanPicker(
    private val board: BoardController,
    private val engine: () -> PlayingEngine,
) : NonHumanPicker {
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

    override val waitingForChoice: Boolean get() = request?.complete == false

    override fun applyOne(state: GameState): Boolean {
        val policy = engine()
        if (policy !is NnPlayingEngine || !policy.asynchronous) {
            request = null
            return board.tryApplyEngineOrTrivialPass(state, policy)
        }
        val choices = board.allowedChoices(state)
        if (choices.size <= 1) {
            request = null
            return choices.firstOrNull()?.let { board.tryApply(state, it) } ?: false
        }
        val decision = Decision(state, policy, state.currentPlayer, state.liveWallSize, state.publicHistory.events.size, choices)
        val list = BoardController.toChoiceList(choices)
        val existing = request?.takeIf { it.decision == decision }
        val current = existing ?: Request(decision).also {
            request = it
            policy.requestRank(state, list) { best ->
                it.best = best
                it.complete = true
            }
        }
        if (!current.complete) return false
        request = null
        val best = current.best ?: policy.fallbackRank(state, list)
        return board.tryApply(state, list[policy.botIndex(state, list, best)])
    }
}
