package inego.zungjunggame.render.hint

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.engine.*
import inego.zungjunggame.engines.nn.WinningCombo
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.platform.UiCursor
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.fonts.LineBreaker
import inego.zungjunggame.render.richtext.Inline
import inego.zungjunggame.render.richtext.RichMarkupParser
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
import kotlin.math.roundToInt

/** A measured run relative to its card, so parking moves text and tiles together. */
data class StudyRun(
    val bounds: Rect,
    val tiles: List<Int>,
    val after: String,
    val pageId: String?,
    val scale: Float,
)

/** A summary card or a link hit region within it. */
data class StudyCell(
    val rect: Rect,
    val faces: List<StudyRun> = emptyList(),
    val ink: Color = AppPalette.ink,
    val pageId: String? = null,
)

/** Per-board position shared by the toolbar and all expanded study rows. */
class StudyPanel : ParkableChrome {
    private val park = ParkDrag()
    private var visible = emptyList<StudyCell>()
    private var stickyHover: Choice? = null
    private var stickyKey: Choice? = null
    override val parkChromeLabel: String get() = PARK_LABEL

    /** Restore a persisted parked offset from `ui.prefs`. Clamped on the next [layout]. */
    fun setPark(x: Float, y: Float) {
        park.setPark(x, y)
    }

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

    override fun onParkPointerUp(worldX: Float, worldY: Float): ParkRelease {
        if (!park.release().moved) return ParkRelease.Tap
        return ParkRelease(
            consumed = true,
            parkChromeLabel = PARK_LABEL,
            parkX = park.parkX,
            parkY = park.parkY,
        )
    }

    override fun cancelPark() = park.cancel()

    companion object {
        /** Stable identity of this block for [ParkableChrome.parkChromeLabel]. */
        const val PARK_LABEL = "study-panel"
    }
}

object StudyOverlay {
    private val sideKeys = listOf("seat.right", "seat.opposite", "seat.left")
    private fun sideName(index: Int) = L10n.get(sideKeys[index])

    private fun actionName(c: Choice) = when (c.kind) {
        ChoiceKind.Pass -> L10n.get("claim.pass")
        ChoiceKind.Keep -> L10n.get("claim.keep")
        ChoiceKind.Hu -> L10n.get("claim.hu")
        ChoiceKind.Chow -> L10n.get("claim.chow")
        ChoiceKind.Pung -> L10n.get("claim.pung")
        ChoiceKind.Kong -> L10n.get("claim.kong")
        ChoiceKind.Discard -> L10n.get("study.action.discard")
        ChoiceKind.PromoteKong -> L10n.get("study.action.promote_kong")
        ChoiceKind.ConcealedKong -> L10n.get("study.action.concealed_kong")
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
        val risk = tier?.takeIf { showTier }?.let { discardRiskLabel(it, coach?.dealInPercent?.get(c.tile())) }
        return Row(text, faces = listOf(StudyFaces(tiles, risk?.let { "· $it" }.orEmpty())))
    }

    private fun discardRiskLabel(tier: Danger, percent: Double?): String {
        val label = when (tier) {
            Danger.Safe -> L10n.get("study.danger.safe")
            Danger.Low -> L10n.get("study.danger.low")
            Danger.Caution -> L10n.get("study.danger.caution")
            Danger.High -> L10n.get("study.danger.high")
        }
        return if (percent == null) label else "$label (${formatChancePercent(percent)})"
    }

    private val openKinds = setOf(ChoiceKind.Chow, ChoiceKind.Pung, ChoiceKind.Kong, ChoiceKind.PromoteKong)

    private fun pts(n: Int) = if (n == 1) L10n.get("study.pts_one") else L10n.format("study.pts_many", n)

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
        if (c == 3) return L10n.get("study.broken.triplet")
        if (c == 1 && t < 27) {
            val suit = t / 9
            val r = t % 9
            fun has(rank: Int) = rank in 0..8 && s.hand[suit * 9 + rank] > 0
            val leftSeq = has(r - 2) && has(r - 1) && !has(r - 3)
            val midSeq = has(r - 1) && has(r + 1) && !(has(r - 3) && has(r - 2)) && !(has(r + 2) && has(r + 3))
            val rightSeq = has(r + 1) && has(r + 2) && !has(r + 3)
            if (leftSeq || midSeq || rightSeq) return L10n.get("study.broken.sequence")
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
                return L10n.get(if (otherPair) "study.broken.pair" else "study.broken.only_pair")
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
        head: Row, coach: NeuralCoachDetails?, tile: Int,
        withSeat: (String) -> String, fallback: String, withCombo: ((String) -> String)? = null,
        ink: Color = AppPalette.ink,
    ): Row {
        val threat = coach?.discardThreat(tile)
        val combo = threat?.combo
        if (threat != null && combo != null && withCombo != null) {
            return inlineRow(head, withCombo(sideName(threat.seat)), combo.links(), "(${pts(combo.score)})", ink)
        }
        val label = threat?.let { withSeat(sideName(it.seat)) } ?: fallback
        val score = threat?.exactScore?.let { " (${pts(it)})" }.orEmpty()
        return inlineRow(head, label + score, ink = ink)
    }

    private fun WinningCombo.links() = ids.map { id ->
        HandsTableText.shortPatternName(id, honors.coerceAtLeast(1)) to id
    }

    private const val LONG_SHOT_PERCENT = 5.0

    private fun winEstimate(win: Double): String =
        if (win < MIN_FORECAST_PERCENT) L10n.get("study.forecast.unlikely")
        else L10n.format("study.forecast.estimated_win", formatChancePercent(win))

    private fun StudyGoal?.summaryLabel(defaultKey: String): String =
        L10n.get(if (this?.percent != null && percent < LONG_SHOT_PERCENT) "study.sacrifice.long_shot" else defaultKey)

    private fun forecastRow(goal: StudyGoal?, win: Double?): Row {
        if (win != null && (goal?.percent ?: win) < MIN_FORECAST_PERCENT) return Row(winEstimate(win))
        val title = goal.summaryLabel("study.forecast.likeliest_win")
        if (goal == null) return Row(L10n.get("study.forecast.unavailable"))
        val odds = goal.percent?.let(::formatChancePercent)
        val chance = if (odds == null) L10n.get("study.forecast.chance_unavailable") else L10n.format("study.forecast.chance", odds)
        return inlineRow(Row(title), "·", goal.combo.links(), "(${pts(goal.combo.score)} · $chance)")
    }

    private fun alternativeForecast(alt: Choice, rec: Choice, coach: NeuralCoachDetails?): Row? {
        val goal = coach.scoringForecasts(alt).firstOrNull() ?: return null
        val chance = goal.percent
        val win = coach?.forecast?.actions?.get(alt)?.outcomes?.win
        val baseline = coach?.forecast?.actions?.get(rec)?.comboPercent(goal.combo)
        if (chance == null || chance < MIN_FORECAST_PERCENT || baseline == null || baseline - chance < 3) {
            return forecastRow(goal, win)
        }
        val drop = formatChancePercent(100 * (baseline - chance) / baseline)
        val odds = L10n.format("study.forecast.chance_lower", formatChancePercent(chance), drop)
        return inlineRow(Row(""), "", goal.combo.links(), "(${pts(goal.combo.score)}) · $odds")
    }

    private fun readySummary(head: Row, preview: StudyPreview, goal: StudyGoal?, win: Double?): Row {
        if (preview.improving.isNotEmpty() && win != null && win < MIN_FORECAST_PERCENT) {
            return inlineRow(head, "— ${winEstimate(win)}")
        }
        val waits = readyHeading(head, preview, L10n.get("study.rec.ready_for"))
        if (preview.waits.isEmpty()) return waits
        val combo = goal?.takeUnless { it.percent != null && it.percent < MIN_FORECAST_PERCENT }?.combo ?: return waits
        return inlineRow(waits, "·", combo.links(), "(${pts(combo.score)})")
    }

    private fun readyHeading(head: Row, preview: StudyPreview, prefix: String): Row {
        if (preview.improving.isEmpty()) {
            val key = if (preview.waits.isEmpty()) "study.rec.no_winning_tiles" else "study.rec.patternless"
            return inlineRow(head, L10n.get(key))
        }
        return inlineTiles(head, prefix, preview.improving.keys.toList(), L10n.format("study.ready_alt.unseen", preview.unseen))
    }

    private fun readyAlternative(
        head: Row, preview: StudyPreview, comparison: ReadyComparison, winPercent: Double?, goal: StudyGoal?,
    ): List<Row> {
        if (winPercent != null && winPercent < MIN_FORECAST_PERCENT) {
            return listOf(inlineRow(head, "— ${winEstimate(winPercent)}"))
        }
        val first = readyHeading(head, preview, L10n.get("study.ready_alt.stay_ready_for"))
        val note = when (comparison) {
            ReadyComparison.ImmediateDanger -> L10n.get("study.ready_alt.immediate_danger")
            ReadyComparison.LargeLoss -> L10n.get("study.ready_alt.large_loss")
            ReadyComparison.HigherReturn -> winPercent?.let { L10n.format("study.ready_alt.better_chance_pct", formatChancePercent(it)) }
                ?: L10n.get("study.ready_alt.better_chance")
            else -> ""
        }
        return buildList {
            add(first)
            if (goal?.percent != null && goal.percent < MIN_FORECAST_PERCENT) {
                if (winPercent != null && comparison != ReadyComparison.HigherReturn) add(Row(winEstimate(winPercent)))
            } else if (goal != null) {
                add(inlineRow(Row(goal.summaryLabel("study.forecast.likeliest_win")), "·", goal.combo.links(), "(${pts(goal.combo.score)})"))
            }
            if (note.isNotEmpty()) add(Row(note))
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

    private fun higherPayoffRow(chance: ScoringChance?): Row = when {
        chance == null -> Row(L10n.get("study.sacrifice.less_likely_higher_avg"))
        chance.percent == null -> inlineRow(
            Row(L10n.get("study.sacrifice.possible_win")), "·", chance.combo.links(), "(${pts(chance.combo.score)})",
        )
        else -> {
            val label = L10n.get(if (chance.percent < LONG_SHOT_PERCENT) "study.sacrifice.long_shot" else "study.sacrifice.possible_win")
            val odds = L10n.format("study.sacrifice.about_chance", formatChancePercent(chance.percent))
            inlineRow(Row(label), "·", chance.combo.links(), "(${pts(chance.combo.score)} · ${L10n.format("study.forecast.chance", odds)})")
        }
    }

    private fun recommendedNote(rec: Choice, recPreview: StudyPreview?): String = when {
        recPreview?.win != null -> pts(recPreview.win.totalScore)
        recPreview != null && recPreview.shanten > 0 -> readiness(recPreview)
        rec.kind == ChoiceKind.Pass -> L10n.get("study.rec.keeps_flexible")
        else -> L10n.get("study.rec.recommended")
    }

    private fun recommendedDangerRow(rec: Choice, coach: NeuralCoachDetails?): Row? {
        val recDanger = if (rec.kind == ChoiceKind.Discard) coach?.danger?.get(rec.tile()) else null
        if (recDanger != Danger.Caution && recDanger != Danger.High) return null
        val tag = discardRiskLabel(recDanger, coach?.dealInPercent?.get(rec.tile()))
        return opponentThreatRow(
            Row("$tag ·"), coach, rec.tile(),
            withSeat = { L10n.format("study.threat.may_want", it) },
            withCombo = { L10n.format("study.threat.may_want_for", it) },
            fallback = L10n.get("study.threat.opponent_may_want"),
            ink = AppPalette.warningInk,
        )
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
        val alt = hover?.takeIf { it != rec && it in s.previews }
        if (alt != null) {
            readyDiscardComparison(alt, rec, s.previews[alt], recPreview, coach)?.let { return it }
            val grade = knownGrade ?: gradeOptions(s, coach)[alt] ?: OptionGrade.Neutral
            val reason = gentleHoverRow(s, coach, alt, rec, recPreview, grade)
            val showForecast = reason.needsScoringForecast || (alt.kind == ChoiceKind.Pass && rec.kind in openKinds)
            return if (showForecast) listOfNotNull(reason, alternativeForecast(alt, rec, coach)) else listOf(reason)
        }
        val forecast = coach.scoringForecasts(rec).firstOrNull()
        val win = coach?.forecast?.actions?.get(rec)?.outcomes?.win
        val head = heading("", rec, coach, advanced = false, showDanger = false)
        when (val tradeoff = s.recommendationTradeoff(coach)) {
            is RecommendationTradeoff.SkippedWin -> return buildList {
                add(inlineRow(head, L10n.format("study.sacrifice.pass_win", pts(tradeoff.winDetails.totalScore)), ink = AppPalette.accent))
                add(higherPayoffRow(tradeoff.payoff))
                if (win != null) add(Row(winEstimate(win)))
                recommendedDangerRow(rec, coach)?.let(::add)
            }
            is RecommendationTradeoff.ReadySacrifice -> {
                val dangerHead = heading("", rec, coach)
                if (tradeoff.alternatives.values.all { it == ReadyComparison.HigherReturn }) {
                    return buildList {
                        add(inlineRow(dangerHead, L10n.get("study.sacrifice.aim_higher"), ink = AppPalette.accent))
                        if (tradeoff.payoff == null || tradeoff.payoff.combo != forecast?.combo) add(forecastRow(forecast, win))
                        add(higherPayoffRow(tradeoff.payoff))
                    }
                }
                val (title, fallback) = when {
                    tradeoff.alternatives.values.any { !it.defensive } ->
                        L10n.get("study.sacrifice.gives_up") to L10n.format("study.sacrifice.steps_from_ready", steps(recPreview!!.shanten))
                    tradeoff.alternatives.values.all { it == ReadyComparison.LargeLoss } ->
                        L10n.get("study.sacrifice.fold_big_loss") to L10n.get("study.sacrifice.fold_big_loss_detail")
                    else ->
                        L10n.get("study.sacrifice.fold_safety") to L10n.get("study.sacrifice.fold_safety_detail")
                }
                val threat = tradeoff.foldThreat
                val explanation = if (threat == null) Row(fallback) else {
                    val estimate = L10n.format("study.sacrifice.about_chance", formatChancePercent(threat.percent))
                    Row(
                        L10n.format("study.sacrifice.opponent_waiting", sideName(threat.seat)),
                        faces = listOf(StudyFaces(listOf(threat.tile), "($estimate)")),
                    )
                }
                return listOf(inlineRow(dangerHead, "— $title", ink = AppPalette.accent), explanation,
                    forecastRow(forecast, win))
            }
            is RecommendationTradeoff.HigherScoringUpside -> return buildList {
                if (recPreview?.shanten == 0) {
                    add(readySummary(head, recPreview, forecast, win))
                } else {
                    add(inlineRow(head, "— ${recommendedNote(rec, recPreview)}", ink = AppPalette.accent))
                }
                add(higherPayoffRow(tradeoff.payoff))
                if (win != null) add(Row(winEstimate(win)))
                recommendedDangerRow(rec, coach)?.let(::add)
            }
            null -> Unit
        }
        return buildList {
            val topCombo = s.goal(coach)?.combo
            val patternLinks = topCombo?.links().orEmpty()
            val score = topCombo?.score?.takeIf { it > 0 }?.let(::pts)
            val chance = forecast?.percent?.takeIf { recPreview?.win == null }?.let { L10n.format("study.forecast.chance", formatChancePercent(it)) }
            val ptsLabel = listOfNotNull(score, chance).joinToString(" · ").let { if (it.isEmpty()) "" else "($it)" }
            val noScoringWaits = recPreview?.shanten == 0 && recPreview.improving.isEmpty()
            if (!noScoringWaits && recPreview?.win == null && win != null && (forecast?.percent ?: win) < MIN_FORECAST_PERCENT) {
                add(inlineRow(head, "— ${winEstimate(win)}", ink = AppPalette.accent))
            } else if (recPreview?.shanten == 0 && recPreview.win == null) {
                add(readySummary(head, recPreview, forecast, win))
                if (win != null) add(Row(winEstimate(win)))
            } else if (patternLinks.isNotEmpty()) {
                val prefix = if (recPreview?.win != null) "—" else forecast.summaryLabel("study.rec.aiming_for")
                add(inlineRow(head, prefix, patternLinks, ptsLabel, AppPalette.accent))
            } else {
                add(inlineRow(head, "— ${recommendedNote(rec, recPreview)}", ink = AppPalette.accent))
                if (recPreview != null && recPreview.shanten >= 0) add(forecastRow(forecast, win))
            }
            recommendedDangerRow(rec, coach)?.let(::add)
        }
    }

    private fun readyDiscardComparison(
        alt: Choice, rec: Choice, altPreview: StudyPreview?, recPreview: StudyPreview?,
        coach: NeuralCoachDetails?,
    ): List<Row>? {
        if (alt.kind != ChoiceKind.Discard || rec.kind != ChoiceKind.Discard) return null
        if (altPreview?.shanten != 0 || recPreview?.shanten != 0 || altPreview.unseen <= recPreview.unseen) return null
        val altWin = coach?.forecast?.actions?.get(alt)?.outcomes?.win ?: return null
        val recWin = coach.forecast.actions[rec]?.outcomes?.win ?: return null
        if (recWin - altWin < 3) return null

        val altRisk = coach.dealInPercent[alt.tile()]
        val recRisk = coach.dealInPercent[rec.tile()]
        return buildList {
            val head = heading("", alt, coach, advanced = false, showDanger = false)
            add(readySummary(head, altPreview, coach.scoringForecasts(alt).firstOrNull(), altWin))
            val win = L10n.format(
                "study.hover.estimated_win_comparison", formatChancePercent(altWin), formatChancePercent(recWin),
            )
            val risk = if (altRisk != null && recRisk != null) {
                L10n.format("study.hover.deal_in_comparison", formatChancePercent(altRisk), formatChancePercent(recRisk))
            } else null
            add(Row(listOfNotNull(win, risk).joinToString(" · ")))
            val altWall = coach.expectedWinningTilesInWall(altPreview)
            val recWall = coach.expectedWinningTilesInWall(recPreview)
            // Only cite the wall when the displayed estimates help explain the lower win rate.
            if (altWall != null && recWall != null && (altWall * 10).roundToInt() < (recWall * 10).roundToInt()) {
                add(Row(L10n.format(
                    "study.hover.wall_comparison",
                    "%.1f".format(java.util.Locale.ROOT, altWall),
                    "%.1f".format(java.util.Locale.ROOT, recWall),
                )))
            } else {
                discardWaitContrast(altPreview, recPreview)?.let { add(it) }
            }
        }
    }

    private fun discardWaitContrast(alt: StudyPreview, rec: StudyPreview): Row? {
        val middle = alt.improving.keys.singleOrNull() ?: return null
        if (middle >= Tiles.EAST || middle % 9 !in 3..5 || middle in rec.improving) return null
        if (alt.waits.none { it.tileType == middle && it.claimScore > 0 }) return null
        val terminal = rec.waits.filter {
            it.claimScore > 0 && it.unseen > 0 && it.tileType < Tiles.EAST && Tiles.isTerminalOrHonor(it.tileType)
        }.maxByOrNull { it.unseen } ?: return null

        val message = L10n.format(
            "study.hover.discard_wins", TileNotation.markup(middle), TileNotation.markup(terminal.tileType),
        )
        val faces = RichMarkupParser.parseInlines(message).mapNotNull { span ->
            when (span) {
                is Inline.Text -> StudyFaces(emptyList(), span.text.trim())
                is Inline.TileRun -> StudyFaces(span.tiles.toList())
                Inline.LineBreak -> null
            }
        }
        return Row("", faces = faces)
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
                    withSeat = { L10n.format("study.hover.may_want", it) },
                    withCombo = { L10n.format("study.hover.may_want_for", it) },
                    fallback = L10n.get("study.hover.risky_discard"),
                    ink = AppPalette.warningInk,
                )
            }
            if (recPreview?.win != null) {
                return inlineRow(head, L10n.get("study.hover.passes_up_win"), ink = AppPalette.warningInk)
            }
            if (altPreview?.win != null) {
                return inlineRow(head, L10n.format("study.hover.takes_pts_now", pts(altPreview.win.totalScore)))
            }
            val shape = brokenShape(s, alt)
            if (recPreview != null && altPreview != null && altPreview.shanten > recPreview.shanten) {
                val base = if (recPreview.shanten == 0) L10n.get("study.hover.breaks_ready")
                else L10n.format("study.hover.farther_from_ready", steps(altPreview.shanten - recPreview.shanten))
                return (when {
                    shape != null && recPreview.shanten > 0 -> inlineRow(head, "— $shape · $base")
                    else -> inlineRow(head, "— $base")
                }).copy(needsScoringForecast = true)
            }
            if (recPreview != null && altPreview != null && recPreview.shanten == 0 && altPreview.shanten == 0) {
                if (recPreview.unseen > 0 && altPreview.unseen == 0) {
                    return inlineRow(head, L10n.get("study.hover.no_scoring_waits"))
                }
                val fewer = recPreview.unseen - altPreview.unseen
                val recMax = recPreview.waits.maxOfOrNull { it.score } ?: 0
                val altMax = altPreview.waits.maxOfOrNull { it.score } ?: 0
                if (fewer > 0 && altMax < recMax) {
                    val label = if (fewer == 1) L10n.get("study.hover.fewer_winning_tiles_lower_score_one")
                    else L10n.format("study.hover.fewer_winning_tiles_lower_score_many", fewer)
                    return inlineRow(head, label)
                }
                if (fewer > 0) {
                    val lostWaits = recPreview.improving.keys.filter { it !in altPreview.improving }
                    val pureSubset = altPreview.improving.keys.all { it in recPreview.improving }
                    if (pureSubset && lostWaits.size in 1..3) {
                        return inlineTiles(head, L10n.get("study.hover.gives_up_winning_on"), lostWaits, "")
                    }
                    val label = if (fewer == 1) L10n.get("study.hover.fewer_winning_tiles_one")
                    else L10n.format("study.hover.fewer_winning_tiles_many", fewer)
                    return inlineRow(head, label)
                }
                if (altMax < recMax) {
                    return inlineRow(head, L10n.format("study.hover.lower_scoring_waits", pts(altMax)))
                }
            }
            if (recPreview != null && altPreview != null && altPreview.shanten == recPreview.shanten && altPreview.unseen < recPreview.unseen) {
                val fewer = recPreview.unseen - altPreview.unseen
                val goal = L10n.get(if (recPreview.shanten == 1) "study.hover.goal_become_ready" else "study.hover.goal_build_sets")
                val ratio = fewer.toFloat() / recPreview.unseen.coerceAtLeast(1)
                val pace = when {
                    fewer >= 12 || ratio >= 0.35f -> L10n.format("study.hover.pace_far_fewer", goal)
                    fewer >= 5 || ratio >= 0.15f -> L10n.format("study.hover.pace_fewer", goal)
                    else -> L10n.format("study.hover.pace_slightly_fewer", goal)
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
                        val prefix = L10n.get(if (lostTypes.size == 1) "study.hover.loses_draw_one" else "study.hover.loses_draw_many")
                        inlineTiles(head, prefix, lostTypes, goal)
                    }
                    split != null -> inlineTiles(head, L10n.get("study.hover.breaks_tiles"), split, "· $pace")
                    else -> inlineRow(head, "— $pace")
                }).copy(needsScoringForecast = recPreview.shanten == 1)
            }
            val altOut = coach?.forecast?.actions?.get(alt)?.outcomes
            val recOut = coach?.forecast?.actions?.get(rec)?.outcomes
            val recDanger = if (rec.kind == ChoiceKind.Discard) coach?.danger?.get(rec.tile()) else null
            val tile = alt.takeIf { it.kind == ChoiceKind.Discard }?.tile()
            if (altOut != null && recOut != null && altOut.largeLoss - recOut.largeLoss >= 2) {
                return inlineRow(head, L10n.get("study.hover.riskier_move"))
            }
            if (tile != null && altDanger == Danger.Low && recDanger == Danger.Safe && (delta == null || delta <= -1.0)) {
                return opponentThreatRow(
                    head, coach, tile,
                    withSeat = { L10n.format("study.hover.slightly_riskier_against", it) },
                    withCombo = { L10n.format("study.hover.slightly_riskier_want_for", it) },
                    fallback = L10n.get("study.hover.slightly_riskier_discard"),
                )
            }
            val movesCloser = altPreview != null && recPreview != null && altPreview.shanten < recPreview.shanten &&
                delta != null && delta <= -1.0
            val lowerWin = if (altOut != null && recOut != null && recOut.win - altOut.win >= 3) {
                altOut.win to recOut.win
            } else null
            val reason = when {
                lowerWin != null ->
                    L10n.format(
                        "study.hover.lower_win_chance",
                        formatChancePercent(lowerWin.first), formatChancePercent(lowerWin.second),
                    )
                alt.kind in openKinds && rec.kind == ChoiceKind.Pass -> {
                    val alreadyOpen = PatternIds.CONCEALED_HAND in s.excluded
                    val faster = altPreview != null && recPreview != null && altPreview.shanten < recPreview.shanten
                    val breaksOnlyPair = alt.kind == ChoiceKind.Chow && s.hand.size == NUM_TILE_TYPES && run {
                        val f = alt.chowFirstTile()
                        val onlyPair = s.hand.indices.singleOrNull { s.hand[it] >= 2 }
                        onlyPair != null && onlyPair in f..(f + 2) && s.hand[onlyPair] == 2 && (f..(f + 2)).any { s.hand[it] == 0 }
                    }
                    when {
                        faster && breaksOnlyPair -> L10n.get("study.hover.set_breaks_only_pair")
                        faster && !alreadyOpen -> L10n.get("study.hover.set_gives_up_concealed")
                        faster && delta != null && delta <= -1.5 -> L10n.get("study.hover.set_locks_for_less")
                        faster -> L10n.get("study.hover.set_fewer_maneuver")
                        alreadyOpen -> L10n.get("study.hover.locks_set_no_progress")
                        else -> L10n.get("study.hover.opens_hand_no_progress")
                    }
                }
                alt.kind == ChoiceKind.Pass && rec.kind in openKinds ->
                    L10n.get("study.hover.misses_useful_claim")
                movesCloser ->
                    return inlineRow(head, L10n.get("study.hover.closer_lower_return")).copy(needsScoringForecast = true)
                altPreview != null && recPreview != null && altPreview.unseen > recPreview.unseen &&
                    delta != null && delta <= -1.0 ->
                    L10n.get("study.hover.more_draws_lower_scoring")
                delta != null && delta <= -1.5 ->
                    L10n.get("study.hover.lower_scoring_hand")
                grade == OptionGrade.Close ->
                    L10n.get("study.hover.close_alternative")
                alt.kind == ChoiceKind.Discard ->
                    L10n.get("study.hover.less_preferred_discard")
                else ->
                    L10n.get("study.hover.less_preferred_option")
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

    private data class StudyFaces(val tiles: List<Int>, val after: String = "", val pageId: String? = null)

    private data class Row(
        val text: String,
        val faces: List<StudyFaces> = emptyList(),
        val ink: Color = AppPalette.ink,
        val needsScoringForecast: Boolean = false,
    )

    private fun steps(n: Int) = if (n == 1) L10n.get("study.steps_one") else L10n.format("study.steps_many", n)

    private fun readiness(p: StudyPreview) = when (p.shanten) {
        -1 -> L10n.get("study.readiness.complete_shape")
        0 -> L10n.get(if (p.improving.isEmpty()) "study.readiness.ready_shape" else "study.readiness.ready")
        else -> L10n.format("study.readiness.from_ready", steps(p.shanten))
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
        val padX = minOf(Fonts.px(14f), maxCardW * 0.05f)
        val available = (maxCardW - 2 * padX).coerceAtLeast(1f)
        val gap = Fonts.px(5f)
        val tileLineH = minOf(Fonts.px(40f), bounds.height * 0.095f)
        val textLineH = minOf(Fonts.px(28f), bounds.height * 0.065f)
        val tileW = tileLineH * 0.84f * 0.75f
        val blocks = summaries.map { it.wrap(available, tileW, gap, measureLabel) }
        val widest = blocks.maxOfOrNull { lines -> lines.maxOfOrNull { it.width } ?: 0f } ?: return emptyList()
        val cardW = minOf(maxCardW, widest + 2 * padX)
        val cardX = bounds.centerX - cardW / 2
        val cells = mutableListOf<StudyCell>()
        var curTop = top
        for ((index, lines) in blocks.withIndex()) {
            val heights = lines.map { line ->
                if (line.parts.any { it.face.tiles.isNotEmpty() }) tileLineH else textLineH
            }
            val height = heights.sum()
            val card = Rect(cardX, curTop - height, cardW, height)
            val runs = mutableListOf<StudyRun>()
            var y = height
            for ((lineIndex, line) in lines.withIndex()) {
                val lineH = heights[lineIndex]
                y -= lineH
                // Only unbreakable runs (e.g. a long tile group) may still need scaling.
                val scale = minOf(1f, available / line.width.coerceAtLeast(1f))
                var x = (cardW - line.width * scale) / 2
                for ((face, width) in line.parts) {
                    val rect = Rect(x, y, width * scale, lineH)
                    runs += StudyRun(rect, face.tiles, face.after, face.pageId, scale)
                    if (face.pageId != null) {
                        val hit = rect.copy(left = card.left + x, bottom = card.bottom + y)
                        cells += StudyCell(hit, pageId = face.pageId)
                    }
                    x += (width + gap) * scale
                }
            }
            cells += StudyCell(card, runs, summaries[index].ink)
            curTop -= height
        }
        return cells
    }

    private data class Part(val face: StudyFaces, val width: Float)
    private data class Line(val parts: List<Part>, val width: Float)

    /** Prefer breaks between comparisons, then between words. Keep tile groups intact. */
    private fun Row.wrap(
        available: Float, tileW: Float, gap: Float, measure: (String) -> Float,
    ): List<Line> {
        val lines = mutableListOf<Line>()
        var parts = mutableListOf<Part>()
        var width = 0f
        var separator: Part? = null
        fun finish() {
            if (parts.isEmpty()) return
            lines += Line(parts, width)
            parts = mutableListOf()
            width = 0f
        }
        fun add(face: StudyFaces, size: Float) {
            // A line break replaces the middle dot between two phrases.
            val dot = separator
            separator = null
            val extra = if (dot == null) 0f else gap + dot.width
            if (width + extra + gap + size > available) finish()
            if (dot != null && parts.isNotEmpty()) {
                parts += dot
                width += extra
            }
            if (parts.isNotEmpty()) width += gap
            parts += Part(face, size)
            width += size
        }
        fun addText(value: String, pageId: String? = null) {
            if (value.isBlank()) return
            val sections = if (pageId == null) value.split('·') else listOf(value)
            for ((index, section) in sections.withIndex()) {
                if (index > 0) separator = Part(StudyFaces(emptyList(), "·"), measure("·"))
                val phrase = section.trim()
                if (phrase.isEmpty()) continue
                val measured = measure(phrase)
                if (measured <= available) {
                    add(StudyFaces(emptyList(), phrase, pageId), measured)
                } else {
                    for (line in LineBreaker.wrap(phrase, available, measure).lines()) {
                        val words = line.trim()
                        if (words.isNotEmpty()) add(StudyFaces(emptyList(), words, pageId), measure(words))
                    }
                }
            }
        }
        addText(text)
        for (face in faces) {
            if (face.tiles.isNotEmpty()) add(StudyFaces(face.tiles), tileW * face.tiles.size)
            addText(face.after, face.pageId)
        }
        finish()
        return lines
    }

    fun draw(batch: SpriteBatch, chip: UiChip, drawer: TileDrawer, cells: List<StudyCell>, px: Float, py: Float) {
        val hover = cells.firstOrNull { it.pageId != null && it.rect.contains(px, py) }?.pageId
        val font = Fonts.small
        val fill = AppPalette.tint(AppPalette.panelDeep, 0.76f)
        for (cell in cells) {
            if (cell.pageId != null) continue
            val card = cell.rect
            chip.drawChrome(batch, card.left, card.bottom, card.width, card.height, fill, AppPalette.rimFaint, 1f, 0f, 0f)
            for (run in cell.faces) {
                val left = card.left + run.bounds.left
                val centerY = card.bottom + run.bounds.centerY
                if (run.tiles.isNotEmpty()) {
                    val tileW = run.bounds.width / run.tiles.size
                    batch.setColor(AppPalette.faceTint)
                    run.tiles.forEachIndexed { index, tile ->
                        drawer.drawOpen(batch, tile, left + (index + 0.5f) * tileW, centerY, tileW, tileW / 0.75f)
                    }
                    batch.setColor(Color.WHITE)
                } else {
                    val ink = when (run.pageId) {
                        null -> cell.ink
                        hover -> Color.WHITE
                        else -> AppPalette.infoInkSoft
                    }
                    val scale = minOf(run.scale, run.bounds.height * 0.62f / font.capHeight)
                    Fonts.withFaceScale(font, scale) {
                        Fonts.drawText(batch, font, run.after, left, centerY + font.capHeight / 2, ink)
                    }
                }
            }
        }
        UiCursor.overLink(hover != null)
    }
}
