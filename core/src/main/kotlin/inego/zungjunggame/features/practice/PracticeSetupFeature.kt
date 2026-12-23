package inego.zungjunggame.features.practice

import com.badlogic.gdx.graphics.Camera
import com.badlogic.gdx.graphics.OrthographicCamera
import inego.zungjunggame.input.Intent
import inego.zungjunggame.runtime.FeatureRegistry
import inego.zungjunggame.runtime.RouteActions
import inego.zungjunggame.runtime.RouteIds
import inego.zungjunggame.runtime.RouteSpecs
import inego.zungjunggame.ui.ComponentAction
import inego.zungjunggame.ui.RouteUiState
import inego.zungjunggame.ui.stack.Route

/** Registers the [RouteIds.PRACTICE_SETUP] modal with the runtime registry. */
object PracticeSetupFeature {

    fun register(
        registry: FeatureRegistry,
        overlay: () -> PracticeSetupOverlay = { PracticeSetupOverlay() },
        fallback: () -> PracticeSetupState = { PracticeSetupState() },
        generation: () -> PracticeGenerationUiState = { PracticeGenerationUiState() },
        camera: () -> Camera = { OrthographicCamera() },
        routeUi: RouteUiState = RouteUiState(),
    ) {
        val route = Route.Modal(RouteIds.PRACTICE_SETUP)
        registry.register(
            routeKey = route.key,
            factory = { registered ->
                PracticeSetupComponent(
                    route = registered,
                    overlay = overlay(),
                    fallback = fallback,
                    generation = generation,
                    camera = camera,
                    state = routeUi.port(registered.key, PracticeSetupCodec),
                )
            },
            spec = RouteSpecs.specFor(route),
            actions = PracticeSetupActions,
        )
    }
}

/**
 * Maps the setup card's terminal controls to intents: Start begins
 * generation from the card's stored draft, Cancel closes the card, and
 * back dismisses it the same way. Draft edits are state writes handled
 * by the component and deliberately map to no intent.
 */
object PracticeSetupActions : RouteActions {
    const val START = "practice.startGeneration"
    const val CANCEL = "practice.cancelSetup"

    fun actionFor(verdict: PracticeSetupVerdict): ComponentAction? = when (verdict.selectedId) {
        PracticeSetupOverlay.SELECT_START -> ComponentAction(START)
        PracticeSetupOverlay.SELECT_CANCEL -> ComponentAction(CANCEL)
        else -> null
    }

    override fun toIntent(route: Route, action: ComponentAction): Intent? = when (action.id) {
        START -> Intent.PracticeStartGeneration
        CANCEL -> Intent.PracticeCloseSetup
        else -> null
    }

    override fun outside(): Intent = Intent.PracticeCloseSetup

    override fun back(route: Route): Intent = Intent.PracticeCloseSetup
}
