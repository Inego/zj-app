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
    private val pending = inego.zungjunggame.engines.nn.PendingNeuralChoice()
    override val waitingForChoice get() = pending.waiting

    override fun applyOne(state: GameState): Boolean {
        val policy = engine()
        if (policy !is NnPlayingEngine || !policy.asynchronous) {
            pending.clear()
            return board.tryApplyEngineOrTrivialPass(state, policy)
        }
        val choices = board.allowedChoices(state)
        if (choices.size <= 1) {
            pending.clear()
            return choices.firstOrNull()?.let { board.tryApply(state, it) } ?: false
        }
        val pick = pending.poll(state, policy, BoardController.toChoiceList(choices)) ?: return false
        return board.tryApply(state, pick)
    }
}
