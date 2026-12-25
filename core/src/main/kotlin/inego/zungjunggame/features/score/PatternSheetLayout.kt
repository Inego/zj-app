package inego.zungjunggame.features.score

import inego.zungjunggame.engine.PatternIds as P
import inego.zungjunggame.engine.PatternValues
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.input.InputProfile
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.fonts.Fonts.px
import inego.zungjunggame.render.ui.CloseButton
import inego.zungjunggame.render.ui.OverlayViewport
import inego.zungjunggame.render.ui.VerticalScrollbar
import inego.zungjunggame.ui.*

/** Several independent hit regions can refer to one scoring pattern. */
internal fun patternCellKey(id: String, count: Int) = if (count == 1) id else "$id*$count"

private data class Entry(val id: String, val key: String = id, val count: Int = 1)
private data class Row(val title: String?, val entries: List<Entry>, val stacked: Boolean = false)

private fun row(vararg ids: String) = Row(null, ids.map { Entry(it) })
private fun group(title: String, vararg entries: Pair<String, String>) =
    Row(title, entries.map { (id, variant) -> Entry(id, "sheet.$variant") })

// Sections stay together in both orientations. A narrow sheet reads down the
// first column, then continues with the second. Filtering drops empty sections.
private fun firstColumn(honors: List<Row>) = listOf(
    listOf(
        row(P.ALL_SEQUENCES, P.CONCEALED_HAND, P.NO_TERMINALS),
        Row("sheet.suit", listOf(Entry(P.MIXED_ONE_SUIT, "sheet.mixed"), Entry(P.PURE_ONE_SUIT, "sheet.pure"),
            Entry(P.NINE_GATES))),
    ),
    honors + listOf(
        group("sheet.dragons", P.SMALL_THREE_DRAGONS to "small", P.BIG_THREE_DRAGONS to "big"),
        group("sheet.winds3", P.SMALL_THREE_WINDS to "small", P.BIG_THREE_WINDS to "big"),
        group("sheet.winds4", P.SMALL_FOUR_WINDS to "small", P.BIG_FOUR_WINDS to "big"),
    ),
    listOf(
        row(P.ALL_TRIPLETS),
        group(P.CONCEALED_TRIPLETS, P.TWO_CONCEALED_TRIPLETS to "two",
            P.THREE_CONCEALED_TRIPLETS to "three", P.FOUR_CONCEALED_TRIPLETS to "four"),
        group("sheet.kongs", P.ONE_KONG to "one", P.TWO_KONGS to "two", P.THREE_KONGS to "three",
            P.FOUR_KONGS to "four"),
    ),
    listOf(
        group("sheet.final", P.FINAL_DRAW to "draw", P.FINAL_DISCARD to "discard"),
        row(P.WIN_ON_KONG, P.ROBBING_A_KONG),
        group("sheet.blessing", P.BLESSING_OF_HEAVEN to "heaven", P.BLESSING_OF_EARTH to "earth"),
    ),
)

private val referenceColumn = firstColumn(listOf(row(P.VALUE_HONOR_SETS, P.ALL_HONORS)))
private val practiceColumn = firstColumn(listOf(
    Row("sheet.valueHonors", listOf("one", "two", "three", "four").mapIndexed { i, key ->
        Entry(P.VALUE_HONOR_SETS, "sheet.$key", i + 1)
    }),
    row(P.ALL_HONORS),
))

private val secondColumn = listOf(
    listOf(
        group(P.IDENTICAL_SEQUENCES, P.TWO_IDENTICAL_SEQUENCES to "two", P.TWO_IDENTICAL_SEQUENCES_TWICE to "twice",
            P.THREE_IDENTICAL_SEQUENCES to "three", P.FOUR_IDENTICAL_SEQUENCES to "four").copy(stacked = true),
        row(P.THREE_SIMILAR_SEQUENCES),
        group("sheet.similar", P.SMALL_THREE_SIMILAR_TRIPLETS to "small", P.THREE_SIMILAR_TRIPLETS to "full"),
    ),
    listOf(
        row(P.NINE_TILE_STRAIGHT),
        group(P.CONSECUTIVE_TRIPLETS, P.THREE_CONSECUTIVE_TRIPLETS to "three", P.FOUR_CONSECUTIVE_TRIPLETS to "four"),
    ),
    listOf(
        group("sheet.lesser", P.MIXED_LESSER_TERMINALS to "mixed", P.PURE_LESSER_TERMINALS to "pure"),
        group("sheet.greater", P.MIXED_GREATER_TERMINALS to "mixed", P.PURE_GREATER_TERMINALS to "pure"),
    ),
    listOf(row(P.THIRTEEN_TERMINALS, P.SEVEN_PAIRS)),
    listOf(row(P.CHICKEN_HAND)),
)

internal enum class SheetCellKind { Pattern, Radio, ListItem, Link, Separator, Points, Total }

internal data class SheetCell(
    val id: String?, val name: String, val points: String, val rect: Rect,
    val dotBefore: Boolean = false, val groupDisabled: Boolean = false,
    val kind: SheetCellKind = SheetCellKind.Pattern,
)

internal data class SheetPlan(
    val panel: Rect, val view: Rect, val height: Float, val scroll: Float,
    val title: String, val titleBox: Rect, val close: Rect,
    val total: Int?, val target: Rect?, val clear: Rect?, val footer: Rect,
    val cells: List<SheetCell>, val rules: List<Rect>, val divider: Rect?,
) {
    companion object {
        const val CONTROL_RANK = 0
        private const val PANEL_RANK = 1
        private val absorb = ComponentAction("patternSheet.absorb")
    }

    fun hits(actions: Map<String, ComponentAction>): Layout {
        val hits = HitRegions<ComponentAction>()
        // A miss on an input-owning layer means Outside. Keep disabled controls
        // and empty space inside the sheet, behind every actionable region.
        hits.add(panel, absorb, PANEL_RANK)
        actions["close"]?.let { hits.add(close, it, CONTROL_RANK) }
        if (clear != null) actions["clear"]?.let { hits.add(clear, it, CONTROL_RANK) }
        for (cell in cells) {
            val action = actions[cell.id] ?: continue
            val r = cell.rect
            val bottom = maxOf(r.bottom, view.bottom)
            val top = minOf(r.top, view.top)
            if (top > bottom) hits.add(Rect(r.left, bottom, r.width, top - bottom), action, CONTROL_RANK)
        }
        return Layout(panel = panel, hitRegions = hits, gestureRegions = listOf(view),
            scrollable = true, scrollMaxY = height - view.height, scrollY = scroll)
    }
}

/** Measure once in reading order. A column's width and row breaks are independent
 * of selection, scroll position and the number of digits in the target. */
internal class PatternSheetLayout(
    frame: Frame, private val ids: Set<String>, private val total: Int? = null,
    private val disabled: Set<String> = emptySet(),
) {
    init { Fonts.ensureCreated() }

    private val practice = total != null
    private val area: Rect = OverlayViewport.available(frame.constraints.worldWidth, frame.constraints.worldHeight)
    private val touch = InputProfile.detect() == InputProfile.Touch
    val bar = maxOf(CloseButton.defaultSide(), px(if (touch) 44f else 34f))
    private val pad = px(if (area.width < px(820f)) 13f else 18f)
    private val inset = px(10f)
    private val gap = px(6f)
    private val spread = 2 * pad
    private val available = (area.width - pad - maxOf(pad, VerticalScrollbar.gutterWidth() + px(3f))).coerceAtLeast(1f)
    private val wide = area.width > area.height && available >= px(640f)
    private val firstColumn = if (practice) practiceColumn else referenceColumn
    private val columns = if (wide) {
        val limit = (available - spread) / 2
        listOf(column(firstColumn, limit), column(secondColumn, limit))
    } else listOf(column(firstColumn + secondColumn, available))
    private val bodyWidth = columns.sumOf { it.width.toDouble() }.toFloat() + if (wide) spread else 0f
    val width = maxOf(bodyWidth, minOf(available, px(if (practice) 320f else 240f)))

    private class Column {
        val cells = mutableListOf<SheetCell>()
        val breaks = mutableListOf<Float>()
        var lines = 0f
        var width = 0f
    }

    private fun column(sections: List<List<Row>>, limit: Float): Column {
        val col = Column()
        for (section in sections) {
            val firstLine = col.lines
            for (row in section) {
                val entries = row.entries.filter { it.id in ids }
                if (entries.isEmpty()) continue
                if (col.lines == firstLine && firstLine > 0f) col.breaks.add(firstLine)
                var x = 0f
                var afterScore = false
                fun newline(step: Float = 1f) {
                    col.lines += step
                    x = 0f
                    afterScore = false
                }
                fun place(id: String?, name: String, score: String, natural: Float, height: Float = 1f) {
                    val w = minOf(limit, natural)
                    if (x > 0f && x + w > limit) newline()
                    // Vertical units are line indices until we know how much height is available.
                    val r = Rect(x, col.lines, w, height)
                    val groupDisabled = id == null && entries.all { patternCellKey(it.id, it.count) in disabled }
                    col.cells.add(SheetCell(id, name, score, r, afterScore, groupDisabled))
                    col.width = maxOf(col.width, r.right)
                    afterScore = id != null
                    x = r.right + if (afterScore) gap else px(10f)
                }
                row.title?.let {
                    val label = L10n.get(it)
                    val titleHeight = if (row.stacked) 0.72f else 1f
                    place(null, label, "", Fonts.textWidth(Fonts.smallBold, label) + px(4f), titleHeight)
                    if (row.stacked) newline(titleHeight)
                }
                for ((id, key, count) in entries) {
                    val honor = !practice && id == P.VALUE_HONOR_SETS
                    val name = L10n.get(if (honor) "sheet.honor" else key)
                    val points = (PatternValues.BASE_POINTS.getValue(id) * count).toString() +
                        if (honor) L10n.get("sheet.each") else ""
                    val text = Fonts.textWidth(Fonts.small, name) + px(5f) + Fonts.textWidth(Fonts.smallBold, points)
                    place(patternCellKey(id, count), name, points, maxOf(text + px(8f), if (touch) px(44f) else 0f))
                }
                newline()
            }
        }
        return col
    }

    fun place(title: String, offset: Float, footerHeight: Float = 0f, tabs: Float = 0f, bodyHeight: Float? = null): SheetPlan {
        val clearW = minOf(width / 3, Fonts.textWidth(Fonts.small, L10n.get("sheet.clear")) + px(26f))
        val labelW = Fonts.textWidth(Fonts.small, L10n.get("sheet.total")) + px(9f)
        val targetW = labelW + Fonts.textWidth(Fonts.wallCount, "8888")
        val inline = practice && wide && width >= Fonts.textWidth(Fonts.buttonBold, title) +
            targetW + clearW + bar + gap * 5
        val header = (if (practice && !inline) 2 * bar else bar) + gap + tabs
        val foot = if (footerHeight > 0f) footerHeight + inset else 0f
        val room = (area.height - 2 * inset - header - foot).coerceAtLeast(1f)
        val sectionGap = px(8f)
        val verticalPad = px(8f)
        fun spacing(col: Column) = 2 * verticalPad + col.breaks.size * sectionGap
        val preferred = columns.minOf { (room - spacing(it)) / it.lines.coerceAtLeast(1f) }
        val line = if (touch) preferred.coerceIn(px(34f), px(38f)) else preferred.coerceIn(px(27f), px(34f))
        val height = bodyHeight ?: columns.maxOf { it.lines * line + spacing(it) }
        val viewH = minOf(height, room)
        val w = width + pad + maxOf(pad, VerticalScrollbar.gutterWidth() + px(3f))
        val h = header + viewH + foot + 2 * inset
        val (x, y) = OverlayViewport.placeCentered(w, h, area)
        val panel = Rect(x, y, w, h)
        val left = x + pad
        val right = left + width
        val view = Rect(left, y + inset + foot, width + VerticalScrollbar.gutterWidth(), viewH)
        val scroll = offset.coerceIn(0f, height - viewH)
        val close = Rect(right - bar, panel.top - inset - bar, bar, bar)
        val clear = when {
            !practice -> null
            inline -> Rect(close.left - gap - clearW, close.bottom, clearW, bar)
            else -> Rect(right - clearW, close.bottom - bar, clearW, bar)
        }
        val target = clear?.let {
            val start = if (inline) it.left - 2 * gap - labelW - Fonts.textWidth(Fonts.wallCount, total.toString()) else left
            Rect(start, it.bottom, it.left - 2 * gap - start, bar)
        }
        val titleEnd = if (inline) requireNotNull(target).right - targetW else close.left
        val titleBox = Rect(left, close.bottom, titleEnd - left - gap, bar)
        val footer = Rect(left, y + inset, width, footerHeight)
        val cells = mutableListOf<SheetCell>()
        val rules = mutableListOf<Rect>()
        var origin = left + (width - bodyWidth) / 2
        val top = view.top + scroll - verticalPad
        for (col in columns) {
            col.breaks.forEachIndexed { index, row ->
                rules.add(Rect(origin, top - row * line - (index + 0.5f) * sectionGap, col.width, px(1f)))
            }
            for (cell in col.cells) {
                val r = cell.rect
                val shift = col.breaks.count { it <= r.bottom } * sectionGap
                cells.add(cell.copy(rect = Rect(origin + r.left, top - r.top * line - shift, r.width, r.height * line)))
            }
            origin += col.width + spread
        }
        val divider = if (wide) Rect(left + (width - bodyWidth) / 2 + columns.first().width + spread / 2,
            view.bottom + gap, px(1f), (viewH - 2 * gap).coerceAtLeast(0f)) else null
        return SheetPlan(panel, view, height, scroll, title, titleBox, close, total, target, clear, footer, cells, rules, divider)
    }
}
