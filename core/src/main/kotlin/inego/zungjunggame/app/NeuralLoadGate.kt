package inego.zungjunggame.app

import inego.zungjunggame.engine.LocalModelId
import inego.zungjunggame.engine.neuralModels
import inego.zungjunggame.engines.nn.NnLoad
import inego.zungjunggame.engines.nn.NnLoadSummary
import inego.zungjunggame.runtime.RouteIds
import inego.zungjunggame.session.GameSession
import inego.zungjunggame.ui.stack.Route
import inego.zungjunggame.ui.stack.Router

/**
 * Keeps a game that needs a bundled policy off the screen until that policy can
 * answer.
 *
 * The New Game card gates its own Start, because the player is looking at the
 * download line while it finishes. A game that comes back another way — the
 * cold-start restore, or a parked save adopted from the local menu — never
 * showed that card, so without this the board would open and the first bot
 * decision or HINT press would stall on the fetch. This gate is the same rule
 * for those entries: while the live local game's selected models are still
 * arriving, [RouteIds.NEURAL_LOAD] covers the board, owns input, and blocks
 * automation; readiness takes it down.
 *
 * It lives in the composition root because only the root knows both the live
 * local session and the route stack. It is **declarative**: [sync] compares the
 * live requirement with what is on the stack, so a call from boot and a call
 * per frame reach the same answer, and a model that cannot start falls back to
 * Strong rather than trapping the player behind the card.
 */
class NeuralLoadGate(
    private val router: () -> Router?,
    private val boardRoute: Route,
    private val session: () -> GameSession,
    private val load: (LocalModelId) -> NnLoad,
    private val warm: (LocalModelId) -> Unit,
) {
    private val route = Route.Overlay(RouteIds.NEURAL_LOAD)

    /** The models the live local game needs; none while no game is active. */
    private fun requiredModels(): List<LocalModelId> {
        val live = session()
        return if (live.active) live.gameConfig.neuralModels else emptyList()
    }

    /** The progress reading the loading card paints. */
    fun progress(): NnLoadSummary = NnLoadSummary.of(requiredModels().map(load))

    /**
     * True when the local board is the context under the chrome. The local menu
     * is the same session kind, so membership alone would also cover a parked
     * game; this asks for the board itself.
     */
    private fun boardIsOpen(router: Router): Boolean =
        router.stack.entries.asReversed()
            .firstOrNull { it.spec.contextKind != null }
            ?.route?.key == boardRoute.key

    /**
     * Raise or lower the card to match the live game. Called once after the boot
     * replay and once per frame; idempotent in either direction.
     */
    fun sync() {
        val router = router() ?: return
        val required = requiredModels()
        if (required.isEmpty() || !boardIsOpen(router)) {
            if (router.isOpen(route.key)) router.removeExact(route.key)
            return
        }
        // Opening a runtime is what fetches it. The provider is keyed by the
        // runtime cache, so this is a map lookup once the worker is running.
        required.forEach(warm)
        if (required.any { load(it).busy }) {
            if (!router.isOpen(route.key)) router.push(route)
        } else if (router.isOpen(route.key)) {
            // Exact, not `remove`: a card that appeared over the loading screen
            // (an account prompt answered asynchronously) is not ours to close.
            router.removeExact(route.key)
        }
    }
}
