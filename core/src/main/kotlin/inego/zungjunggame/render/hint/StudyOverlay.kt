package inego.zungjunggame.render.hint

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.engine.*
import inego.zungjunggame.engines.nn.WinningCombo
import inego.zungjunggame.platform.UiCursor
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.richtext.TileNotation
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
import kotlin.math.abs

/** One contiguous group of faces followed by optional text (and optional inline reference link). */
data class StudyFaces(val tiles: List<Int>, val after: String = "", val pageId: String? = null)

/** The same measured rows drive taps and painting, including reference links. */
data class StudyCell(
    val rect: Rect,
    val label: String,
    val pageId: String? = null,
    val tiles: List<Int> = emptyList(),
    val tileCounts: List<Int> = emptyList(),
    val faces: List<StudyFaces> = emptyList(),
    val ink: Color = AppPalette.ink,
    val transparent: Boolean = false,
    val translucent: Boolean = false,
)

/** Per-board position shared by the toolbar and all expanded study rows. */
class StudyPanel : ParkableChrome {
    private val park = ParkDrag()
    private var visible = emptyList<StudyCell>()
    private var stickyHover: Choice? = null
    private var stickyKey: Choice? = null
    override val parkChromeLabel = "study-panel"

    private fun clearSticky() {
        stickyHover = null
        stickyKey = null
    }

    fun clear() {
        visible = emptyList()
        clearSticky()
        park.cancel()
    }

    private fun resolveHover(hints: TableHintState, hover: Choice?): Choice? {
        val study = hints.study
        if (study == null || hints.ui is HintUi.Off) {
            clearSticky()
            return hover
        }
        val rec = study.recommendation
        if (rec != stickyKey || (stickyHover != null && stickyHover !in study.previews)) {
            clearSticky()
        }
        if (hover != null) {
            if (hover == rec) {
                clearSticky()
            } else {
                stickyHover = hover
                stickyKey = rec
            }
            return hover
        }
        return stickyHover
    }

    fun layout(
        hints: TableHintState, table: TableLayout, hover: Choice?, painting: Boolean = false,
        hintHit: HintButtonOverlay.Hit? = null, pointerX: Float = Float.NaN, pointerY: Float = Float.NaN,
    ): List<StudyCell> = layout(hints, table, hover, painting, hintHit, pointerX, pointerY) { Fonts.textWidth(Fonts.small, it) }

    internal fun layout(
        hints: TableHintState, table: TableLayout, hover: Choice?, painting: Boolean = false,
        hintHit: HintButtonOverlay.Hit? = null, pointerX: Float = Float.NaN, pointerY: Float = Float.NaN,
        measureLabel: (String) -> Float,
    ): List<StudyCell> {
        val effectiveHover = resolveHover(hints, hover)
        val cells = StudyOverlay.layout(hints, table, effectiveHover, hintHit = hintHit, measureLabel = measureLabel)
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

    fun blocksHover(x: Float, y: Float) = park.active || visible.any { it.rect.contains(x, y) }

    override fun hitsParkChrome(worldX: Float, worldY: Float) =
        visible.any { it.rect.contains(worldX, worldY) }

    override fun onParkPointerDown(worldX: Float, worldY: Float): Boolean {
        if (!hitsParkChrome(worldX, worldY)) return false
        park.begin(worldX, worldY)
        return true
    }

    override fun onParkPointerDrag(worldX: Float, worldY: Float) = park.drag(worldX, worldY)

    override fun onParkPointerUp(worldX: Float, worldY: Float): ParkRelease =
        if (park.release().moved) ParkRelease.Consumed else ParkRelease.Tap

    override fun cancelPark() = park.cancel()
}

object StudyOverlay {
    private val sides = listOf("Right", "Opposite", "Left")
    private fun actionName(c: Choice) = when (c.kind) {
        ChoiceKind.PromoteKong -> "Add kong"
        ChoiceKind.ConcealedKong -> "Concealed kong"
        else -> c.kind.name
    }

    private fun heading(
        label: String, c: Choice, coach: NeuralCoachDetails?, advanced: Boolean = false, showDanger: Boolean = true,
    ): Row {
        val action = actionName(c)
        val text = if (label.isEmpty()) action else "$label · $action"
        val tiles = when (c.kind) {
            ChoiceKind.Hu, ChoiceKind.Pass -> return Row(text)
            ChoiceKind.Chow -> List(3) { c.chowFirstTile() + it }
            ChoiceKind.Pung -> List(3) { c.tile() }
            ChoiceKind.Kong, ChoiceKind.PromoteKong, ChoiceKind.ConcealedKong -> List(4) { c.tile() }
            else -> listOf(c.tile())
        }
        val tier = if (showDanger && c.kind == ChoiceKind.Discard) coach?.danger?.get(c.tile()) else null
        val showTier = tier != null && (advanced || tier == Danger.Caution || tier == Danger.High)
        val tierLabel = when (tier) {
            Danger.Safe -> "Safe"
            Danger.Low -> "Low risk"
            Danger.Caution -> "Caution"
            Danger.High -> "High risk"
            null -> ""
        }
        return Row(text, faces = listOf(StudyFaces(tiles, if (showTier) "· $tierLabel" else "")))
    }

    private val openKinds = setOf(ChoiceKind.Chow, ChoiceKind.Pung, ChoiceKind.Kong, ChoiceKind.PromoteKong)

    private fun tileWord(n: Int) = if (n == 1) "tile" else "tiles"
    private fun pts(n: Int) = if (n == 1) "1 pt" else "$n pts"

    private fun inlineRow(
        head: Row, prefix: String, links: List<Pair<String, String>> = emptyList(),
        suffix: String = "", ink: Color = AppPalette.ink,
    ): Row {
        if (links.isEmpty()) {
            val full = listOf(prefix, suffix).filter { it.isNotEmpty() }.joinToString(" ")
            return if (head.faces.isNotEmpty()) {
                val last = head.faces.last()
                head.copy(
                    faces = head.faces.dropLast(1) + last.copy(after = if (last.after.isEmpty()) full else "${last.after} $full"),
                    ink = ink,
                )
            } else {
                Row(if (full.isEmpty()) head.text else "${head.text} $full", ink = ink)
            }
        }
        val inlineFaces = buildList {
            if (head.faces.isNotEmpty()) {
                addAll(head.faces.dropLast(1))
                val last = head.faces.last()
                add(last.copy(after = if (last.after.isEmpty()) prefix else "${last.after} $prefix"))
            } else {
                add(StudyFaces(emptyList(), prefix))
            }
            links.forEachIndexed { i, (name, id) ->
                if (i > 0) add(StudyFaces(emptyList(), "+"))
                add(StudyFaces(emptyList(), name, pageId = id))
            }
            if (suffix.isNotEmpty()) add(StudyFaces(emptyList(), suffix))
        }
        return Row(head.text, faces = inlineFaces, ink = ink)
    }

    private fun brokenShape(s: StudyState, alt: Choice): String? {
        if (alt.kind != ChoiceKind.Discard || s.hand.size != NUM_TILE_TYPES) return null
        val t = alt.tile()
        val c = s.hand[t]
        if (c == 3) return "breaks a triplet"
        if (c == 1 && t < 27) {
            val suit = t / 9
            val r = t % 9
            fun has(rank: Int) = rank in 0..8 && s.hand[suit * 9 + rank] > 0
            val leftSeq = has(r - 2) && has(r - 1) && !has(r - 3)
            val midSeq = has(r - 1) && has(r + 1) && !(has(r - 3) && has(r - 2)) && !(has(r + 2) && has(r + 3))
            val rightSeq = has(r + 1) && has(r + 2) && !has(r + 3)
            if (leftSeq || midSeq || rightSeq) return "breaks a sequence"
        }
        if (c == 2) {
            val partOfSeq = t < 27 && run {
                val suit = t / 9
                val r = t % 9
                fun has(rank: Int) = rank in 0..8 && s.hand[suit * 9 + rank] > 0
                (has(r - 2) && has(r - 1)) || (has(r - 1) && has(r + 1)) || (has(r + 1) && has(r + 2))
            }
            if (!partOfSeq) {
                val otherPair = s.hand.indices.any { it != t && s.hand[it] >= 2 }
                return if (otherPair) "breaks a pair" else "breaks your only pair"
            }
        }
        return null
    }

    private fun isNearTile(a: Int, b: Int): Boolean =
        a == b || (a < 27 && b < 27 && a / 9 == b / 9 && kotlin.math.abs(a % 9 - b % 9) <= 2)

    private fun splitAdjacent(s: StudyState, choice: Choice): List<Int>? {
        if (choice.kind != ChoiceKind.Discard || s.hand.size != NUM_TILE_TYPES) return null
        val t = choice.tile()
        if (t >= 27 || s.hand[t] != 1) return null
        val suit = t / 9
        val r = t % 9
        val hasLeft = r > 0 && s.hand[suit * 9 + r - 1] > 0 &&
            !(r >= 3 && s.hand[suit * 9 + r - 2] > 0 && s.hand[suit * 9 + r - 3] > 0)
        val hasRight = r < 8 && s.hand[suit * 9 + r + 1] > 0 &&
            !(r <= 5 && s.hand[suit * 9 + r + 2] > 0 && s.hand[suit * 9 + r + 3] > 0)
        return when {
            hasLeft && !hasRight -> listOf(t - 1, t)
            hasRight && !hasLeft -> listOf(t, t + 1)
            else -> null
        }
    }

    private fun inlineTiles(head: Row, prefix: String, tiles: List<Int>, suffix: String): Row {
        val inlineFaces = buildList {
            if (head.faces.isNotEmpty()) {
                addAll(head.faces.dropLast(1))
                val last = head.faces.last()
                add(last.copy(after = if (last.after.isEmpty()) prefix else "${last.after} $prefix"))
            } else {
                add(StudyFaces(emptyList(), prefix))
            }
            add(StudyFaces(tiles, suffix))
        }
        return Row(head.text, faces = inlineFaces, ink = head.ink)
    }

    private fun opponentThreatRow(
        head: Row, coach: NeuralCoachDetails?, tile: Int?,
        withCombo: (String) -> String, withoutCombo: (String) -> String, fallback: String,
        ink: Color = AppPalette.ink,
    ): Row {
        val seatIdx = tile?.let { coach?.wants?.get(it)?.firstOrNull() }
            ?: coach?.opponentThreats?.indexOfFirst { it == RelativeThreat.Higher }?.takeIf { it >= 0 }
            ?: coach?.readiness?.firstOrNull()
        val who = seatIdx?.let { sides[it] }
        val oppCombo = seatIdx?.let { coach?.opponentCombos?.getOrNull(it)?.firstOrNull { oc -> oc.combo.ids.isNotEmpty() }?.combo }
        val oppLinks = oppCombo?.links().orEmpty()
        val oppPts = oppCombo?.score?.takeIf { it > 0 }?.let { "(${pts(it)})" }.orEmpty()
        val prefix = when {
            who != null && oppLinks.isNotEmpty() -> withCombo(who)
            who != null -> withoutCombo(who)
            else -> fallback
        }
        return inlineRow(head, prefix, oppLinks, oppPts, ink)
    }

    private fun WinningCombo.links() = ids.map { id ->
        HandsTableText.patternName(id, honors.coerceAtLeast(1)) to id
    }

    private fun forecastRow(title: String, goal: StudyGoal?): Row {
        if (goal == null) return Row("Winning pattern and odds unavailable")
        val odds = goal.percent?.let(::formatChancePercent)
        val chance = if (odds == null) "chance unavailable" else "$odds chance"
        return inlineRow(Row(title), "·", goal.combo.links(), "(${pts(goal.combo.score)} · $chance)")
    }

    private fun alternativeForecast(alt: Choice, rec: Choice, coach: NeuralCoachDetails?): Row? {
        val goal = coach.scoringForecasts(alt).firstOrNull() ?: return null
        val chance = goal.percent
        val baseline = coach?.forecast?.actions?.get(rec)?.comboPercent(goal.combo)
        if (chance == null || baseline == null || baseline - chance < 3) {
            return forecastRow("Likeliest win", goal)
        }
        val drop = formatChancePercent(100 * (baseline - chance) / baseline)
        val odds = "${formatChancePercent(chance)} chance ($drop lower)"
        return inlineRow(Row(""), "", goal.combo.links(), "(${pts(goal.combo.score)}) · $odds")
    }

    private fun readyAlternative(
        head: Row, preview: StudyPreview, comparison: ReadyComparison, winPercent: Double?, goal: StudyGoal?,
    ): List<Row> {
        val first = inlineTiles(head, "— Stay ready for", preview.improving.keys.toList(), "(${preview.unseen} unseen)")
        val note = when (comparison) {
            ReadyComparison.ImmediateDanger -> "An opponent may win on your discard"
            ReadyComparison.LargeLoss -> "A big loss is more likely"
            ReadyComparison.HigherReturn -> winPercent?.let { "Better chance to win (${formatChancePercent(it)})" }
                ?: "Better chance to win"
            else -> ""
        }
        return buildList {
            add(first)
            if (note.isNotEmpty()) add(Row(note))
            add(forecastRow("Likeliest win", goal))
        }
    }

    /** Render the same rows as the table, spelling out tile sprites for diagnostics. */
    internal fun summaryText(
        s: StudyState, coach: NeuralCoachDetails?, choice: Choice, grade: OptionGrade?,
    ): String =
        gentleSummary(s, coach, choice, grade).joinToString(" / ") { row ->
            buildList {
                add(row.text)
                for (face in row.faces) {
                    addAll(face.tiles.map(TileNotation::token))
                    if (face.after.isNotEmpty()) add(face.after)
                }
            }.joinToString(" ")
        }

    private fun gentleSummary(
        s: StudyState, coach: NeuralCoachDetails?, hover: Choice?, knownGrade: OptionGrade? = null,
    ): List<Row> {
        val rec = s.recommendation ?: return emptyList()
        val recPreview = s.previews[rec]
        val readyAlternatives = s.readyHandSacrifice(coach)
        val readyAlt = hover?.takeIf { it in readyAlternatives }
        if (readyAlt != null) {
            return readyAlternative(heading("", readyAlt, coach), s.previews.getValue(readyAlt),
                readyAlternatives.getValue(readyAlt), coach?.forecast?.actions?.get(readyAlt)?.outcomes?.win,
                coach.scoringForecasts(readyAlt).firstOrNull())
        }
        if (readyAlternatives.isNotEmpty() && (hover == rec || hover !in s.previews)) {
            val head = heading("", rec, coach)
            val goal = coach.scoringForecasts(rec).firstOrNull()
            if (readyAlternatives.values.all { it == ReadyComparison.HigherReturn }) {
                val chance = coach?.forecast?.let { s.higherScoringCombo(it, readyAlternatives.keys) }
                val detail = if (chance == null) {
                    Row("Winning is less likely, but your average score may be higher.")
                } else {
                    val label = if (chance.percent < 5) "Long shot" else "Possible win"
                    val odds = "about ${formatChancePercent(chance.percent)}"
                    inlineRow(Row(label), "·", chance.combo.links(), "(${pts(chance.combo.score)} · $odds chance)")
                }
                return buildList {
                    add(inlineRow(head, "— Give up a ready hand to aim higher", ink = AppPalette.accent))
                    if (chance == null || chance.combo != goal?.combo) add(forecastRow("Likeliest win", goal))
                    add(detail)
                }
            }
            val threat = if (readyAlternatives.values.all { it.defensive })
                coach?.foldThreat(rec, readyAlternatives.keys) else null
            val (title, fallback) = when {
                readyAlternatives.values.any { !it.defensive } ->
                    "Gives up a ready hand" to "You’ll be ${steps(recPreview!!.shanten)} from ready."
                readyAlternatives.values.all { it == ReadyComparison.LargeLoss } ->
                    "Fold your ready hand to avoid a big loss" to "Staying ready makes a big loss more likely."
                else ->
                    "Fold your ready hand for safety" to "Staying ready risks giving an opponent the win."
            }
            val explanation = if (threat == null) Row(fallback) else {
                val estimate = "about ${formatChancePercent(threat.percent)}"
                Row(
                    "${sides[threat.seat]} may be waiting for",
                    faces = listOf(StudyFaces(listOf(threat.tile), "($estimate)")),
                )
            }
            return listOf(inlineRow(head, "— $title", ink = AppPalette.accent), explanation,
                forecastRow("Likeliest win", goal))
        }
        val alt = hover?.takeIf { it != rec && it in s.previews }
        if (alt != null) {
            val grade = knownGrade ?: gradeOptions(s, coach)[alt] ?: OptionGrade.Neutral
            val reason = gentleHoverRow(s, coach, alt, rec, recPreview, grade)
            val showForecast = reason.needsScoringForecast || (alt.kind == ChoiceKind.Pass && rec.kind in openKinds)
            return if (showForecast) listOfNotNull(reason, alternativeForecast(alt, rec, coach)) else listOf(reason)
        }
        return buildList {
            val forecast = coach.scoringForecasts(rec).firstOrNull()
            val topCombo = s.goal(coach)?.combo
            val patternLinks = topCombo?.links().orEmpty()
            val score = topCombo?.score?.takeIf { it > 0 }?.let(::pts)
            val chance = forecast?.percent?.takeIf { recPreview?.win == null }?.let { "${formatChancePercent(it)} chance" }
            val ptsLabel = listOfNotNull(score, chance).joinToString(" · ").let { if (it.isEmpty()) "" else "($it)" }
            val head = heading("", rec, coach, advanced = false, showDanger = false)
            if (patternLinks.isNotEmpty()) {
                val prefix = when {
                    recPreview?.win != null -> "—"
                    recPreview != null && recPreview.shanten == 0 -> "— ready for"
                    else -> "— aiming for"
                }
                if (recPreview?.shanten == 0) {
                    add(if (recPreview.improving.isEmpty()) inlineRow(head, "— Ready shape · no scoring waits")
                        else inlineTiles(head, prefix, recPreview.improving.keys.toList(), ""))
                    add(forecastRow("Likeliest win", forecast))
                } else {
                    add(inlineRow(head, prefix, patternLinks, ptsLabel, AppPalette.accent))
                }
            } else {
                val note = when {
                    recPreview?.win != null -> pts(recPreview.win.totalScore)
                    recPreview != null && recPreview.shanten == 0 -> "ready · ${recPreview.unseen} winning ${tileWord(recPreview.unseen)}"
                    recPreview != null && recPreview.shanten > 0 -> readiness(recPreview)
                    rec.kind == ChoiceKind.Pass -> "keeps your hand flexible"
                    else -> "recommended"
                }
                add(inlineRow(head, "— $note", ink = AppPalette.accent))
                if (recPreview != null && recPreview.shanten >= 0) add(forecastRow("Likeliest win", forecast))
            }
            val recDanger = if (rec.kind == ChoiceKind.Discard) coach?.danger?.get(rec.tile()) else null
            if (recDanger == Danger.Caution || recDanger == Danger.High) {
                val tag = if (recDanger == Danger.High) "High risk:" else "Caution:"
                add(opponentThreatRow(
                    Row(tag), coach, rec.tile(),
                    withCombo = { "$it may want this for" },
                    withoutCombo = { "$it may want this" },
                    fallback = "an opponent may want this tile",
                    ink = AppPalette.warningInk,
                ))
            }
        }
    }

    private fun gentleHoverRow(
        s: StudyState, coach: NeuralCoachDetails?, alt: Choice, rec: Choice,
        recPreview: StudyPreview?, grade: OptionGrade,
    ): Row {
            val altPreview = s.previews[alt]
            val delta = coach?.forecast?.points(alt, rec)
            val altDanger = if (alt.kind == ChoiceKind.Discard) coach?.danger?.get(alt.tile()) else null
            val head = heading("", alt, coach, advanced = false)
            if (altDanger == Danger.High || altDanger == Danger.Caution) {
                return opponentThreatRow(
                    head, coach, alt.tile(),
                    withCombo = { "— $it may want this for" },
                    withoutCombo = { "— $it may want this" },
                    fallback = "— risky discard",
                    ink = AppPalette.warningInk,
                )
            }
            if (recPreview?.win != null) {
                return inlineRow(head, "— passes up a win now", ink = AppPalette.warningInk)
            }
            if (altPreview?.win != null) {
                return inlineRow(head, "— takes ${altPreview.win.totalScore} pts now, passing aims higher")
            }
            val shape = brokenShape(s, alt)
            if (recPreview != null && altPreview != null && altPreview.shanten > recPreview.shanten) {
                val base = if (recPreview.shanten == 0) "breaks your ready hand"
                else "${steps(altPreview.shanten - recPreview.shanten)} farther from ready"
                return (when {
                    shape != null && recPreview.shanten > 0 -> inlineRow(head, "— $shape · $base")
                    else -> inlineRow(head, "— $base")
                }).copy(needsScoringForecast = true)
            }
            if (recPreview != null && altPreview != null && recPreview.shanten == 0 && altPreview.shanten == 0) {
                if (recPreview.unseen > 0 && altPreview.unseen == 0) {
                    return inlineRow(head, "— leaves no scoring winning tiles")
                }
                val fewer = recPreview.unseen - altPreview.unseen
                val recMax = recPreview.waits.maxOfOrNull { it.score } ?: 0
                val altMax = altPreview.waits.maxOfOrNull { it.score } ?: 0
                if (fewer > 0 && altMax < recMax) {
                    return inlineRow(head, "— $fewer fewer winning ${tileWord(fewer)} · lower score")
                }
                if (fewer > 0) {
                    val lostWaits = recPreview.improving.keys.filter { it !in altPreview.improving }
                    val pureSubset = altPreview.improving.keys.all { it in recPreview.improving }
                    if (pureSubset && lostWaits.size in 1..3) {
                        return inlineTiles(head, "— gives up winning on", lostWaits, "")
                    }
                    return inlineRow(head, "— $fewer fewer winning ${tileWord(fewer)}")
                }
                if (altMax < recMax) {
                    return inlineRow(head, "— lower-scoring waits (up to ${pts(altMax)})")
                }
            }
            if (recPreview != null && altPreview != null && altPreview.shanten == recPreview.shanten && altPreview.unseen < recPreview.unseen) {
                val fewer = recPreview.unseen - altPreview.unseen
                val goal = if (recPreview.shanten == 1) "to become ready" else "to build sets"
                val ratio = fewer.toFloat() / recPreview.unseen.coerceAtLeast(1)
                val pace = when {
                    fewer >= 12 || ratio >= 0.35f -> "far fewer draws $goal"
                    fewer >= 5 || ratio >= 0.15f -> "fewer draws $goal"
                    else -> "slightly fewer draws $goal"
                }
                val lostTypes = recPreview.improving.keys
                    .filter { it !in altPreview.improving }
                    .sortedByDescending { recPreview.improving[it] ?: 0 }
                val allDirect = alt.kind == ChoiceKind.Discard && lostTypes.isNotEmpty() &&
                    lostTypes.all { isNearTile(it, alt.tile()) }
                val split = if (rec.kind == ChoiceKind.Discard && splitAdjacent(s, rec) == null) {
                    splitAdjacent(s, alt)
                } else null
                return (when {
                    shape != null -> inlineRow(head, "— $shape · $pace")
                    allDirect && lostTypes.size in 1..3 -> {
                        val drawWord = if (lostTypes.size == 1) "draw" else "draws"
                        inlineTiles(head, "— loses $drawWord", lostTypes, goal)
                    }
                    split != null -> inlineTiles(head, "— breaks", split, "· $pace")
                    else -> inlineRow(head, "— $pace")
                }).copy(needsScoringForecast = recPreview.shanten == 1)
            }
            val altOut = coach?.forecast?.actions?.get(alt)?.outcomes
            val recOut = coach?.forecast?.actions?.get(rec)?.outcomes
            val recDanger = if (rec.kind == ChoiceKind.Discard) coach?.danger?.get(rec.tile()) else null
            val tile = alt.takeIf { it.kind == ChoiceKind.Discard }?.tile()
            if (altOut != null && recOut != null && altOut.largeLoss - recOut.largeLoss >= 2) {
                return opponentThreatRow(
                    head, coach, tile,
                    withCombo = { "— riskier: $it may aim for" },
                    withoutCombo = { "— riskier against $it" },
                    fallback = "— riskier move",
                )
            }
            if (altDanger == Danger.Low && recDanger == Danger.Safe && (delta == null || delta <= -1.0)) {
                return opponentThreatRow(
                    head, coach, tile,
                    withCombo = { "— slightly riskier: $it may want this for" },
                    withoutCombo = { "— slightly riskier against $it" },
                    fallback = "— slightly riskier discard",
                )
            }
            val movesCloser = altPreview != null && recPreview != null && altPreview.shanten < recPreview.shanten &&
                delta != null && delta <= -1.0
            val lowerWin = altOut != null && recOut != null && recOut.win - altOut.win >= 3
            val reason = when {
                lowerWin ->
                    "lower chance to win"
                alt.kind in openKinds && rec.kind == ChoiceKind.Pass -> {
                    val alreadyOpen = PatternIds.CONCEALED_HAND in s.excluded
                    val faster = altPreview != null && recPreview != null && altPreview.shanten < recPreview.shanten
                    val breaksOnlyPair = alt.kind == ChoiceKind.Chow && s.hand.size == NUM_TILE_TYPES && run {
                        val f = alt.chowFirstTile()
                        val onlyPair = s.hand.indices.singleOrNull { s.hand[it] >= 2 }
                        onlyPair != null && onlyPair in f..(f + 2) && s.hand[onlyPair] == 2 && (f..(f + 2)).any { s.hand[it] == 0 }
                    }
                    when {
                        faster && breaksOnlyPair -> "completes a set, but breaks your only pair"
                        faster && !alreadyOpen -> "completes a set, but gives up a concealed hand"
                        faster && delta != null && delta <= -1.5 -> "completes a set, but locks your hand for less"
                        faster -> "completes a set, but leaves fewer tiles to maneuver"
                        alreadyOpen -> "locks in a set without moving closer"
                        else -> "opens your hand without moving closer"
                    }
                }
                alt.kind == ChoiceKind.Pass && rec.kind in openKinds ->
                    "misses a useful claim"
                movesCloser ->
                    return inlineRow(head, "— closer to ready, with a lower average return").copy(needsScoringForecast = true)
                altPreview != null && recPreview != null && altPreview.unseen > recPreview.unseen &&
                    delta != null && delta <= -1.0 ->
                    "more draws, but lower-scoring"
                delta != null && delta <= -1.5 ->
                    "leads to a lower-scoring hand"
                grade == OptionGrade.Close ->
                    "close alternative"
                alt.kind == ChoiceKind.Discard ->
                    "less preferred discard"
                else ->
                    "less preferred option"
            }
            return inlineRow(head, "— $reason")
    }

    /**
     * Classify each legal choice into a scannable [OptionGrade] using the exact
     * same signals as [gentleHoverRow], keeping ordinary keeper discards quiet.
     */
    fun optionGrades(hints: TableHintState): Map<Choice, OptionGrade> {
        val s = hints.study ?: return emptyMap()
        if (hints.ui is HintUi.Off) return emptyMap()
        return gradeOptions(s, hints.coach)
    }

    private fun gradeOptions(s: StudyState, coach: NeuralCoachDetails?): Map<Choice, OptionGrade> {
        val rec = s.recommendation ?: return emptyMap()
        val recPreview = s.previews[rec]
        val recOut = coach?.forecast?.actions?.get(rec)?.outcomes
        val recLogit = coach?.forecast?.actions?.get(rec)?.policyLogit
        val recDanger = if (rec.kind == ChoiceKind.Discard) coach?.danger?.get(rec.tile()) else null
        val isClaimDecision = rec.kind != ChoiceKind.Discard
        val readyAlternatives = s.readyHandSacrifice(coach)
        val out = LinkedHashMap<Choice, OptionGrade>(s.previews.size)
        val closeCandidates = ArrayList<Pair<Choice, Float>>()
        for (choice in s.previews.keys) {
            if (choice == rec) {
                out[choice] = OptionGrade.Recommended
                continue
            }
            val altPreview = s.previews[choice]
            val delta = coach?.forecast?.points(choice, rec)
            val altOut = coach?.forecast?.actions?.get(choice)?.outcomes
            val altLogit = coach?.forecast?.actions?.get(choice)?.policyLogit
            val altDanger = if (choice.kind == ChoiceKind.Discard) coach?.danger?.get(choice.tile()) else null

            // 1. High danger or skipping a winning Hu -> Avoid (red)
            if (altDanger == Danger.High || recPreview?.win != null) {
                out[choice] = OptionGrade.Avoid
                continue
            }
            // 2. Direct Caution danger -> Caution (amber)
            if (altDanger == Danger.Caution) {
                out[choice] = OptionGrade.Caution
                continue
            }
            if (choice in readyAlternatives) {
                out[choice] = if (readyAlternatives.getValue(choice).defensive) OptionGrade.Caution else OptionGrade.Neutral
                continue
            }
            val shape = brokenShape(s, choice)
            val largeLossJump = altOut != null && recOut != null && altOut.largeLoss - recOut.largeLoss >= 2
            // 3. Non-obvious offensive traps (claims + tenpai ready-wait traps only;
            // unready keeper discards stay quiet so similar hand-breaking tiles match).
            if (isClaimDecision) {
                val badClaim = largeLossJump ||
                    (choice.kind == ChoiceKind.Pass && rec.kind in openKinds) ||
                    (choice.kind in openKinds && rec.kind == ChoiceKind.Pass && delta != null && delta <= -1.5)
                if (badClaim) {
                    out[choice] = OptionGrade.Caution
                    continue
                }
            } else if (recPreview != null && altPreview != null && recPreview.shanten == 0 && altPreview.shanten == 0) {
                val recMax = recPreview.waits.maxOfOrNull { it.score } ?: 0
                val altMax = altPreview.waits.maxOfOrNull { it.score } ?: 0
                val readyTrap = (recPreview.unseen > 0 && altPreview.unseen == 0) ||
                    (recMax - altMax >= 5)
                if (readyTrap) {
                    out[choice] = OptionGrade.Caution
                    continue
                }
            }
            // 4. Close alternative check (1-to-1 with gentleHoverRow)
            val worsensShanten = recPreview != null && altPreview != null && altPreview.shanten > recPreview.shanten
            val losesReadyWaits = recPreview != null && altPreview != null &&
                recPreview.shanten == 0 && altPreview.shanten == 0 && altPreview.unseen < recPreview.unseen
            val losesDraws = recPreview != null && altPreview != null &&
                altPreview.shanten == recPreview.shanten && altPreview.unseen < recPreview.unseen
            val lowerWin = altOut != null && recOut != null && recOut.win - altOut.win >= 3
            val slightRisk = altDanger == Danger.Low && recDanger == Danger.Safe && (delta == null || delta <= -1.0)
            val lowerScore = delta != null && delta <= -1.5
            val fasterButLower = altPreview != null && recPreview != null &&
                (altPreview.shanten < recPreview.shanten || altPreview.unseen > recPreview.unseen) &&
                delta != null && delta <= -1.0
            val takesEarlyWin = altPreview?.win != null
            val policySupported = recLogit == null || altLogit == null ||
                kotlin.math.exp((altLogit - recLogit).toDouble()) >= 0.10

            if (!worsensShanten && !losesReadyWaits && !losesDraws && !lowerWin && !slightRisk &&
                !lowerScore && !fasterButLower && !largeLossJump && !takesEarlyWin &&
                shape == null && policySupported
            ) {
                closeCandidates += choice to (altLogit ?: 0f)
            } else {
                out[choice] = OptionGrade.Neutral
            }
        }
        // Cap close alternatives to the top 3 by policy logit so the hand stays scannable.
        closeCandidates.sortByDescending { it.second }
        closeCandidates.forEachIndexed { idx, (choice, _) ->
            out[choice] = if (idx < 3) OptionGrade.Close else OptionGrade.Neutral
        }
        return out
    }

    private data class Row(
        val text: String,
        val link: String? = null,
        val tiles: List<Int> = emptyList(),
        val tileCounts: List<Int> = emptyList(),
        val faces: List<StudyFaces> = emptyList(),
        val ink: Color = AppPalette.ink,
        val needsScoringForecast: Boolean = false,
    )

    private fun steps(n: Int) = if (n == 1) "1 step" else "$n steps"

    private fun readiness(p: StudyPreview) = when (p.shanten) {
        -1 -> "Complete shape"
        0 -> if (p.improving.isEmpty()) "Ready shape" else "Ready"
        else -> "${steps(p.shanten)} from ready"
    }

    fun layout(
        hints: TableHintState, table: TableLayout, hover: Choice?, hintHit: HintButtonOverlay.Hit? = null,
    ): List<StudyCell> =
        layout(hints, table, hover, hintHit) { Fonts.textWidth(Fonts.small, it) }

    internal fun layout(
        hints: TableHintState, table: TableLayout, hover: Choice?, hintHit: HintButtonOverlay.Hit? = null,
        measureLabel: (String) -> Float,
    ): List<StudyCell> {
        val s = hints.study ?: return emptyList()
        if (hints.ui is HintUi.Off) return emptyList()
        val bounds = table.parkBounds
        val maxCardW = minOf(bounds.width * 0.94f, Fonts.px(640f))
        val top = bounds.top - minOf(bounds.height * 0.13f, table.edgeInsetOpposite + table.handH)
        val summaries = gentleSummary(s, hints.coach, hover)
        val padX = Fonts.px(14f)
        val segGap = Fonts.px(5f)
        fun rowHeightFor(summary: Row): Float {
            val hasTileSprites = summary.tiles.isNotEmpty() || summary.faces.any { it.tiles.isNotEmpty() }
            return if (hasTileSprites) {
                minOf(Fonts.px(40f), bounds.height * 0.095f)
            } else {
                minOf(Fonts.px(28f), bounds.height * 0.065f)
            }
        }
        fun contentWidthFor(summary: Row, rowH: Float): Float {
            var totalW = measureLabel(summary.text)
            if (summary.faces.isNotEmpty()) {
                val tileW = rowH * 0.84f * 0.75f
                for (group in summary.faces) {
                    if (group.tiles.isNotEmpty()) totalW += segGap + tileW * group.tiles.size
                    if (group.after.isNotEmpty()) totalW += segGap + measureLabel(group.after)
                }
            }
            return totalW
        }
        val rowHeights = summaries.map(::rowHeightFor)
        val naturalW = summaries.mapIndexed { idx, summary ->
            padX * 2f + contentWidthFor(summary, rowHeights[idx])
        }.maxOrNull() ?: (padX * 2f)
        val cardW = minOf(maxCardW, naturalW)
        val cardX = bounds.centerX - cardW / 2
        val cells = mutableListOf<StudyCell>()
        var curTop = top
        summaries.forEachIndexed { idx, summary ->
            val rowH = rowHeights[idx]
            val cardRect = Rect(cardX, curTop - rowH, cardW, rowH)
            curTop -= rowH
            val barCell = StudyCell(
                cardRect, summary.text, pageId = summary.link, tiles = summary.tiles,
                tileCounts = summary.tileCounts, faces = summary.faces, ink = summary.ink,
                translucent = true,
            )
            cells += barCell
            if (summary.faces.any { it.pageId != null }) {
                val tileH = cardRect.height * 0.84f
                val tileW = tileH * 0.75f
                val labelW = measureLabel(barCell.label)
                var totalW = labelW
                for (group in barCell.faces) {
                    if (group.tiles.isNotEmpty()) totalW += segGap + tileW * group.tiles.size
                    if (group.after.isNotEmpty()) totalW += segGap + measureLabel(group.after)
                }
                val scale = minOf(1f, cardRect.width * 0.96f / totalW.coerceAtLeast(1f))
                var cursor = cardRect.centerX - totalW * scale / 2 + labelW * scale
                for (group in barCell.faces) {
                    if (group.tiles.isNotEmpty()) cursor += (segGap + tileW * group.tiles.size) * scale
                    if (group.after.isNotEmpty()) {
                        cursor += segGap * scale
                        val segW = measureLabel(group.after) * scale
                        if (group.pageId != null) {
                            cells += StudyCell(
                                Rect(cursor, cardRect.bottom, segW, cardRect.height),
                                group.after, pageId = group.pageId, transparent = true,
                            )
                        }
                        cursor += segW
                    }
                }
            }
        }
        return cells
    }

    private fun drawFaces(batch: SpriteBatch, drawer: TileDrawer, cell: StudyCell, px: Float, py: Float) {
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
                    val segW = Fonts.textWidth(font, group.after)
                    val segInk = if (group.pageId != null) {
                        val segHover = px in x..(x + segW) && py in r.bottom..r.top
                        if (segHover) Color.WHITE else AppPalette.infoInkSoft
                    } else {
                        cell.ink
                    }
                    Fonts.drawText(batch, font, group.after, x, baseline, segInk)
                    x += segW
                }
            }
        }
    }

    fun draw(batch: SpriteBatch, chip: UiChip, drawer: TileDrawer, cells: List<StudyCell>, px: Float, py: Float) {
        var overLink = false
        for (cell in cells) {
            if (cell.pageId != null && cell.rect.contains(px, py)) overLink = true
            if (cell.transparent) continue
            val r = cell.rect
            val hover = cell.pageId != null && r.contains(px, py)
            val fill = when {
                hover -> AppPalette.plateHover
                cell.translucent -> AppPalette.tint(AppPalette.panelDeep, 0.76f)
                else -> AppPalette.panelDeep
            }
            chip.drawChrome(batch, r.left, r.bottom, r.width, r.height, fill, AppPalette.rimFaint, 1f, 0f, 0f)
            val font = Fonts.small
            if (cell.faces.isNotEmpty()) {
                drawFaces(batch, drawer, cell, px, py)
                continue
            }
            val text = cell.label
            val w = Fonts.textWidth(font, text)
            val available = r.width * if (cell.tiles.isEmpty()) 0.94f else 0.29f
            val scale = minOf(1f, available / w.coerceAtLeast(1f), r.height * 0.62f / font.capHeight)
            val ink = if (cell.pageId != null) AppPalette.infoInkSoft else cell.ink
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
        UiCursor.overLink(overLink)
    }
}
