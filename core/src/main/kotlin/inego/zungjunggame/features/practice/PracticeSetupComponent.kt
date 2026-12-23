package inego.zungjunggame.features.practice

import com.badlogic.gdx.graphics.Camera
import com.badlogic.gdx.graphics.OrthographicCamera
import inego.zungjunggame.ui.Canvas
import inego.zungjunggame.ui.Component
import inego.zungjunggame.ui.ComponentAction
import inego.zungjunggame.ui.ComponentId
import inego.zungjunggame.ui.Frame
import inego.zungjunggame.ui.GestureBridge
import inego.zungjunggame.ui.Layout
import inego.zungjunggame.ui.RouteUiActions
import inego.zungjunggame.ui.StatePort
import inego.zungjunggame.ui.stack.Route

/**
 * Pattern Practice setup as a stack component, structured like the New
 * Game setup: the overlay is controlled, the draft lives in the route's
 * UI state, and while a generation is in flight the card keeps painting
 * so the worker's completion lands without another input.
 */
class PracticeSetupComponent(
    route: Route,
    private val overlay: PracticeSetupOverlay = PracticeSetupOverlay(),
    private val fallback: () -> PracticeSetupState = { PracticeSetupState() },
    private val generation: () -> PracticeGenerationUiState = { PracticeGenerationUiState() },
    private val camera: () -> Camera = { OrthographicCamera() },
    private val state: StatePort<PracticeSetupState> = StatePort { null },
) : GestureBridge<PracticeSetupVerdict>(
    surface = { overlay },
    actionFor = { verdict -> cardActionFor(state, fallback, verdict) },
    scrollActionFor = { offset -> cardWrite(state, fallback, draft = null, scroll = offset) },
),
    Component {
    override val id: ComponentId = ComponentId(route.key.value)

    override fun motion(frame: Frame) {
        if (generation().generating) frame.keepPainting()
        // Coast the catalog's wheel ease / fling through the same channel
        // every other scrolling card uses; the body decides when the
        // owner's offset moves, this component only emits the result.
        val before = overlay.scrollOffset()
        val after = overlay.advance(frame.constraints.deltaSec)
        if (after == before) return
        if (after == state.read()?.scroll) return
        cardWrite(state, fallback, draft = null, scroll = after)?.let(frame.emit)
    }

    override fun layout(frame: Frame): Layout {
        val geometry = overlay.measureGeometry()
        return Layout(
            panel = geometry.panel,
            gestureRegions = listOfNotNull(geometry.panel),
            scrollable = true,
        )
    }

    override fun draw(frame: Frame, canvas: Canvas) {
        val c = frame.constraints
        overlay.render(
            batch = canvas.batch,
            camera = camera(),
            screenW = c.worldWidth,
            screenH = c.worldHeight,
            scrollYIn = state.read()?.scroll ?: 0f,
            draft = state.read() ?: fallback(),
            generation = generation(),
            pointerWorldX = c.pointerX,
            pointerWorldY = c.pointerY,
        )
    }
}

private fun cardActionFor(
    state: StatePort<PracticeSetupState>,
    fallback: () -> PracticeSetupState,
    verdict: PracticeSetupVerdict,
): ComponentAction? = when {
    verdict.draft != null -> cardWrite(state, fallback, draft = verdict.draft, scroll = null)
    verdict.dragScrollOffset != null ->
        cardWrite(state, fallback, draft = null, scroll = verdict.dragScrollOffset)
    verdict.settledScrollOffset != null ->
        cardWrite(state, fallback, draft = null, scroll = verdict.settledScrollOffset)
    else -> PracticeSetupActions.actionFor(verdict)
}

private fun cardWrite(
    state: StatePort<PracticeSetupState>,
    fallback: () -> PracticeSetupState,
    draft: PracticeSetupState?,
    scroll: Float?,
): ComponentAction? {
    val stored = state.read()
    val next = PracticeSetupState(
        patterns = draft?.patterns ?: stored?.patterns ?: fallback().patterns,
        difficulty = draft?.difficulty ?: stored?.difficulty ?: fallback().difficulty,
        scroll = scroll ?: stored?.scroll ?: 0f,
        fastBots = draft?.fastBots ?: stored?.fastBots ?: fallback().fastBots,
    )
    if (next == stored) return null
    return RouteUiActions.write(PracticeSetupCodec, next)
}
