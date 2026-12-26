package inego.zungjunggame.features.practice

import inego.zungjunggame.features.confirm.ConfirmQuestion
import com.badlogic.gdx.graphics.Camera
import com.badlogic.gdx.graphics.OrthographicCamera
import inego.zungjunggame.input.Intent
import inego.zungjunggame.practice.PatternCatalog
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
        val progress = Route.Modal(RouteIds.PRACTICE_DEAL_PROGRESS)
        registry.register(
            routeKey = progress.key,
            factory = { registered -> PracticeDealProgressComponent(registered, generation) },
            spec = RouteSpecs.specFor(progress),
            actions = object : RouteActions {
                override fun back(route: Route) = Intent.PracticeCancelGeneration
                override fun toIntent(route: Route, action: ComponentAction): Intent? =
                    if (action.id == PracticeDealProgressComponent.CANCEL) Intent.PracticeCancelGeneration else null
            },
        )
        val picker = Route.Modal(RouteIds.PRACTICE_PICKER)
        registry.register(
            routeKey = picker.key,
            factory = { registered ->
                PracticeSetupComponent(registered, camera = camera,
                    state = routeUi.port(picker.key, PracticeSetupCodec),
                    parent = routeUi.port(route.key, PracticeSetupCodec))
            },
            spec = RouteSpecs.specFor(picker),
            actions = object : RouteActions {
                override fun back(route: Route) = Intent.PopRoute(picker.key)
                override fun outside() = Intent.PopRoute(picker.key)
                override fun toIntent(route: Route, action: ComponentAction): Intent? = when (action.id) {
                    PracticeSetupActions.APPLY -> Intent.PracticeApplyPick
                    PracticeSetupActions.CANCEL -> back(route)
                    else -> null
                }
            },
        )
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
    const val PICK = "practice.pick"
    const val APPLY = "practice.applyPick"
    const val START = "practice.startGeneration"
    const val CANCEL = "practice.cancelSetup"
    const val DELETE_LIST = "practice.deleteList"

    override fun toIntent(route: Route, action: ComponentAction): Intent? = when (action.id) {
        PICK -> Intent.PracticePick(action.payload["index"] as Int)
        START -> Intent.PracticeStartGeneration
        CANCEL -> Intent.PracticeCloseSetup
        DELETE_LIST -> Intent.PushRoute(ConfirmQuestion.DeletePracticeList(
            action.payload["index"] as Int, action.payload["name"] as String,
        ).route())
        in PatternCatalog.SUPPORTED -> Intent.OpenReference(action.id)
        else -> null
    }

    override fun outside(): Intent = Intent.PracticeCloseSetup

    override fun back(route: Route): Intent = Intent.PracticeCloseSetup
}
