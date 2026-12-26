package inego.zungjunggame.app

import inego.zungjunggame.features.practice.PracticeSetupCodec
import inego.zungjunggame.features.practice.PracticeSetupState
import inego.zungjunggame.features.practice.PracticePage
import inego.zungjunggame.features.practice.PracticePreset
import inego.zungjunggame.practice.PracticeGoals
import inego.zungjunggame.practice.PracticeTask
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

    private val setup = Route.Modal(RouteIds.PRACTICE_SETUP).key
    private val picker = Route.Modal(RouteIds.PRACTICE_PICKER).key

    override fun pick(index: Int) {
        val parent = routeUiState.read(setup, PracticeSetupCodec) ?: host.setupFallback()
        val single = parent.page == PracticePage.Home
        val seed = if (single) parent.goals else parent.working.combos.getOrNull(index) ?: PracticeGoals()
        val draft = PracticeSetupState(page = PracticePage.Pick, pick = seed,
            row = index)
        routes.showPicker(true)
        routeUiState.put(picker, RouteUiValue(PracticeSetupCodec.type, PracticeSetupCodec.encode(draft)))
    }

    override fun applyPick() {
        val draft = routeUiState.read(picker, PracticeSetupCodec) ?: return
        val parent = routeUiState.read(setup, PracticeSetupCodec) ?: host.setupFallback()
        val next = if (parent.page == PracticePage.Home) parent.copy(goals = draft.pick) else {
            val items = parent.working.combos
            val combos = if (draft.row < 0) items + draft.pick
                else items.mapIndexed { i, old -> if (i == draft.row) draft.pick else old }
            parent.copy(working = parent.working.copy(combos = combos))
        }
        routeUiState.put(setup, RouteUiValue(PracticeSetupCodec.type, PracticeSetupCodec.encode(next)), remember = true)
        closePicker()
    }

    override fun closePicker() = routes.showPicker(false)

    override fun deleteList(index: Int, name: String) {
        val draft = routeUiState.read(setup, PracticeSetupCodec) ?: return
        if (draft.page != PracticePage.Edit || draft.editing != index || index !in draft.lists.indices ||
            draft.working.name != name) return
        val selected = when {
            draft.selected == index -> PracticePreset.defaultPreset.id
            draft.selected > index -> draft.selected - 1
            else -> draft.selected
        }
        val next = draft.leaveList().copy(lists = draft.lists.filterIndexed { i, _ -> i != index }, selected = selected)
        routeUiState.put(setup, RouteUiValue(PracticeSetupCodec.type, PracticeSetupCodec.encode(next)), remember = true)
    }

    override fun startGeneration() {
        // When the player starts without editing, fall back to the host's setup draft.
        val draft = routeUiState.read(Route.Modal(RouteIds.PRACTICE_SETUP).key, PracticeSetupCodec)
            ?: host.setupFallback()
        if (draft.targets.any { it.patterns.isEmpty() }) return
        clearBlockedFeedback()
        host.startGeneration(
            PracticeTask(
                combos = draft.targets,
                difficulty = draft.difficulty.difficulty,
                playerSeat = 0,
                allowChickenHands = draft.allowChickenHands,
                fastBots = draft.fastBots,
            ),
        )
    }

    override fun cancelGeneration() {
        host.cancelGeneration()
    }

    override fun closeSetup() {
        val parent = routeUiState.read(setup, PracticeSetupCodec)?.back()
        if (parent != null) {
            routeUiState.put(setup, RouteUiValue(PracticeSetupCodec.type, PracticeSetupCodec.encode(parent)), remember = true)
            return
        }
        host.resetGeneration()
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

    override fun tapTarget() {
        playHost.session?.tapTarget()
    }

    override fun newDeal() {
        host.newDeal()
    }

    override fun leave() {
        host.leave()
    }
}
