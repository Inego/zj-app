package inego.zungjunggame.app

import inego.zungjunggame.features.practice.PracticeSetupCodec
import inego.zungjunggame.practice.PracticeExerciseSpec
import inego.zungjunggame.runtime.RouteIds
import inego.zungjunggame.ui.RouteUiState
import inego.zungjunggame.ui.stack.Route

/**
 * Practice setup, generation, and in-hand commands: the domain intents of
 * the pattern-practice destructured by [AppDispatcher] land here, where
 * the setup draft is read from its route state (the same store the card
 * writes), generation goes to the [PracticeHost], and in-hand verbs go
 * to the [PracticePlayHost].
 */
internal class AppPracticeEffects(
    private val host: PracticeHost,
    private val playHost: PracticePlayHost,
    private val routes: PracticeRoutesPort,
    private val routeUiState: RouteUiState,
) : PracticeEffects {

    override fun openSetup() {
        routes.openSetup()
    }

    override fun startGeneration() {
        // The setup route is non-persisted, so no draft is stored until the
        // player edits a control; Start over the fallback draft must still work.
        val draft = routeUiState.read(Route.Modal(RouteIds.PRACTICE_SETUP).key, PracticeSetupCodec)
            ?: host.setupFallback()
        if (draft.patterns.isEmpty()) return
        host.startGeneration(
            PracticeExerciseSpec(
                requiredPatterns = draft.patterns.toSet(),
                difficulty = draft.difficulty.difficulty,
                playerSeat = 0,
                allowChickenHands = false,
            ),
            draft.fastBots,
        )
    }

    override fun cancelGeneration() {
        host.cancelGeneration()
    }

    override fun closeSetup() {
        // Dismissing the card mid-generation must stop the worker, or the
        // finished exercise would hijack the screen a moment later.
        host.cancelGeneration()
        routes.closeSetup()
    }

    override fun hint() {
        playHost.publishHint()
    }

    override fun undo() {
        playHost.undoLast()
    }

    override fun restart() {
        routes.dismissGameMenu()
        playHost.restartHand()
    }

    override fun newDeal() {
        host.newDeal()
    }

    override fun leave() {
        host.leave()
    }
}
