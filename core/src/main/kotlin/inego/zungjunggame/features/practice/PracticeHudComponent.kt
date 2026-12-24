package inego.zungjunggame.features.practice

import com.badlogic.gdx.utils.TimeUtils
import inego.zungjunggame.persist.UiPreferences
import inego.zungjunggame.practice.HappyPathState
import inego.zungjunggame.state.StateSlot
import inego.zungjunggame.ui.Canvas
import inego.zungjunggame.ui.Component
import inego.zungjunggame.ui.ComponentAction
import inego.zungjunggame.ui.ComponentId
import inego.zungjunggame.ui.Frame
import inego.zungjunggame.ui.GestureBridge
import inego.zungjunggame.ui.Layout
import inego.zungjunggame.ui.stack.Route

/**
 * The practice HUD as a stack overlay component: the overlay is
 * controlled (its snapshot arrives from the practice host each frame, and
 * its parked offset comes from `ui.prefs`), only its own control rects are
 * gesture regions, and a press or park release resolves through the bridge
 * to a feature action.
 */
class PracticeHudComponent(
    route: Route,
    private val preferences: StateSlot<UiPreferences>,
    private val overlay: PracticeHudOverlay = PracticeHudOverlay(),
    private val hudState: () -> PracticeHudUiState? = { null },
    private val actions: (PracticeHudVerdict) -> ComponentAction? = PracticeHudActions::actionFor,
) : GestureBridge<PracticeHudVerdict>(
    surface = { overlay },
    actionFor = { verdict -> actions(verdict) },
),
    Component {
    override val id: ComponentId = ComponentId(route.key.value)

    override fun layout(frame: Frame): Layout {
        // The park is the model's, but a live drag owns it until release, so
        // the stored place is handed in only while no gesture is in flight.
        if (!overlay.dragging) {
            val parked = preferences.requireValue()
            overlay.restorePark(parked.practiceHudParkX, parked.practiceHudParkY)
        }
        val geometry = overlay.measureGeometry()
        return Layout(
            panel = geometry.gestureRects.firstOrNull(),
            gestureRegions = geometry.gestureRects,
            scrollable = false,
        )
    }

    override fun draw(frame: Frame, canvas: Canvas) {
        val c = frame.constraints
        val state = hudState()
        // The Searching strip pulses, so the frame must keep presenting
        // while a recovery rollout is in flight.
        if (state?.happyPath == HappyPathState.Searching) frame.keepPainting()
        overlay.render(
            batch = canvas.batch,
            screenW = c.worldWidth,
            screenH = c.worldHeight,
            state = state,
            pointerWorldX = c.pointerX,
            pointerWorldY = c.pointerY,
            nowMs = TimeUtils.millis(),
        )
    }
}
