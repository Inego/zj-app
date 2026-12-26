package inego.zungjunggame.features.practice

import com.badlogic.gdx.utils.Align
import inego.zungjunggame.features.score.SheetCell
import inego.zungjunggame.features.score.SheetCellKind
import inego.zungjunggame.practice.PracticeGoals
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.fonts.Fonts.px
import inego.zungjunggame.render.fonts.LineBreaker
import inego.zungjunggame.render.ui.Hyperlink
import inego.zungjunggame.render.ui.RadioGroup
import inego.zungjunggame.ui.Rect

internal data class ComboButtons(val edit: String, val remove: String)

internal data class SetupRow(val controls: List<Pair<String, String>>, val combo: PracticeGoals?,
    val radioDetail: String? = null, val buttons: ComboButtons? = null,
)

/** Lay out the scroll body relative to its top left before the sheet is centered. */
internal class SetupRows(
    rows: List<SetupRow>,
    maxWidth: Float,
    private val bar: Float,
    single: Boolean = false,
    fitFrom: Float? = null,
) {
    private val cells = mutableListOf<SheetCell>()
    private val gap = px(4f)
    private val scoreWidth = Fonts.textWidth(Fonts.smallBold, "8888") + px(10f)
    private val buttonsWidth = 2 * bar + gap
    private val plus = Fonts.textWidth(Fonts.small, "+")
    private val target = if (single) rows.single().combo else null
    private val names = target?.patterns?.associateWith { target.targetName(it) }.orEmpty()
    private val pointsWidth = px(10f) + (target?.patterns?.maxOf {
        Fonts.textWidth(Fonts.smallBold, target.pointsFor(it).toString())
    } ?: 0f)
    private val singleWidth = (names.values.maxOfOrNull { Hyperlink.centeredWidth(it) } ?: 0f) + pointsWidth
    private val namesWidth = if (single) 0f else rows.maxOfOrNull { row ->
        val combo = row.combo ?: return@maxOfOrNull 0f
        combo.patterns.fold(0f) { x, id ->
            x + (if (x == 0f) 0f else plus) + Hyperlink.centeredWidth(combo.targetName(id, short = true))
        }
    } ?: 0f
    private val options = rows.filter { it.radioDetail != null }
    private val actionWidth = options.maxOfOrNull { controlWidth(it.controls.last().second) } ?: 0f
    private val labelWidth = options.maxOfOrNull { RadioGroup.width(it.controls.first().second) } ?: 0f
    private val detailWidth = options.maxOfOrNull { RadioGroup.detailWidth(it.radioDetail.orEmpty()) } ?: 0f
    private val listWidth: Float = labelWidth + detailWidth + gap + actionWidth
    private val comboWidth = if (namesWidth == 0f) 0f else
        namesWidth + scoreWidth + if (rows.any { it.buttons != null }) buttonsWidth else 0f
    val width: Float = if (fitFrom == null) maxWidth else minOf(maxWidth, maxOf(
        fitFrom, singleWidth, listWidth, rows.maxOfOrNull { naturalWidths(it.controls).sum() } ?: 0f,
        comboWidth,
    ))
    var height = 0f
        private set

    init {
        for ((controls, combo, radioDetail, buttons) in rows) {
            height += gap
            if (single) {
                addSingle(controls, fitFrom != null)
            } else if (radioDetail != null) {
                val (option, action) = controls
                val side = actionWidth.coerceAtMost(width * 0.3f)
                val main = width - side - gap
                val inline = fitFrom != null && listWidth <= width
                val rowHeight = if (inline) bar else maxOf(bar, RadioGroup.height(main, radioDetail))
                val top = height
                addControls(listOf(action), listOf(side), width - side, rowHeight)
                val rect = Rect(0f, -height, main, height - top)
                cells += SheetCell(option.first, option.second, radioDetail, rect, kind = SheetCellKind.Radio,
                    detailWidth = if (inline) detailWidth else 0f)
            } else if (combo == null) {
                addControls(controls, controlWidths(controls))
            } else {
                val tableWidth = minOf(width, comboWidth)
                val left = (width - tableWidth) / 2
                val inline = buttons != null && tableWidth - buttonsWidth - scoreWidth >= minOf(namesWidth, px(240f))
                val edge = left + tableWidth
                val right = if (inline) edge - buttonsWidth else edge
                val linksHeight = addPatterns(combo, left, right - scoreWidth)
                addPoints(combo.targetPoints, right - gap, linksHeight)
                height += linksHeight
                if (buttons != null) {
                    if (!inline) height += bar
                    val y = -height + if (inline) (linksHeight - bar) / 2 else 0f
                    val remove = Rect(edge - bar, y, bar, bar)
                    val edit = remove.copy(left = edge - buttonsWidth)
                    cells += SheetCell(buttons.edit, "", "", edit, kind = SheetCellKind.Edit)
                    cells += SheetCell(buttons.remove, "", "", remove, kind = SheetCellKind.Remove)
                }
            }
        }
    }

    private fun controlWidth(text: String) = maxOf(bar, Fonts.textWidth(Fonts.small, text) + px(28f))
    private fun naturalWidths(controls: List<Pair<String, String>>) = controls.map { controlWidth(it.second) }

    private fun controlWidths(controls: List<Pair<String, String>>): List<Float> {
        val natural = naturalWidths(controls)
        val total = natural.sum()
        return if (total <= width) natural else natural.map { it * width / total }
    }

    private fun addPoints(points: Int, right: Float, rowHeight: Float, columnWidth: Float = scoreWidth) {
        val rect = Rect(right - columnWidth + gap, -height - rowHeight, columnWidth - gap, rowHeight)
        cells += SheetCell(null, "", points.toString(), rect, kind = SheetCellKind.Points)
    }

    private fun addSingle(controls: List<Pair<String, String>>, compact: Boolean) {
        val widths = controlWidths(controls)
        if (target != null) {
            val total = target.targetPoints.toString().takeIf { names.size > 1 }
            val totalWidth = total?.let { Fonts.textWidth(Fonts.buttonBold, it) } ?: 0f
            val tableWidth = minOf(width, maxOf(singleWidth, totalWidth))
            val left = (width - tableWidth) / 2
            for ((id, name) in names) {
                val last = addLink(id, name, left, tableWidth - pointsWidth, bar)
                val rowHeight = -last.bottom - height
                addPoints(target.pointsFor(id), left + tableWidth, rowHeight, pointsWidth)
                height += rowHeight
            }
            if (total != null) {
                height += gap
                val top = height
                val inline = compact && widths.sum() + gap + totalWidth <= tableWidth
                if (inline) addControls(controls, widths, left) else height += bar
                val rect = Rect(left, -height, tableWidth, height - top)
                cells += SheetCell(null, "", total, rect, kind = SheetCellKind.Total)
                if (inline) return
            }
            height += gap
        }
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
    private fun addPatterns(combo: PracticeGoals, left: Float, right: Float): Float {
        var x = left
        var depth = bar
        combo.patterns.forEachIndexed { index, id ->
            val name = combo.targetName(id, short = true)
            val prefix = if (index == 0) 0f else plus
            if (x > left && x + prefix + Hyperlink.centeredWidth(name) > right) {
                x = left
                depth += bar
            }
            if (prefix > 0f) {
                val rect = Rect(x, -height - depth, prefix, bar)
                cells += SheetCell(null, "+", "", rect, kind = SheetCellKind.Separator)
                x += prefix
            }
            val last = addLink(id, name, x, right - x, depth)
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
