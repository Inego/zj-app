package inego.zungjunggame.features.practice

import inego.zungjunggame.ui.TextFieldHost
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.render.ui.overlayCommandPressed
import inego.zungjunggame.render.ui.overlayShiftPressed
import com.badlogic.gdx.graphics.Camera
import com.badlogic.gdx.graphics.OrthographicCamera
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.features.score.patternCellKey
import inego.zungjunggame.practice.PracticeCompatibility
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
    private val parent: StatePort<PracticeSetupState>? = null,
    private val state: StatePort<PracticeSetupState> = StatePort { null },
) : GestureBridge<Float?>(
    surface = { overlay },
    actionFor = { offset -> offset?.let { scrollWrite(state, fallback, it) } },
    consumeFor = { it != null },
    scrollActionFor = { scrollWrite(state, fallback, it) },
), Component, TextFieldHost {
    override val textFieldFocused get() = overlay.name.focused
    override fun onKeyDown(keycode: Int, frame: Frame) =
        overlay.name.keyDown(keycode, overlayCommandPressed(), overlayShiftPressed())
    override fun onKeyTyped(character: Char) = overlay.name.keyTyped(character, overlayCommandPressed())

    override val id = ComponentId(route.key.value)
    private lateinit var plan: PracticeSetupPlan

    override fun motion(frame: Frame) {
        val draft = state.read()
        if (draft?.page == PracticePage.Rename && overlay.name.focused) {
            frame.keepPainting()
            if (draft.nameDraft != overlay.name.text)
                frame.emit(RouteUiActions.write(PracticeSetupCodec, draft.copy(nameDraft = overlay.name.text)))
        }
        if (generation().generating) {
            overlay.progressBar.advance(frame.constraints.deltaSec)
            frame.keepPainting()
        }
        val before = overlay.scrollOffset()
        val after = overlay.advance(frame.constraints.deltaSec)
        if (after != before) frame.emit(scrollWrite(state, fallback, after))
    }

    override fun layout(frame: Frame): Layout {
        val draft = state.read() ?: fallback()
        val status = generation()
        val actions = mutableMapOf<String, ComponentAction>()
        val goals = draft.active
        val availability = PracticeCompatibility.Availability(goals)
        var conflict: String? = null
        val blocked = mutableSetOf<String>()
        fun edit(key: String, next: PracticeSetupState) {
            if (status.generating) blocked.add(key)
            else actions[key] = RouteUiActions.write(PracticeSetupCodec, next)
        }
        fun change(g: PracticeGoals) = if (draft.page == PracticePage.Pick)
            draft.copy(pick = g, blocked = null) else draft.copy(goals = g, blocked = null)
        if (draft.picker) for (id in PatternCatalog.ALL) {
            val counts = if (id == PatternIds.VALUE_HONOR_SETS) 1..4 else 1..1
            for (count in counts) {
                val key = patternCellKey(id, count)
                val next = PatternCatalog.toggle(goals, id, count)
                if (goals.count(id) != count && !availability.allowsToggle(next)) {
                    blocked.add(key)
                    if (draft.blocked == key) conflict = PatternCatalog.CONFLICT
                    edit(key, draft.copy(blocked = key))
                } else {
                    edit(key, change(next))
                }
            }
        }
        if (draft.active.patterns.isEmpty()) blocked.add("clear")
        else edit("clear", change(PracticeGoals()))
        PracticeDifficultyChoice.entries.forEach {
            edit(it.name, draft.copy(difficulty = it))
        }
        edit("chicken", draft.copy(allowChickenHands = !draft.allowChickenHands))
        edit("fast", draft.copy(fastBots = !draft.fastBots))
        fun openPicker(key: String, index: Int = -1, duplicate: Boolean = false) {
            if (status.generating) blocked.add(key)
            else actions[key] = ComponentAction(PracticeSetupActions.PICK,
                mapOf("index" to index, "duplicate" to duplicate))
        }
        val rows = mutableListOf<SetupRow>()
        fun label(key: String) = L10n.get("practice.$key")
        fun row(vararg controls: Pair<String, String>, combo: PracticeGoals? = null) {
            combo?.patterns?.forEach { id ->
                if (status.generating) blocked.add(id) else actions[id] = ComponentAction(id)
            }
            rows += SetupRow(controls.toList(), combo)
        }
        fun line(text: String) = row("" to text)
        var metadata: String? = null
        var primary = "start"
        var side: String? = null
        with(draft) {
            val home = go(PracticePage.Home).copy(working = ComboList("", emptyList()), editing = -1)
            val items = working.combos
            val defaultName = generateSequence(1) { it + 1 }.map { label("myList") + " " + it }
                .first { candidate -> lists.none { it.name == candidate } }
            fun editor(list: ComboList, index: Int = editing) = go(PracticePage.Edit).copy(working = list, editing = index)
            fun replace(index: Int, list: ComboList) = lists.mapIndexed { i, old -> if (i == index) list else old }
            fun summary(list: ComboList, name: String? = list.name): String {
                val scores = list.combos.map { it.targetPoints }
                if (scores.isEmpty()) return name.orEmpty()
                val range = listOf(scores.min(), scores.max()).distinct().joinToString("–")
                return listOfNotNull(name, "${scores.size} ${label("combos")}", "$range ${label("pts")}").joinToString("  ·  ")
            }
            val preset = ComboList(label("everyday"), everyday)
            when (page) {
                PracticePage.Home -> {
                    edit("single", home.copy(mixed = false))
                    edit("mixed", home.copy(mixed = true))
                    if (!status.generating && status.unavailableReason == null && (mixed || availability.canStart))
                        actions["start"] = ComponentAction(PracticeSetupActions.START)
                    if (!mixed) {
                        if (goals.patterns.isEmpty()) {
                            row("choose" to label("choosePatterns"))
                        } else {
                            row("choose" to label("edit"), "clear" to L10n.get("sheet.clear"), combo = goals)
                        }
                        openPicker("choose")
                    } else {
                        line(label("chooseList"))
                        fun option(index: Int, list: ComboList, action: String, caption: String) {
                            val key = "list$index"
                            val detail = summary(list, name = null) +
                                if (index == -1) "  ·  " + label("recommended") else ""
                            rows += SetupRow(listOf(key to list.name, action to label(caption)), null, radioDetail = detail)
                            edit(key, copy(selected = index))
                        }
                        option(-1, preset, "view", "view")
                        edit("view", go(PracticePage.View))
                        lists.forEachIndexed { i, list ->
                            option(i, list, "edit$i", "edit")
                            edit("edit$i", editor(list, i))
                        }
                        rows += SetupRow(listOf("create" to label("create")), null, compact = true)
                        edit("create", editor(ComboList(defaultName, emptyList()), -1))
                        line(label(if (targets.size == 1) "visible" else "hidden"))
                    }
                }
                PracticePage.View, PracticePage.Edit -> {
                    val view = page == PracticePage.View
                    if (view) {
                        metadata = summary(preset, name = null)
                        primary = "use"
                        edit("start", home.copy(selected = -1))
                        side = "copy"
                        edit("side", editor(preset.copy(name = defaultName), -1))
                    } else {
                        row("rename" to summary(working), "rename" to label("rename"))
                        edit("rename", go(PracticePage.Rename).copy(nameDraft = working.name))
                        primary = "save"
                        if (items.isNotEmpty()) edit("start", home.copy(mixed = true,
                            lists = if (editing < 0) lists + working else replace(editing, working),
                            selected = if (editing < 0) lists.size else editing))
                        if (editing >= 0) {
                            side = "delete"
                            edit("side", go(PracticePage.Delete))
                        }
                    }
                    (if (view) everyday else items).forEachIndexed { i, combo ->
                        if (view) row(combo = combo) else {
                            row("row$i" to label("edit"), "dup$i" to label("duplicate"),
                                "remove$i" to label("remove"), combo = combo)
                            openPicker("row$i", i)
                            openPicker("dup$i", i, duplicate = true)
                            edit("remove$i", copy(working = working.copy(combos = items.filterIndexed { j, _ -> j != i })))
                        }
                    }
                    if (!view) {
                        row("add" to label("add"))
                        openPicker("add")
                        if (availability.canStart && goals !in items) {
                            row("collect" to L10n.format("practice.saveSingle", label("single")))
                            edit("collect", editor(working.copy(combos = items + goals)))
                        }
                    }
                }
                PracticePage.Pick -> {
                    val source = parent?.read()
                    val inList = source?.page == PracticePage.Edit
                    primary = if (inList && row < 0) "add" else "apply"
                    val duplicate = inList && source.working.combos.indexOf(pick).let { it >= 0 && it != row }
                    if (duplicate) conflict = label("exists")
                    if (availability.canStart && !duplicate) actions["start"] = ComponentAction(PracticeSetupActions.APPLY)
                }
                PracticePage.Rename -> {
                    primary = "apply"
                    if (nameDraft.isNotBlank()) edit("start", editor(working.copy(name = nameDraft.trim())))
                }
                PracticePage.Delete -> {
                    line(label("confirm") + " " + working.name + "?")
                    primary = "delete"
                    edit("start", home.copy(lists = lists.filterIndexed { j, _ -> j != editing },
                        selected = when {
                            selected == editing -> -1
                            selected > editing -> selected - 1
                            else -> selected
                        }))
                }
            }
        }
        if ("start" !in actions) blocked.add("start")
        actions["close"] = ComponentAction(PracticeSetupActions.CANCEL)
        actions["cancel"] = actions.getValue("close")
        plan = overlay.measure(frame, draft, blocked, status.generating,
            status.error ?: status.unavailableReason ?: conflict, status.progress, rows, primary, side, metadata)
        return plan.hits(actions)
    }

    override fun draw(frame: Frame, canvas: Canvas) {
        overlay.draw(frame, canvas, camera(), plan)
    }
}

private fun scrollWrite(state: StatePort<PracticeSetupState>, fallback: () -> PracticeSetupState, offset: Float) =
    RouteUiActions.write(PracticeSetupCodec, (state.read() ?: fallback()).copy(scroll = offset))
