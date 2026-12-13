package inego.zungjunggame.render.hint

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.engine.*
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.table.TableLayout
import inego.zungjunggame.render.tiles.TileDrawer
import inego.zungjunggame.render.ui.AppPalette
import inego.zungjunggame.render.ui.HandsTableText
import inego.zungjunggame.render.ui.UiChip
import inego.zungjunggame.render.ui.ParkDrag
import inego.zungjunggame.render.ui.ParkGeometry
import inego.zungjunggame.render.ui.ParkRelease
import inego.zungjunggame.render.ui.ParkableChrome
import inego.zungjunggame.ui.Rect
import kotlin.math.roundToInt

/** One contiguous group of faces followed by optional text. */
data class StudyFaces(val tiles: List<Int>, val after: String = "")

/** The same measured rows drive taps and painting, including reference links. */
data class StudyCell(
    val rect: Rect,
    val label: String,
    val action: StudyAction = StudyAction.None,
    val active: Boolean = false,
    val pageId: String? = null,
    val tiles: List<Int> = emptyList(),
    val tileCounts: List<Int> = emptyList(),
    val faces: List<StudyFaces> = emptyList(),
    val ink: Color = AppPalette.ink,
)

/** Per-board position shared by the toolbar and all expanded study rows. */
class StudyPanel : ParkableChrome {
    private val park = ParkDrag()
    private var visible = emptyList<StudyCell>()
    override val parkChromeLabel = "study-panel"

    fun clear() {
        visible = emptyList()
        park.cancel()
    }

    fun layout(
        hints: TableHintState, table: TableLayout, hover: Choice?, painting: Boolean = false,
    ): List<StudyCell> {
        val cells = StudyOverlay.layout(hints, table, hover)
        if (cells.isEmpty()) {
            if (painting) clear()
            return cells
        }
        val left = cells.minOf { it.rect.left }
        val bottom = cells.minOf { it.rect.bottom }
        val width = cells.maxOf { it.rect.right } - left
        val height = cells.maxOf { it.rect.top } - bottom
        val placed = ParkGeometry.place(left, bottom, width, height, park.parkX, park.parkY, table.parkBounds)
        val shifted = if (placed.parkX == 0f && placed.parkY == 0f) cells else cells.map { cell ->
            val r = cell.rect
            cell.copy(rect = r.copy(left = r.left + placed.parkX, bottom = r.bottom + placed.parkY))
        }
        if (painting) {
            visible = shifted
            park.setGeometry(left, bottom, width, height, table.parkBounds)
            park.setPark(placed.parkX, placed.parkY)
        }
        return shifted
    }

    fun blocksHover(x: Float, y: Float) = park.active || hitsParkChrome(x, y)

    override fun hitsParkChrome(worldX: Float, worldY: Float) =
        visible.any { it.rect.contains(worldX, worldY) }

    override fun onParkPointerDown(worldX: Float, worldY: Float): Boolean {
        if (!hitsParkChrome(worldX, worldY)) return false
        park.begin(worldX, worldY)
        return true
    }

    override fun onParkPointerDrag(worldX: Float, worldY: Float) = park.drag(worldX, worldY)

    override fun onParkPointerUp(worldX: Float, worldY: Float) =
        if (park.release().moved) ParkRelease.Consumed else ParkRelease.Tap

    override fun cancelPark() = park.cancel()
}

object StudyOverlay {
    private val sides = listOf("Right", "Opposite", "Left")
    private fun heading(label: String, c: Choice, coach: NeuralCoachDetails?): Row {
        val action = when (c.kind) {
            ChoiceKind.PromoteKong -> "Add kong"
            ChoiceKind.ConcealedKong -> "Concealed kong"
            else -> c.kind.name
        }
        val text = "$label · $action"
        val tiles = when (c.kind) {
            ChoiceKind.Hu, ChoiceKind.Pass -> return Row(text)
            ChoiceKind.Chow -> List(3) { c.chowFirstTile() + it }
            ChoiceKind.Pung -> List(3) { c.tile() }
            ChoiceKind.Kong, ChoiceKind.PromoteKong, ChoiceKind.ConcealedKong -> List(4) { c.tile() }
            else -> listOf(c.tile())
        }
        val tier = if (c.kind == ChoiceKind.Discard) coach?.danger?.get(c.tile()) else null
        return Row(text, faces = listOf(StudyFaces(tiles, tier?.let { "· $it" }.orEmpty())))
    }

    private data class Row(
        val text: String,
        val link: String? = null,
        val tiles: List<Int> = emptyList(),
        val tileCounts: List<Int> = emptyList(),
        val faces: List<StudyFaces> = emptyList(),
        val ink: Color = AppPalette.ink,
    )

    private fun steps(n: Int) = if (n == 1) "1 step" else "$n steps"

    private fun readiness(p: StudyPreview) = when (p.shanten) {
        -1 -> "Complete shape"
        0 -> if (p.improving.isEmpty()) "Ready shape" else "Ready"
        else -> "${steps(p.shanten)} from ready"
    }

    private fun comparison(pin: StudyPreview, preview: StudyPreview): String {
        val distance = pin.shanten - preview.shanten
        val tiles = preview.unseen - pin.unseen
        val progress = when {
            distance > 0 -> "${steps(distance)} closer"
            distance < 0 -> "${steps(-distance)} farther"
            else -> "Same distance"
        }
        val availability = when (tiles) {
            0 -> "Same unseen count"
            1 -> "1 more unseen tile"
            -1 -> "1 fewer unseen tile"
            else -> if (tiles > 0) "$tiles more unseen tiles" else "${-tiles} fewer unseen tiles"
        }
        return "Right vs left · $progress · $availability"
    }

    private fun rows(c: Choice, p: StudyPreview, other: StudyPreview?, coach: NeuralCoachDetails?) = buildList {
        fun patterns(parts: List<HandScoreComponent>, prefix: String = "") {
            for (part in parts) add(Row("$prefix${HandsTableText.componentName(part)} +${part.points}", part.id))
        }
        if (p.win != null) {
            add(Row("Hu · ${p.win.totalScore} hand points"))
            patterns(p.win.components)
        } else {
            p.followUp?.let { add(Row("Then discard", faces = listOf(StudyFaces(listOf(it), "· closest to ready, then most unseen")))) }
            if (c.kind in listOf(ChoiceKind.Kong, ChoiceKind.ConcealedKong, ChoiceKind.PromoteKong))
                add(Row("Before replacement draw"))
            val wall = coach?.wall?.let { probabilities ->
                val n = p.improving.entries.sumOf { (t, count) -> count * probabilities[t] }
                " · est. wall ${(n * 10).roundToInt() / 10.0}"
            }.orEmpty()
            add(Row("${readiness(p)} · ${p.unseen} unseen$wall"))
            for (group in p.improving.entries.chunked(6)) {
                add(Row("Improves", tiles = group.map { it.key }, tileCounts = group.map { it.value }))
            }
            if (p.shanten == 0 && p.improving.isEmpty()) add(Row("No unseen scoring waits"))
            for (w in p.waits) {
                val detail = when {
                    w.score == 0 -> "4+1 shape only · below 5 pts"
                    w.claimScore == w.score -> "${w.score} hand pts"
                    w.claimScore == 0 -> "self-draw only · ${w.score} pts"
                    else -> "claim ${w.claimScore} / draw ${w.score} pts"
                }
                add(Row("Wait", faces = listOf(StudyFaces(listOf(w.tileType), "×${w.unseen} · $detail")),
                    ink = if (w.score == 0) AppPalette.warning else AppPalette.ink))
                val split = w.claimScore != w.score && w.claimScore > 0
                if (split) patterns(w.claimComponents, "Claim · ")
                patterns(w.components, if (split) "Draw · " else "")
            }
        }
        if (other != null) for (part in other.patterns) {
            val kept = p.patterns.any { it.id == part.id }
            add(Row((if (kept) "Kept · " else "Lost · ") + HandsTableText.componentName(part), part.id))
        }
    }

    private fun threats(study: StudyState, coach: NeuralCoachDetails?, pick: Choice?) = buildList {
        if (coach == null || coach.danger.isEmpty()) {
            add(Row("No discard estimates available for this decision"))
        }
        coach?.readiness?.let { order ->
            add(Row("Relative readiness · " + order.joinToString(" > ") { sides[it] }, ink = AppPalette.inkMuted))
        }
        val t = pick?.takeIf { it.kind == ChoiceKind.Discard }?.tile()
        if (t != null && coach?.severe?.contains(t) == true)
            add(Row("Higher potential cost", ink = AppPalette.warningInk))
        coach?.suspected?.forEachIndexed { i, ids ->
            if (ids.isNotEmpty()) add(Row(sides[i] + " · possible " + ids.joinToString(" / ") { HandsTableText.patternName(it) }))
        }
        val order = coach?.wants?.get(t)
        if (order == null) {
            if (coach?.wants?.isNotEmpty() == true) add(Row("Hover or hold a discard to rank seats"))
        } else {
            add(Row("Who wants", faces = listOf(StudyFaces(listOf(requireNotNull(t)), "? · relative ranking"))))
            for ((rank, i) in order.withIndex()) {
                val seat = study.seats[i]
                val river = seat.discards.takeLast(4)
                val faces = buildList {
                    for (meld in seat.melds) add(StudyFaces(meld))
                    add(StudyFaces(emptyList(), "· recent discards" + if (river.isEmpty()) " none" else ""))
                    if (river.isNotEmpty()) add(StudyFaces(river))
                }
                val melds = if (seat.melds.isEmpty()) "melds none" else "melds"
                add(Row("${rank + 1}. ${sides[i]} · $melds", faces = faces))
            }
        }
        add(Row("Safe means very low immediate risk, never a guarantee.", ink = AppPalette.inkMuted))
    }

    private fun patternRows(s: StudyState, candidate: Choice?, empty: Boolean, exact: Boolean) = buildList<Row> {
        val selected = s.focus
        if (empty) add(Row("No scoring combinations available yet"))
        else if (selected == null) add(Row(if (exact) "Choose a combination to see winning tiles" else
            "Ranked among wins · choose a prospect to see supporting tiles"))
        else if (selected.ids.isEmpty()) add(Row("Other combinations have varying point totals"))
        else {
            val ids = selected.ids
            for (move in candidate?.let { listOf(it) } ?: s.previews.keys) {
                val preview = s.previews[move] ?: continue
                val title = heading("", move, null)
                val start = size
                fun show(wait: ScoredWait, line: StudyPreview.Line?) {
                    val draw = wait.components.combo(wait.score) == selected
                    val claim = wait.claimComponents.combo(wait.claimScore) == selected
                    if (!draw && !claim) return
                    val how = when {
                        !claim -> "draw only"
                        !draw -> "claim only"
                        else -> "win"
                    }
                    val steps = buildList {
                        addAll(title.faces)
                        preview.followUp?.let { add(StudyFaces(emptyList(), "discard")); add(StudyFaces(listOf(it))) }
                        if (line != null) {
                            add(StudyFaces(emptyList(), "draw"))
                            add(StudyFaces(listOf(line.draw), "×${line.drawUnseen} · discard"))
                            add(StudyFaces(listOf(line.discard)))
                        }
                        add(StudyFaces(emptyList(), how))
                        add(StudyFaces(listOf(wait.tileType), "×${wait.unseen} unseen"))
                    }
                    add(Row(title.text.trimStart(' ', '·'), faces = steps))
                }
                preview.waits.forEach { show(it, null) }
                preview.lines.forEach { show(it.wait, it) }
                if (size > start) continue
                val open = move.kind in listOf(ChoiceKind.Chow, ChoiceKind.Pung, ChoiceKind.Kong, ChoiceKind.PromoteKong)
                val note = when {
                    preview.win != null -> if (preview.win.components.combo(preview.win.totalScore) == selected)
                        "Scores now" else "Absent"
                    open && ids.any { it in listOf(PatternIds.CONCEALED_HAND, PatternIds.SEVEN_PAIRS,
                        PatternIds.NINE_GATES, PatternIds.THIRTEEN_TERMINALS) } -> "Breaks combination"
                    move.kind == ChoiceKind.Chow && PatternIds.ALL_TRIPLETS in ids -> "Breaks combination"
                    open && move.kind != ChoiceKind.Chow && PatternIds.ALL_SEQUENCES in ids -> "Breaks combination"
                    exact -> "Leaves this winning line"
                    move.kind == ChoiceKind.Discard && move.tile() in s.contributors() -> "Drops a supporting tile"
                    else -> continue
                }
                add(title.copy(text = note + title.text, ink = AppPalette.warningInk))
            }
            if (isEmpty()) add(Row("Supporting tiles marked below · no exact line yet"))
        }
    }

    fun layout(hints: TableHintState, table: TableLayout, hover: Choice?): List<StudyCell> {
        val s = hints.study ?: return emptyList()
        val bounds = table.parkBounds
        val width = minOf(bounds.width * 0.94f, Fonts.px(720f))
        val x = bounds.centerX - width / 2
        val h = minOf(Fonts.px(36f), bounds.height * 0.09f)
        val top = bounds.top - minOf(bounds.height * 0.13f, table.edgeInsetOpposite + table.handH)
        val cells = mutableListOf<StudyCell>()
        val buttons = buildList {
            add(StudyAction.Compare to if (s.compare) "Exit Compare" else "Compare")
            add(StudyAction.Blind to "Blind Practice")
            add(StudyAction.Patterns to "Patterns")
            if (s.neural) add(StudyAction.Threats to "Threats")
            if (s.compare && s.selected != null && s.selected != s.pin &&
                (s.blind || s.selected.kind != ChoiceKind.Discard)
            ) add(StudyAction.Pin to "Pin pick")
            if (s.canUndo) add(StudyAction.Undo to "Undo")
            add(StudyAction.Replay to "Replay Same Hand")
        }
        val widths = buttons.map { Fonts.textWidth(Fonts.small, it.second) + Fonts.px(22f) }
        val scale = minOf(1f, width / widths.sum())
        var left = bounds.centerX - widths.sum() * scale / 2
        buttons.forEachIndexed { i, (action, label) ->
            val active = when (action) {
                StudyAction.Compare -> s.compare
                StudyAction.Blind -> s.blind
                StudyAction.Patterns -> s.patterns
                StudyAction.Threats -> s.threats
                else -> false
            }
            val w = widths[i] * scale
            cells += StudyCell(Rect(left, top - h, w, h), label, action, active)
            left += w
        }
        if (!s.inspecting) return cells
        val candidate = hover?.takeIf { it in s.previews } ?: s.selected
        val pinned = s.pin ?: s.recommendation
        val pinnedDiscard = !s.blind && s.pin?.kind == ChoiceKind.Discard && s.selected == s.pin
        // When resting on the pin, keep the recommendation visible instead of comparing a tile to itself.
        val showRecommendation = pinnedDiscard && candidate == pinned
        val pick = if (showRecommendation) s.recommendation?.takeUnless { it == pinned } else candidate
        val a = s.previews[pinned]
        val b = s.previews[pick]
        val line = minOf(Fonts.px(25f), bounds.height * 0.059f)
        val tileLine = minOf(Fonts.px(40f), bounds.height * 0.095f)
        var y = top - h
        fun row(r: Row, column: Int = 0, n: Int = 1, rowH: Float = line) {
            val area = Rect(x + column * width / n, y - rowH, width / n, rowH)
            cells += StudyCell(area, r.text, pageId = r.link, tiles = r.tiles, tileCounts = r.tileCounts, faces = r.faces, ink = r.ink)
        }
        val pages = mutableListOf<Pair<List<Row>, List<Row>>>()
        fun Row.hasTiles() = tiles.isNotEmpty() || faces.isNotEmpty()
        fun height(a: Row?, b: Row?) = if (a?.hasTiles() == true || b?.hasTiles() == true) tileLine else line
        val options = if (s.patterns && !s.hidden) s.options(hints.coach) else emptyList()
        var reserve = if (options.isEmpty()) 0f else line * (options.size + 1)
        fun paginate(first: List<Row>, second: List<Row> = emptyList()) {
            val limit = (y - reserve - table.humanRowTopY - table.handH * 1.8f - h).coerceIn(tileLine * 2, line * 12)
            var start = 0
            var used = 0f
            for (i in 0 until maxOf(first.size, second.size)) {
                val size = height(first.getOrNull(i), second.getOrNull(i))
                if (used + size > limit) {
                    pages += first.drop(start).take(i - start) to second.drop(start).take(i - start)
                    start = i
                    used = 0f
                }
                used += size
            }
            if (used > 0f) pages += first.drop(start) to second.drop(start)
        }
        if (s.compare) {
            val title = when {
                s.hidden -> "Blind Practice · select your move to reveal the recommendation"
                a == null -> "Finding a recommendation…"
                b == null && pinnedDiscard -> "Select the pinned tile again to discard · hover another tile to compare"
                b == null && s.previews.keys.any { it.kind == ChoiceKind.Discard } ->
                    "Select a tile to pin it · select it again to discard"
                b == null -> "Select a move to compare · select it again to play"
                a.win != null || b.win != null -> "Hand points now · ${a.win?.totalScore ?: 0} vs ${b.win?.totalScore ?: 0}"
                else -> comparison(a, b)
            }
            row(Row(title, ink = AppPalette.accent))
            y -= line
            if (!s.hidden && pinned != null && a != null) {
                val pinRow = heading(if (s.pin == null) "Recommended" else "Pinned", pinned, hints.coach)
                val pickRow = when {
                    pick == null -> Row("Select another move")
                    showRecommendation -> heading("Recommended", pick, hints.coach)
                    else -> heading("Preview", pick, hints.coach)
                }
                val headingH = height(pinRow, pickRow)
                row(pinRow, 0, 2, headingH)
                row(pickRow, 1, 2, headingH)
                y -= headingH
                val first = rows(pinned, a, null, hints.coach)
                val second = if (pick != null && b != null) rows(pick, b, a, hints.coach) else emptyList()
                paginate(first, second)
            }
        }
        val comparisonPages = pages.size
        if (s.threats) {
            paginate(threats(s, hints.coach, candidate))
        }
        val patternStart = pages.size
        if (s.patterns && !s.hidden) {
            val actions = listOf(StudyAction.First, StudyAction.Second, StudyAction.Third, StudyAction.Fourth)
            val exact = s.previews.values.any { it.shanten <= 1 }
            val selected = s.focus
            options.forEachIndexed { i, combo ->
                val name = combo.ids.joinToString(" + ") { id ->
                    HandsTableText.patternName(id, combo.honors.coerceAtLeast(1))
                }.ifEmpty { "Other combinations" }
                val points = if (combo.score > 0) " · ${combo.score} pts" else ""
                val prob = hints.coach?.prospects?.get(combo)
                val label = name + points + if (prob.isNullOrEmpty()) "" else " · $prob"
                cells += StudyCell(Rect(x, y - line, width, line), label, actions[i], selected == combo)
                y -= line
            }
            selected?.ids?.forEachIndexed { i, id ->
                row(Row("Reference · " + HandsTableText.patternName(id), id), i, selected.ids.size)
            }
            if (!selected?.ids.isNullOrEmpty()) y -= line
            reserve = 0f
            paginate(patternRows(s, candidate, options.isEmpty(), exact))
        }
        if (pages.isEmpty()) return cells
        val page = (s.page + if (s.focus != null) patternStart else 0) % pages.size
        val (first, second) = pages[page]
        val columns = if (page < comparisonPages) 2 else 1
        for (i in 0 until maxOf(first.size, second.size)) {
            val n = columns
            val leftRow = first.getOrNull(i) ?: Row("")
            val rightRow = if (n == 2) second.getOrNull(i) ?: Row("") else Row("")
            val rowH = height(leftRow, rightRow)
            row(leftRow, 0, n, rowH)
            if (n == 2) row(rightRow, 1, 2, rowH)
            y -= rowH
        }
        if (pages.size > 1) cells += StudyCell(Rect(x, y - h, width, h), "More · ${page + 1} / ${pages.size}", StudyAction.Next)
        return cells
    }

    private fun drawFaces(batch: SpriteBatch, drawer: TileDrawer, cell: StudyCell) {
        val r = cell.rect
        val font = Fonts.small
        val gap = Fonts.px(5f)
        val tileH = r.height * 0.84f
        val tileW = tileH * 0.75f
        val labelW = Fonts.textWidth(font, cell.label)
        var width = labelW
        for (group in cell.faces) {
            if (group.tiles.isNotEmpty()) width += gap + tileW * group.tiles.size
            if (group.after.isNotEmpty()) width += gap + Fonts.textWidth(font, group.after)
        }
        val scale = minOf(1f, r.width * 0.96f / width, r.height * 0.62f / font.capHeight)
        var x = r.centerX - width * scale / 2
        Fonts.withFaceScale(font, scale) {
            val baseline = r.centerY + font.capHeight / 2
            Fonts.drawText(batch, font, cell.label, x, baseline, cell.ink)
            x += labelW * scale
            for (group in cell.faces) {
                if (group.tiles.isNotEmpty()) {
                    x += gap * scale
                    batch.setColor(AppPalette.faceTint)
                    for (tile in group.tiles) {
                        drawer.drawOpen(batch, tile, x + tileW * scale / 2, r.centerY, tileW * scale, tileH * scale)
                        x += tileW * scale
                    }
                    batch.setColor(Color.WHITE)
                }
                if (group.after.isNotEmpty()) {
                    x += gap * scale
                    Fonts.drawText(batch, font, group.after, x, baseline, cell.ink)
                    x += Fonts.textWidth(font, group.after)
                }
            }
        }
    }

    fun draw(batch: SpriteBatch, chip: UiChip, drawer: TileDrawer, cells: List<StudyCell>, px: Float, py: Float) {
        for (cell in cells) {
            val r = cell.rect
            val button = cell.action != StudyAction.None
            val hover = (button || cell.pageId != null) && r.contains(px, py)
            val fill = when {
                hover -> AppPalette.plateHover
                cell.active -> AppPalette.infoFill
                button -> AppPalette.plateDeep
                else -> AppPalette.panelDeep
            }
            chip.drawChrome(batch, r.left, r.bottom, r.width, r.height, fill,
                if (cell.active) AppPalette.infoRim else AppPalette.rimFaint, 1f, 0f, 0f)
            val font = Fonts.small
            if (cell.faces.isNotEmpty()) {
                drawFaces(batch, drawer, cell)
                continue
            }
            val text = cell.label
            val w = Fonts.textWidth(font, text)
            val available = r.width * if (cell.tiles.isEmpty()) 0.94f else 0.29f
            val scale = minOf(1f, available / w.coerceAtLeast(1f), r.height * 0.62f / font.capHeight)
            val ink = if (cell.pageId != null || cell.active) AppPalette.infoInkSoft else cell.ink
            Fonts.withFaceScale(font, scale) {
                val left = if (cell.tiles.isEmpty()) r.centerX - w * scale / 2 else r.left + r.width * 0.02f
                Fonts.drawText(batch, font, text, left, r.centerY + font.capHeight / 2, ink)
            }
            if (cell.tiles.isNotEmpty()) {
                val hasCounts = cell.tileCounts.size == cell.tiles.size
                val stripLeft = r.left + r.width * 0.24f
                val stripW = r.width * 0.74f
                if (hasCounts) {
                    val slotW = stripW / cell.tiles.size
                    val th = r.height * 0.84f
                    val tw = minOf(th * 0.75f, slotW * 0.56f)
                    val drawH = tw / 0.75f
                    val countScale = minOf(0.85f, r.height * 0.36f / font.capHeight)
                    cell.tiles.forEachIndexed { i, tile ->
                        val countText = "×${cell.tileCounts[i]}"
                        val countW = Fonts.textWidth(font, countText) * countScale
                        val gap = Fonts.px(2f)
                        val itemW = tw + gap + countW
                        val itemLeft = stripLeft + slotW * i + (slotW - itemW) * 0.5f
                        batch.setColor(AppPalette.faceTint)
                        drawer.drawOpen(batch, tile, itemLeft + tw * 0.5f, r.centerY, tw, drawH)
                        batch.setColor(Color.WHITE)
                        Fonts.withFaceScale(font, countScale) {
                            Fonts.drawText(
                                batch,
                                font,
                                countText,
                                itemLeft + tw + gap,
                                r.centerY + font.capHeight * 0.5f,
                                AppPalette.inkMuted,
                            )
                        }
                    }
                } else {
                    val th = r.height * 0.84f
                    val tw = minOf(th * 0.75f, stripW / cell.tiles.size)
                    batch.setColor(AppPalette.faceTint)
                    cell.tiles.forEachIndexed { i, tile ->
                        drawer.drawOpen(batch, tile, stripLeft + tw * (i + 0.5f), r.centerY, tw, tw / 0.75f)
                    }
                    batch.setColor(Color.WHITE)
                }
            }
        }
    }
}
