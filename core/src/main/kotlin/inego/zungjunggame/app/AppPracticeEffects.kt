package inego.zungjunggame.app

import inego.zungjunggame.features.practice.PracticeSetupCodec
import inego.zungjunggame.practice.PracticeExerciseSpec
import inego.zungjunggame.runtime.RouteIds
import inego.zungjunggame.runtime.RouteSpecs
import inego.zungjunggame.ui.RouteUiState
import inego.zungjunggame.ui.RouteUiValue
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
        // When the player starts without editing, fall back to the host's setup draft.
        val draft = routeUiState.read(Route.Modal(RouteIds.PRACTICE_SETUP).key, PracticeSetupCodec)
            ?: host.setupFallback()
        if (draft.goals.patterns.isEmpty()) return
        clearBlockedFeedback()
        host.startGeneration(
            PracticeExerciseSpec(
                goals = draft.goals,
                difficulty = draft.difficulty.difficulty,
                playerSeat = 0,
                allowChickenHands = draft.allowChickenHands,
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
        clearBlockedFeedback()
        routes.closeSetup()
    }

    private fun clearBlockedFeedback() {
        val route = Route.Modal(RouteIds.PRACTICE_SETUP)
        val draft = routeUiState.read(route.key, PracticeSetupCodec) ?: return
        if (draft.blocked != null) {
            routeUiState.put(
                route.key,
                RouteUiValue(PracticeSetupCodec.type, PracticeSetupCodec.encode(draft.copy(blocked = null))),
                remember = RouteSpecs.specFor(route).remembersState,
            )
        }
    }

    override fun hint() {
        playHost.publishHint()
    }

    override fun newDeal() {
        routes.dismissMenu()
        host.newDeal()
    }

    override fun leave() {
        host.leave()
    }
}
