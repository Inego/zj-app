package inego.zungjunggame.features.practice

import com.badlogic.gdx.utils.Align
import inego.zungjunggame.features.score.SheetCell
import inego.zungjunggame.features.score.SheetCellKind
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.practice.PatternCatalog
import inego.zungjunggame.practice.PracticeGoals
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.fonts.Fonts.px
import inego.zungjunggame.render.fonts.LineBreaker
import inego.zungjunggame.render.ui.HandsTableText
import inego.zungjunggame.render.ui.Hyperlink
import inego.zungjunggame.render.ui.RadioGroup
import inego.zungjunggame.ui.Rect

internal data class SetupRow(val controls: List<Pair<String, String>>, val combo: PracticeGoals?,
    val radioDetail: String? = null, val compact: Boolean = false,
)

/** Lay out the scroll body relative to its top left before the sheet is centered. */
internal class SetupRows(
    rows: List<SetupRow>,
    private val width: Float,
    private val bar: Float,
    single: Boolean,
) {
    private val cells = mutableListOf<SheetCell>()
    private val gap = px(4f)
    private val scoreWidth = Fonts.textWidth(Fonts.smallBold, "8888") + px(10f)
    var height = 0f
        private set

    init {
        for ((controls, combo, radioDetail, compact) in rows) {
            height += gap
            if (single) {
                addSingle(controls, combo)
            } else if (radioDetail != null) {
                val (option, action) = controls
                val side = controlWidths(listOf(action)).single().coerceAtMost(width * 0.3f)
                val main = width - side - gap
                val rowHeight = maxOf(bar, RadioGroup.height(main, radioDetail))
                val top = height
                addControls(listOf(action), listOf(side), width - side, rowHeight)
                val rect = Rect(0f, -height, main, height - top)
                cells += SheetCell(option.first, option.second, radioDetail, rect, kind = SheetCellKind.Radio)
            } else if (compact) {
                addControls(controls, controlWidths(controls))
            } else if (combo == null) {
                val side = minOf(px(106f), width * 0.22f)
                val main = width - side * (controls.size - 1)
                addControls(controls, listOf(main) + List(controls.size - 1) { side })
            } else {
                val widths = controlWidths(controls)
                val inline = widths.isEmpty() || width - widths.sum() - scoreWidth >= px(240f)
                val right = if (inline) width - widths.sum() else width
                val linksHeight = addPatterns(combo, right - scoreWidth)
                addPoints(combo.targetPoints, right - gap, linksHeight)
                when {
                    controls.isEmpty() -> height += linksHeight
                    inline -> addControls(controls, widths, right, linksHeight)
                    else -> {
                        height += linksHeight
                        addControls(controls, widths, width - widths.sum())
                    }
                }
            }
        }
    }

    private fun controlWidths(controls: List<Pair<String, String>>): List<Float> {
        val natural = controls.map { (_, text) -> maxOf(bar, Fonts.textWidth(Fonts.small, text) + px(28f)) }
        val total = natural.sum()
        return if (total <= width) natural else natural.map { it * width / total }
    }

    private fun addPoints(points: Int, right: Float, rowHeight: Float) {
        val rect = Rect(right - scoreWidth + gap, -height - rowHeight, scoreWidth - gap, rowHeight)
        cells += SheetCell(null, "", points.toString(), rect, kind = SheetCellKind.Points)
    }

    private fun addSingle(controls: List<Pair<String, String>>, combo: PracticeGoals?) {
        if (combo != null) {
            // Budget the column from the catalog so edits keep the score edge fixed.
            val names = PatternCatalog.ALL.maxOf { Hyperlink.centeredWidth(HandsTableText.patternName(it, 4)) }
            val totalWidth = Fonts.textWidth(Fonts.small, L10n.get("sheet.total")) + px(12f) +
                Fonts.textWidth(Fonts.wallCount, "8888")
            val tableWidth = minOf(width, maxOf(names + scoreWidth, totalWidth))
            val left = (width - tableWidth) / 2
            for (id in combo.patterns) {
                val last = addLink(id, combo.targetName(id), left, tableWidth - scoreWidth, bar)
                val rowHeight = -last.bottom - height
                addPoints(combo.pointsFor(id), left + tableWidth, rowHeight)
                height += rowHeight
            }
            height += gap + bar
            val rect = Rect(left, -height, tableWidth, bar)
            cells += SheetCell(null, "", combo.targetPoints.toString(), rect, kind = SheetCellKind.Total)
            height += gap
        }
        val widths = controlWidths(controls)
        addControls(controls, widths, (width - widths.sum()) / 2)
    }

    private fun addControls(
        controls: List<Pair<String, String>>, widths: List<Float>, left: Float = 0f, minHeight: Float = bar,
    ) {
        val controlHeight = controls.indices.maxOf { i ->
            val textWidth = widths[i] - gap - px(12f)
            Fonts.wrappedHeight(Fonts.small, controls[i].second, textWidth, Align.center) + px(18f)
        }.coerceAtLeast(bar)
        val rowHeight = maxOf(minHeight, controlHeight)
        var x = left
        controls.forEachIndexed { i, (key, text) ->
            val rect = Rect(x, -height - (rowHeight + controlHeight) / 2, widths[i] - gap, controlHeight)
            cells += SheetCell(key.ifEmpty { null }, text, "", rect, kind = SheetCellKind.ListItem)
            x += widths[i]
        }
        height += rowHeight
    }

    /** Keep a separator with the following name. Only split a name if it exceeds a full line. */
    private fun addPatterns(combo: PracticeGoals, available: Float): Float {
        val plus = Fonts.textWidth(Fonts.small, "+")
        var x = 0f
        var depth = bar
        combo.patterns.forEachIndexed { index, id ->
            val name = combo.targetName(id, short = true)
            val prefix = if (index == 0) 0f else plus
            if (x > 0f && x + prefix + Hyperlink.centeredWidth(name) > available) {
                x = 0f
                depth += bar
            }
            if (prefix > 0f) {
                val rect = Rect(x, -height - depth, prefix, bar)
                cells += SheetCell(null, "+", "", rect, kind = SheetCellKind.Separator)
                x += prefix
            }
            val last = addLink(id, name, x, available - x, depth)
            x = last.right
            depth = -last.bottom - height
        }
        return depth
    }

    private fun addLink(id: String, name: String, left: Float, space: Float, depth: Float): Rect {
        val lines = if (Hyperlink.centeredWidth(name) <= space) listOf(name) else
            LineBreaker.wrap(name, Hyperlink.centeredTextWidth(space), Hyperlink::width).lines()
        lines.forEachIndexed { line, part ->
            val label = part.trim()
            val rect = Rect(left, -height - depth - line * bar, minOf(space, Hyperlink.centeredWidth(label)), bar)
            cells += SheetCell(id, label, "", rect, kind = SheetCellKind.Link)
        }
        return cells.last().rect
    }

    fun place(left: Float, top: Float): List<SheetCell> = cells.map { cell ->
        val r = cell.rect
        cell.copy(rect = r.copy(left = left + r.left, bottom = top + r.bottom))
    }
}
