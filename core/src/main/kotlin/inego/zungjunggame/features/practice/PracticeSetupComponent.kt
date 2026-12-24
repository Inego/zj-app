package inego.zungjunggame.features.practice

import com.badlogic.gdx.graphics.Camera
import com.badlogic.gdx.graphics.OrthographicCamera
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.features.score.patternCellKey
import inego.zungjunggame.practice.ComboValidation
import inego.zungjunggame.practice.PatternCatalog
import inego.zungjunggame.practice.PracticeGoals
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
) : GestureBridge<Float?>(
    surface = { overlay },
    actionFor = { offset -> offset?.let { scrollWrite(state, fallback, it) } },
    consumeFor = { it != null },
    scrollActionFor = { scrollWrite(state, fallback, it) },
), Component {
    override val id = ComponentId(route.key.value)
    private lateinit var plan: PracticeSetupPlan

    override fun motion(frame: Frame) {
        if (generation().generating) frame.keepPainting()
        val before = overlay.scrollOffset()
        val after = overlay.advance(frame.constraints.deltaSec)
        if (after != before) frame.emit(scrollWrite(state, fallback, after))
    }

    override fun layout(frame: Frame): Layout {
        val draft = state.read() ?: fallback()
        val status = generation()
        val actions = mutableMapOf<String, ComponentAction>()
        val goals = draft.goals
        var conflict: String? = null
        val blocked = mutableSetOf<String>()
        fun edit(key: String, next: PracticeSetupState) {
            if (status.generating) blocked.add(key)
            else actions[key] = RouteUiActions.write(PracticeSetupCodec, next)
        }
        for (id in PatternCatalog.ALL) {
            val counts = if (id == PatternIds.VALUE_HONOR_SETS) 1..4 else 1..1
            for (count in counts) {
                val key = patternCellKey(id, count)
                val next = PatternCatalog.toggle(goals, id, count)
                val validation = PatternCatalog.validateCombo(next)
                if (goals.count(id) != count && validation is ComboValidation.Invalid) {
                    blocked.add(key)
                    if (draft.blocked == key) conflict = validation.reason
                    edit(key, draft.copy(blocked = key))
                } else {
                    edit(key, draft.copy(goals = next, blocked = null))
                }
            }
        }
        if (goals.patterns.isEmpty()) blocked.add("clear")
        else edit("clear", draft.copy(goals = PracticeGoals(), blocked = null))
        PracticeDifficultyChoice.entries.forEach {
            edit(it.name, draft.copy(difficulty = it))
        }
        edit("chicken", draft.copy(allowChickenHands = !draft.allowChickenHands))
        edit("fast", draft.copy(fastBots = !draft.fastBots))
        if (!status.generating && status.unavailableReason == null &&
            PatternCatalog.validateCombo(goals) is ComboValidation.Valid
        ) actions["start"] = ComponentAction(PracticeSetupActions.START)
        else blocked.add("start")
        actions["close"] = ComponentAction(PracticeSetupActions.CANCEL)
        actions["cancel"] = ComponentAction(PracticeSetupActions.CANCEL)
        plan = overlay.measure(frame, draft, blocked, status.generating,
            status.error ?: status.unavailableReason ?: conflict, status.progress)
        return plan.hits(actions)
    }

    override fun draw(frame: Frame, canvas: Canvas) {
        overlay.draw(frame, canvas, camera(), plan)
    }
}

private fun scrollWrite(state: StatePort<PracticeSetupState>, fallback: () -> PracticeSetupState, offset: Float) =
    RouteUiActions.write(PracticeSetupCodec, (state.read() ?: fallback()).copy(scroll = offset))
