package inego.zungjunggame.features.score

import com.badlogic.gdx.graphics.Camera
import inego.zungjunggame.engine.PatternValues
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.input.Intent
import inego.zungjunggame.runtime.*
import inego.zungjunggame.ui.*
import inego.zungjunggame.ui.stack.Route

object PatternScores : RouteActions {
    private val route = Route.Modal(RouteIds.PATTERN_SCORES)

    fun register(registry: FeatureRegistry, camera: () -> Camera, state: RouteUiState) {
        registry.register(
            routeKey = route.key,
            factory = { PatternScoresComponent(it, camera, state.port(it.key, RouteScrollCodec)) },
            spec = RouteSpecs.specFor(route),
            actions = this,
        )
    }

    override fun toIntent(route: Route, action: ComponentAction): Intent? = when (action.id) {
        "close" -> Intent.Back
        in PatternValues.BASE_POINTS -> Intent.OpenReference(action.id)
        else -> null
    }

    override fun back(route: Route) = Intent.PopRoute(route.key)
    override fun outside() = Intent.Back
}

private class PatternScoresComponent(
    route: Route,
    private val camera: () -> Camera,
    private val state: StatePort<Float>,
    private val sheet: PatternSheet = PatternSheet(),
) : GestureBridge<Float?>(
    surface = { sheet },
    actionFor = { it?.let(RouteUiActions::scroll) },
    consumeFor = { it != null },
    scrollActionFor = RouteUiActions::scroll,
), Component {
    override val id = ComponentId(route.key.value)
    private lateinit var plan: SheetPlan

    override fun motion(frame: Frame) {
        val before = sheet.scrollOffset()
        val after = sheet.advance(frame.constraints.deltaSec)
        if (before != after) frame.emit(RouteUiActions.scroll(after))
    }

    override fun layout(frame: Frame): Layout {
        val ids = PatternValues.BASE_POINTS.keys
        plan = PatternSheetLayout(frame, ids, SheetHeader.Title(L10n.get("sheet.title"))).place(state.read() ?: 0f)
        return plan.hits((ids + "close").associateWith { ComponentAction(it) })
    }

    override fun draw(frame: Frame, canvas: Canvas) {
        sheet.draw(frame, canvas, camera(), plan)
    }
}
