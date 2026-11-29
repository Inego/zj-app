package inego.zungjunggame.features.neural

import inego.zungjunggame.engines.nn.NnLoadSummary
import inego.zungjunggame.input.Intent
import inego.zungjunggame.runtime.FeatureRegistry
import inego.zungjunggame.runtime.RouteActions
import inego.zungjunggame.runtime.RouteIds
import inego.zungjunggame.runtime.RouteSpecs
import inego.zungjunggame.ui.ComponentAction
import inego.zungjunggame.ui.stack.Route

/**
 * Registers the [RouteIds.NEURAL_LOAD] overlay with the runtime registry.
 *
 * The route is announced, not opened by the player: the app-level gate pushes it
 * while a live local game's selected policies are still arriving and removes it
 * once they can answer.
 */
object NeuralLoadFeature {
    fun register(
        registry: FeatureRegistry,
        progress: () -> NnLoadSummary = { NnLoadSummary.Ready },
    ) {
        val route = Route.Overlay(RouteIds.NEURAL_LOAD)
        registry.register(
            routeKey = route.key,
            factory = { registered ->
                NeuralLoadComponent(registered, progress = progress)
            },
            spec = RouteSpecs.specFor(route),
            actions = NeuralLoadActions,
        )
    }
}

/**
 * The card has no controls and no outside press. Back is consumed rather than
 * falling through to the board underneath — the game it covers is not open
 * yet, so there is no game menu to raise.
 */
object NeuralLoadActions : RouteActions {
    override fun toIntent(route: Route, action: ComponentAction): Intent? = null

    override fun back(route: Route): Intent = Intent.BackConsumed
}
