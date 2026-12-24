package inego.zungjunggame.features.practice

import inego.zungjunggame.input.Intent
import inego.zungjunggame.persist.UiPreferences
import inego.zungjunggame.persist.UiPreferencesKey
import inego.zungjunggame.runtime.FeatureRegistry
import inego.zungjunggame.runtime.RouteActions
import inego.zungjunggame.runtime.RouteIds
import inego.zungjunggame.runtime.RouteSpecs
import inego.zungjunggame.state.DefaultStateStore
import inego.zungjunggame.state.InMemoryStateBackend
import inego.zungjunggame.state.StateSlot
import inego.zungjunggame.ui.ComponentAction
import inego.zungjunggame.ui.stack.Route

/** Registers the [RouteIds.PRACTICE_HUD] overlay with the runtime registry. */
object PracticeHudFeature {

    fun register(
        registry: FeatureRegistry,
        overlay: () -> PracticeHudOverlay = { PracticeHudOverlay() },
        hudState: () -> PracticeHudUiState? = { null },
        preferences: StateSlot<UiPreferences> = StateSlot(
            DefaultStateStore(InMemoryStateBackend()),
            UiPreferencesKey,
        ),
    ) {
        val route = Route.Overlay(RouteIds.PRACTICE_HUD)
        registry.register(
            routeKey = route.key,
            factory = { registered ->
                PracticeHudComponent(
                    route = registered,
                    preferences = preferences,
                    overlay = overlay(),
                    hudState = hudState,
                )
            },
            spec = RouteSpecs.specFor(route),
            actions = PracticeHudActions,
        )
    }
}

/** Maps the HUD controls and park drag to practice / preference intents; the HUD itself owns no state. */
object PracticeHudActions : RouteActions {
    const val HINT = "practice.hudHint"
    const val NEW_DEAL = "practice.hudNewDeal"
    const val PATTERNS = "practice.hudPatterns"
    const val PARK = "practice.hudPark"
    const val KEY_PARK_X = "parkX"
    const val KEY_PARK_Y = "parkY"

    fun actionFor(verdict: PracticeHudVerdict): ComponentAction? = when {
        verdict.parked -> ComponentAction(
            PARK,
            mapOf(KEY_PARK_X to verdict.parkX, KEY_PARK_Y to verdict.parkY),
        )
        verdict.selectedId == PracticeHudOverlay.SELECT_HINT -> ComponentAction(HINT)
        verdict.selectedId == PracticeHudOverlay.SELECT_NEW_DEAL -> ComponentAction(NEW_DEAL)
        verdict.selectedId == PracticeHudOverlay.SELECT_PATTERNS -> ComponentAction(PATTERNS)
        else -> null
    }

    override fun toIntent(route: Route, action: ComponentAction): Intent? = when (action.id) {
        HINT -> Intent.PracticeHint
        NEW_DEAL -> Intent.PracticeNewDeal
        PATTERNS -> Intent.OpenPracticeSetup
        PARK -> Intent.ParkPracticeHud(
            x = action.payload[KEY_PARK_X] as? Float ?: 0f,
            y = action.payload[KEY_PARK_Y] as? Float ?: 0f,
        )
        else -> null
    }

    override fun outside(): Intent? = null

    override fun back(route: Route): Intent? = null
}
