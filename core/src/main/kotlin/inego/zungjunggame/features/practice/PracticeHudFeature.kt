package inego.zungjunggame.features.practice

import inego.zungjunggame.input.Intent
import inego.zungjunggame.runtime.FeatureRegistry
import inego.zungjunggame.runtime.RouteActions
import inego.zungjunggame.runtime.RouteIds
import inego.zungjunggame.runtime.RouteSpecs
import inego.zungjunggame.ui.ComponentAction
import inego.zungjunggame.ui.stack.Route

/** Registers the [RouteIds.PRACTICE_HUD] overlay with the runtime registry. */
object PracticeHudFeature {

    fun register(
        registry: FeatureRegistry,
        overlay: () -> PracticeHudOverlay = { PracticeHudOverlay() },
        hudState: () -> PracticeHudUiState? = { null },
    ) {
        val route = Route.Overlay(RouteIds.PRACTICE_HUD)
        registry.register(
            routeKey = route.key,
            factory = { registered ->
                PracticeHudComponent(
                    route = registered,
                    overlay = overlay(),
                    hudState = hudState,
                )
            },
            spec = RouteSpecs.specFor(route),
            actions = PracticeHudActions,
        )
    }
}

/** Maps the HUD controls to practice intents; the HUD itself owns no state. */
object PracticeHudActions : RouteActions {
    const val HINT = "practice.hudHint"
    const val UNDO = "practice.hudUndo"
    const val RESTART = "practice.hudRestart"
    const val NEW_DEAL = "practice.hudNewDeal"
    const val PATTERNS = "practice.hudPatterns"

    fun actionFor(verdict: PracticeHudVerdict): ComponentAction? = when (verdict.selectedId) {
        PracticeHudOverlay.SELECT_HINT -> ComponentAction(HINT)
        PracticeHudOverlay.SELECT_UNDO -> ComponentAction(UNDO)
        PracticeHudOverlay.SELECT_RESTART -> ComponentAction(RESTART)
        PracticeHudOverlay.SELECT_NEW_DEAL -> ComponentAction(NEW_DEAL)
        PracticeHudOverlay.SELECT_PATTERNS -> ComponentAction(PATTERNS)
        else -> null
    }

    override fun toIntent(route: Route, action: ComponentAction): Intent? = when (action.id) {
        HINT -> Intent.PracticeHint
        UNDO -> Intent.PracticeUndo
        RESTART -> Intent.PracticeRestart
        NEW_DEAL -> Intent.PracticeNewDeal
        PATTERNS -> Intent.OpenPracticeSetup
        else -> null
    }

    override fun outside(): Intent? = null

    override fun back(route: Route): Intent? = null
}
