package inego.zungjunggame.features.neural

import inego.zungjunggame.engines.nn.NnLoadSummary
import inego.zungjunggame.ui.Canvas
import inego.zungjunggame.ui.Component
import inego.zungjunggame.ui.ComponentId
import inego.zungjunggame.ui.Frame
import inego.zungjunggame.ui.Layout
import inego.zungjunggame.ui.stack.Route

/**
 * The loading card as a stack component.
 *
 * It publishes no controls and claims no gestures: the app-level gate owns the
 * route's membership and takes it down when the policies are ready (see
 * `NeuralLoadGate`). While a policy is still busy the component asks for the
 * next present, so the progress reading moves without any input.
 */
class NeuralLoadComponent(
    route: Route,
    private val overlay: NeuralLoadOverlay = NeuralLoadOverlay(),
    private val progress: () -> NnLoadSummary = { NnLoadSummary.Ready },
) : Component {
    override val id: ComponentId = ComponentId(route.key.value)

    override fun motion(frame: Frame) {
        if (progress().busy) frame.keepPainting()
    }

    override fun layout(frame: Frame): Layout = Layout()

    override fun draw(frame: Frame, canvas: Canvas) {
        val c = frame.constraints
        overlay.render(
            batch = canvas.batch,
            screenW = c.worldWidth,
            screenH = c.worldHeight,
            progress = progress(),
        )
    }
}
