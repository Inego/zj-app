package inego.zungjunggame.render.hint

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.engine.*
import inego.zungjunggame.engines.nn.WinningCombo
import inego.zungjunggame.platform.UiCursor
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
import kotlin.math.abs
import kotlin.math.roundToInt

/** One contiguous group of faces followed by optional text (and optional inline reference link). */
data class StudyFaces(val tiles: List<Int>, val after: String = "", val pageId: String? = null)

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
    val transparent: Boolean = false,
)

/** Per-board position shared by the toolbar and all expanded study rows. */
class StudyPanel : ParkableChrome {
    private val park = ParkDrag()
    private var visible = emptyList<StudyCell>()
    private var parkableVisible = emptyList<StudyCell>()
    private var stickyHover: Choice? = null
    private var stickyKey: Choice? = null
    override val parkChromeLabel = "study-panel"

    private fun clearSticky() {
        stickyHover = null
        stickyKey = null
    }

    fun clear() {
        visible = emptyList()
        parkableVisible = emptyList()
        clearSticky()
        park.cancel()
    }

    private fun resolveHover(hints: TableHintState, hover: Choice?): Choice? {
        val study = hints.study
        if (study == null || study.expanded || study.inspecting || hints.ui is HintUi.Off) {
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
        val anchoredMore = hints.study?.let { !it.expanded && !it.inspecting } == true && hintHit != null
        val (fixed, parkable) = if (anchoredMore) cells.partition { it.action == StudyAction.More } else emptyList<StudyCell>() to cells
        val moved = if (parkable.isEmpty()) {
            emptyList()
        } else {
            val left = parkable.minOf { it.rect.left }
            val bottom = parkable.minOf { it.rect.bottom }
            val width = parkable.maxOf { it.rect.right } - left
            val height = parkable.maxOf { it.rect.top } - bottom
            val placed = ParkGeometry.place(left, bottom, width, height, park.parkX, park.parkY, table.parkBounds)
            val result = if (placed.parkX == 0f && placed.parkY == 0f) parkable else parkable.map { cell ->
                val r = cell.rect
                cell.copy(rect = r.copy(left = r.left + placed.parkX, bottom = r.bottom + placed.parkY))
            }
            if (painting) {
                park.setGeometry(left, bottom, width, height, table.parkBounds)
                park.setPark(placed.parkX, placed.parkY)
            }
            result
        }
        val shifted = fixed + moved
        if (painting) {
            visible = shifted
            parkableVisible = moved
        }
        return shifted
    }

    fun blocksHover(x: Float, y: Float) = park.active || visible.any { it.rect.contains(x, y) }

    override fun hitsParkChrome(worldX: Float, worldY: Float) =
        parkableVisible.any { it.rect.contains(worldX, worldY) }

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
    private fun heading(
        label: String, c: Choice, coach: NeuralCoachDetails?, advanced: Boolean = false, showDanger: Boolean = true,
    ): Row {
        val action = when (c.kind) {
            ChoiceKind.PromoteKong -> "Add kong"
            ChoiceKind.ConcealedKong -> "Concealed kong"
            else -> c.kind.name
        }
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

    private fun lostDrawsRow(head: Row, prefix: String, tiles: List<Int>, suffix: String): Row {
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

    private fun brokenPattern(
        s: StudyState, alt: Choice, rec: Choice, recPreview: StudyPreview?, altPreview: StudyPreview?,
        topCombo: WinningCombo?,
    ): Pair<String, String>? {
        if (recPreview != null && altPreview != null && recPreview.shanten == 0 && altPreview.shanten == 0) {
            val lost = recPreview.patterns
                .filter { rp -> altPreview.patterns.none { it.id == rp.id } }
                .maxByOrNull { it.points }
            if (lost != null) return HandsTableText.componentName(lost) to lost.id
        }
        val ids = topCombo?.ids.orEmpty()
        if (ids.isEmpty()) return null
        if (alt.kind in openKinds) {
            val ordered = ids.filterNot { it == PatternIds.CONCEALED_HAND } + ids.filter { it == PatternIds.CONCEALED_HAND }
            val broken = ordered.firstOrNull { id ->
                id in listOf(PatternIds.CONCEALED_HAND, PatternIds.SEVEN_PAIRS, PatternIds.NINE_GATES, PatternIds.THIRTEEN_TERMINALS) ||
                    (alt.kind == ChoiceKind.Chow && id == PatternIds.ALL_TRIPLETS) ||
                    (alt.kind != ChoiceKind.Chow && id == PatternIds.ALL_SEQUENCES)
            }
            if (broken != null) return HandsTableText.patternName(broken, topCombo!!.honors.coerceAtLeast(1)) to broken
        }
        if (alt.kind == ChoiceKind.Discard && rec.kind == ChoiceKind.Discard && s.hand.size == NUM_TILE_TYPES) {
            val specific = ids.filterNot { it == PatternIds.CONCEALED_HAND || it == PatternIds.CHICKEN_HAND }
            val ordered = specific.filterNot { it == PatternIds.ALL_SEQUENCES } + specific.filter { it == PatternIds.ALL_SEQUENCES }
            val hurt = ordered.firstOrNull { id ->
                val tiles = s.contributors(id)
                alt.tile() in tiles && rec.tile() !in tiles
            }
            if (hurt != null) return HandsTableText.patternName(hurt, topCombo!!.honors.coerceAtLeast(1)) to hurt
        }
        return null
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
        val oppLinks = oppCombo?.ids.orEmpty().map { id ->
            HandsTableText.patternName(id, oppCombo!!.honors.coerceAtLeast(1)) to id
        }
        val oppPts = oppCombo?.score?.takeIf { it > 0 }?.let { "(${pts(it)})" }.orEmpty()
        val prefix = when {
            who != null && oppLinks.isNotEmpty() -> withCombo(who)
            who != null -> withoutCombo(who)
            else -> fallback
        }
        return inlineRow(head, prefix, oppLinks, oppPts, ink)
    }

    private fun gentleSummary(s: StudyState, coach: NeuralCoachDetails?, hover: Choice?): List<Row> {
        val rec = s.recommendation ?: return emptyList()
        val recPreview = s.previews[rec]
        val topCombo = when {
            recPreview?.win != null -> recPreview.win.components.combo(recPreview.win.totalScore)
            recPreview?.waits?.isNotEmpty() == true -> recPreview.waits
                .filter { it.score > 0 }
                .maxByOrNull { it.unseen }
                ?.let { it.components.combo(it.score) }
            else -> coach?.prospects?.keys?.firstOrNull { it.ids.isNotEmpty() && it.ids.none(s.excluded::contains) }
        }
        val alt = hover?.takeIf { it != rec && it in s.previews }
        if (alt != null) {
            val grade = gradeOptions(s, coach)[alt] ?: OptionGrade.Neutral
            return listOf(gentleHoverRow(s, coach, alt, rec, recPreview, topCombo, grade))
        }
        return buildList {
            val patternLinks = topCombo?.ids.orEmpty().map { id ->
                HandsTableText.patternName(id, topCombo!!.honors.coerceAtLeast(1)) to id
            }
            val ptsLabel = topCombo?.score?.takeIf { it > 0 }?.let { "(${pts(it)})" }.orEmpty()
            val head = heading("", rec, coach, advanced = false, showDanger = false)
            if (patternLinks.isNotEmpty()) {
                val prefix = when {
                    recPreview?.win != null -> "—"
                    recPreview != null && recPreview.shanten == 0 -> "— ready for"
                    else -> "— aiming for"
                }
                add(inlineRow(head, prefix, patternLinks, ptsLabel, AppPalette.accent))
            } else {
                val note = when {
                    recPreview?.win != null -> pts(recPreview.win.totalScore)
                    recPreview != null && recPreview.shanten == 0 -> "ready · ${recPreview.unseen} winning ${tileWord(recPreview.unseen)}"
                    recPreview != null && recPreview.shanten > 0 -> readiness(recPreview)
                    rec.kind == ChoiceKind.Pass -> "keeps your hand flexible"
                    else -> "recommended"
                }
                add(inlineRow(head, "— $note", ink = AppPalette.accent))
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
        recPreview: StudyPreview?, topCombo: WinningCombo?, grade: OptionGrade,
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
                return inlineRow(head, "— skips a ${recPreview.win.totalScore}-pt win", ink = AppPalette.warningInk)
            }
            if (altPreview?.win != null) {
                return inlineRow(head, "— takes ${altPreview.win.totalScore} pts now, passing aims higher")
            }
            val broken = brokenPattern(s, alt, rec, recPreview, altPreview, topCombo)
            val shape = brokenShape(s, alt)
            if (recPreview != null && altPreview != null && altPreview.shanten > recPreview.shanten) {
                val base = if (recPreview.shanten == 0) "breaks your ready hand"
                else "${steps(altPreview.shanten - recPreview.shanten)} farther from ready"
                return when {
                    broken != null -> inlineRow(head, "— $base · hurts", listOf(broken))
                    shape != null && recPreview.shanten > 0 -> inlineRow(head, "— $shape · $base")
                    else -> inlineRow(head, "— $base")
                }
            }
            if (recPreview != null && altPreview != null && recPreview.shanten == 0 && altPreview.shanten == 0) {
                if (recPreview.unseen > 0 && altPreview.unseen == 0) {
                    return inlineRow(head, "— leaves no scoring winning tiles")
                }
                val fewer = recPreview.unseen - altPreview.unseen
                if (broken != null) {
                    val suffix = if (fewer > 0) "· $fewer fewer winning ${tileWord(fewer)}" else ""
                    return inlineRow(head, "— gives up", listOf(broken), suffix)
                }
                val recMax = recPreview.waits.maxOfOrNull { it.score } ?: 0
                val altMax = altPreview.waits.maxOfOrNull { it.score } ?: 0
                if (fewer > 0 && altMax < recMax) {
                    return inlineRow(head, "— $fewer fewer winning ${tileWord(fewer)} · lower score")
                }
                if (fewer > 0) {
                    val lostWaits = recPreview.improving.keys.filter { it !in altPreview.improving }
                    val pureSubset = altPreview.improving.keys.all { it in recPreview.improving }
                    if (pureSubset && lostWaits.size in 1..3) {
                        return lostDrawsRow(head, "— gives up winning on", lostWaits, "")
                    }
                    return inlineRow(head, "— $fewer fewer winning ${tileWord(fewer)}")
                }
                if (altMax < recMax) {
                    return inlineRow(head, "— lower-scoring waits ($altMax vs $recMax pts)")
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
                return when {
                    shape != null && broken != null -> inlineRow(head, "— $shape · hurts", listOf(broken))
                    shape != null -> inlineRow(head, "— $shape · $pace")
                    broken != null -> inlineRow(head, "— hurts", listOf(broken), "· $pace")
                    allDirect && lostTypes.size in 1..3 -> {
                        val drawWord = if (lostTypes.size == 1) "draw" else "draws"
                        lostDrawsRow(head, "— loses $drawWord", lostTypes, goal)
                    }
                    split != null -> lostDrawsRow(head, "— breaks", split, "· $pace")
                    else -> inlineRow(head, "— $pace")
                }
            }
            if (broken != null) {
                val verb = if (alt.kind in openKinds) "breaks" else "hurts"
                return inlineRow(head, "— $verb", listOf(broken))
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
            val reason = when {
                altOut != null && recOut != null && recOut.win - altOut.win >= 3 ->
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
                altPreview != null && recPreview != null && altPreview.shanten < recPreview.shanten &&
                    delta != null && delta <= -1.0 ->
                    "closer to ready, but lower-scoring"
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
        if (s.hidden || hints.ui is HintUi.Off) return emptyMap()
        return gradeOptions(s, hints.coach)
    }

    private fun gradeOptions(s: StudyState, coach: NeuralCoachDetails?): Map<Choice, OptionGrade> {
        val rec = s.recommendation ?: return emptyMap()
        val recPreview = s.previews[rec]
        val topCombo = when {
            recPreview?.win != null -> recPreview.win.components.combo(recPreview.win.totalScore)
            recPreview?.waits?.isNotEmpty() == true -> recPreview.waits
                .filter { it.score > 0 }
                .maxByOrNull { it.unseen }
                ?.let { it.components.combo(it.score) }
            else -> coach?.prospects?.keys?.firstOrNull { it.ids.isNotEmpty() && it.ids.none(s.excluded::contains) }
        }
        val recOut = coach?.forecast?.actions?.get(rec)?.outcomes
        val recLogit = coach?.forecast?.actions?.get(rec)?.policyLogit
        val recDanger = if (rec.kind == ChoiceKind.Discard) coach?.danger?.get(rec.tile()) else null
        val isClaimDecision = rec.kind != ChoiceKind.Discard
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
            val broken = brokenPattern(s, choice, rec, recPreview, altPreview, topCombo)
            val shape = brokenShape(s, choice)
            val largeLossJump = altOut != null && recOut != null && altOut.largeLoss - recOut.largeLoss >= 2
            // 3. Non-obvious offensive traps (claims + tenpai ready-wait traps only;
            // unready keeper discards stay quiet so similar hand-breaking tiles match).
            if (isClaimDecision) {
                val badClaim = broken != null || largeLossJump ||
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
                    broken != null ||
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
                broken == null && shape == null && policySupported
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
    )

    private fun steps(n: Int) = if (n == 1) "1 step" else "$n steps"

    private fun readiness(p: StudyPreview) = when (p.shanten) {
        -1 -> "Complete shape"
        0 -> if (p.improving.isEmpty()) "Ready shape" else "Ready"
        else -> "${steps(p.shanten)} from ready"
    }

    private fun comparison(pin: StudyPreview, preview: StudyPreview, advanced: Boolean): String {
        val distance = pin.shanten - preview.shanten
        val tiles = preview.unseen - pin.unseen
        val progress = when {
            distance > 0 -> "${steps(distance)} closer"
            distance < 0 -> "${steps(-distance)} farther"
            else -> "Same distance"
        }
        val availability = when {
            advanced -> when (tiles) {
                0 -> "Same unseen count"
                1 -> "1 more unseen tile"
                -1 -> "1 fewer unseen tile"
                else -> if (tiles > 0) "$tiles more unseen tiles" else "${-tiles} fewer unseen tiles"
            }
            preview.shanten == 0 && pin.shanten == 0 -> when (tiles) {
                0 -> "Same winning draws"
                1 -> "1 more winning draw"
                -1 -> "1 fewer winning draw"
                else -> if (tiles > 0) "$tiles more winning draws" else "${-tiles} fewer winning draws"
            }
            else -> when (tiles) {
                0 -> "Same useful draws"
                1 -> "1 more useful draw"
                -1 -> "1 fewer useful draw"
                else -> if (tiles > 0) "$tiles more useful draws" else "${-tiles} fewer useful draws"
            }
        }
        return "Right vs left · $progress · $availability"
    }

    private fun rows(c: Choice, p: StudyPreview, other: StudyPreview?, coach: NeuralCoachDetails?, advanced: Boolean) = buildList {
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
            val wall = if (advanced) coach?.wall?.let { probabilities ->
                val n = p.improving.entries.sumOf { (t, count) -> count * probabilities[t] }
                " · est. wall ${(n * 10).roundToInt() / 10.0}"
            }.orEmpty() else ""
            val countLabel = when {
                advanced -> "${p.unseen} unseen"
                p.shanten == 0 -> "${p.unseen} winning ${if (p.unseen == 1) "draw" else "draws"}"
                p.shanten == 1 -> "${p.unseen} ${if (p.unseen == 1) "draw" else "draws"} to be ready"
                else -> "${p.unseen} useful ${if (p.unseen == 1) "draw" else "draws"}"
            }
            add(Row("${readiness(p)} · $countLabel$wall"))
            val drawLabel = when {
                advanced -> "Improves"
                p.shanten == 0 -> "Wins on"
                else -> "Useful draws"
            }
            for (group in p.improving.entries.chunked(6)) {
                add(Row(drawLabel, tiles = group.map { it.key }, tileCounts = group.map { it.value }))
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
        val adv = study.advanced
        if (coach == null || coach.danger.isEmpty()) {
            add(Row("No discard estimates available for this decision"))
        }
        if (adv) coach?.readiness?.let { order ->
            add(Row("Relative readiness · " + order.joinToString(" > ") { sides[it] }, ink = AppPalette.inkMuted))
        }
        val t = pick?.takeIf { it.kind == ChoiceKind.Discard }?.tile()
        if (t != null && coach?.severe?.contains(t) == true)
            add(Row("Higher potential cost", ink = AppPalette.warningInk))
        val order = coach?.wants?.get(t)
        if (order != null) {
            add(Row("Who wants", faces = listOf(StudyFaces(listOf(requireNotNull(t)), if (adv) "? · relative ranking" else "?"))))
            for ((rank, i) in order.withIndex()) {
                val seat = study.seats.getOrNull(i) ?: continue
                val river = seat.discards.takeLast(4)
                val faces = buildList {
                    for (meld in seat.melds) add(StudyFaces(meld))
                    add(StudyFaces(emptyList(), "· recent discards" + if (river.isEmpty()) " none" else ""))
                    if (river.isNotEmpty()) add(StudyFaces(river))
                }
                val melds = if (seat.melds.isEmpty()) "melds none" else "melds"
                add(Row("${rank + 1}. ${sides[i]} · $melds", faces = faces))
                val topCombo = coach.opponentCombos?.getOrNull(i)?.firstOrNull()
                if (topCombo != null) {
                    val names = topCombo.combo.ids.map { HandsTableText.patternName(it, topCombo.combo.honors.coerceAtLeast(1)) }
                    val title = names.joinToString(" + ").ifEmpty { "Other combinations" }
                    val points = if (topCombo.combo.ids.isEmpty()) "" else " · ${topCombo.combo.score} pts"
                    val share = if (adv) " · ${topCombo.shareOfWins}% of their wins" else ""
                    val link = topCombo.combo.ids.firstOrNull { it != PatternIds.CONCEALED_HAND } ?: topCombo.combo.ids.firstOrNull()
                    add(Row("Likely · $title$points$share", link, ink = AppPalette.accent))
                }
            }
        } else {
            if (coach != null) {
                val seatIndices = if (adv) listOf(0, 1, 2) else {
                    val threats = coach.opponentThreats
                    val active = (0..2).filter { threats == null || threats[it] != RelativeThreat.Lower }
                    active.ifEmpty { listOf(0) }
                }
                for (seat in seatIndices) {
                    val side = sides[seat]
                    val combos = coach.opponentCombos?.get(seat)
                    val tier = coach.opponentThreats?.get(seat)
                    if (combos != null || tier != null) {
                        val cue = when {
                            tier == null -> ""
                            adv -> " · ${tier.name} relative threat"
                            tier == RelativeThreat.Higher -> " · Highest threat"
                            tier == RelativeThreat.Moderate -> " · Watch out"
                            else -> ""
                        }
                        add(Row(side + cue, ink = AppPalette.accent))
                    }
                    val shown = if (adv) combos else combos?.take(1)
                    if (shown != null) for ((combo, share) in shown) {
                        val names = combo.ids.map { HandsTableText.patternName(it, combo.honors.coerceAtLeast(1)) }
                        val title = names.joinToString(" + ").ifEmpty { "Other combinations" }
                        val points = if (combo.ids.isEmpty()) "" else " · ${combo.score} pts"
                        val shareText = if (adv) " · $share% of their wins" else ""
                        val link = combo.ids.firstOrNull { it != PatternIds.CONCEALED_HAND } ?: combo.ids.firstOrNull()
                        add(Row("$title$points$shareText", link))
                    }
                }
            }
            if (coach?.wants?.isNotEmpty() == true) {
                add(Row("Hover or hold a discard to see who wants it"))
            }
        }
        if (adv) add(Row("Safe means very low immediate risk, never a guarantee.", ink = AppPalette.inkMuted))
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

    fun layout(
        hints: TableHintState, table: TableLayout, hover: Choice?, hintHit: HintButtonOverlay.Hit? = null,
    ): List<StudyCell> =
        layout(hints, table, hover, hintHit) { Fonts.textWidth(Fonts.small, it) }

    internal fun layout(
        hints: TableHintState, table: TableLayout, hover: Choice?, hintHit: HintButtonOverlay.Hit? = null,
        measureLabel: (String) -> Float,
    ): List<StudyCell> {
        val s = hints.study ?: return emptyList()
        val bounds = table.parkBounds
        val width = minOf(bounds.width * 0.94f, Fonts.px(720f))
        val x = bounds.centerX - width / 2
        val h = minOf(Fonts.px(36f), bounds.height * 0.09f)
        val top = bounds.top - minOf(bounds.height * 0.13f, table.edgeInsetOpposite + table.handH)
        val cells = mutableListOf<StudyCell>()
        if (!s.expanded && !s.inspecting) {
            if (hints.ui is HintUi.Off) return emptyList()
            val moreLabel = "More"
            val moreW = measureLabel(moreLabel) + Fonts.px(20f)
            val gap = Fonts.px(8f)
            val moreRect = if (hintHit != null) {
                val mh = hintHit.h
                val ml = (hintHit.cx - hintHit.w * 0.5f - gap - moreW).coerceAtLeast(bounds.left)
                val mb = (hintHit.cy - mh * 0.5f).coerceIn(bounds.bottom, bounds.top - mh)
                Rect(ml, mb, moreW, mh)
            } else {
                Rect(bounds.centerX - moreW / 2, top - h, moreW, h)
            }
            cells += StudyCell(moreRect, moreLabel, StudyAction.More)
            val cardW = minOf(width, Fonts.px(640f))
            val cardX = bounds.centerX - cardW / 2
            var curTop = top
            for (summary in gentleSummary(s, hints.coach, hover)) {
                val hasTileSprites = summary.tiles.isNotEmpty() || summary.faces.any { it.tiles.isNotEmpty() }
                val rowH = if (hasTileSprites) {
                    minOf(Fonts.px(40f), bounds.height * 0.095f)
                } else {
                    minOf(Fonts.px(28f), bounds.height * 0.065f)
                }
                val cardRect = Rect(cardX, curTop - rowH, cardW, rowH)
                curTop -= rowH
                val barCell = StudyCell(
                    cardRect, summary.text, pageId = summary.link, tiles = summary.tiles,
                    tileCounts = summary.tileCounts, faces = summary.faces, ink = summary.ink,
                )
                if (summary.faces.any { it.pageId != null }) {
                    val segGap = Fonts.px(5f)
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
                cells += barCell
            }
            return cells
        }
        val buttons = buildList {
            add(StudyAction.Compare to if (s.compare) "Exit Compare" else "Compare")
            add(StudyAction.Patterns to "Goals")
            if (s.neural) add(StudyAction.Threats to "Danger")
            add(StudyAction.Blind to "Practice")
            if (s.inspecting) add(StudyAction.Advanced to "Stats")
            if (s.advanced && s.compare && s.selected != null && s.selected != s.pin &&
                (s.blind || s.selected.kind != ChoiceKind.Discard)
            ) add(StudyAction.Pin to "Pin pick")
            if (s.canUndo) add(StudyAction.Undo to "Undo")
            add(StudyAction.Replay to "Replay")
            add(StudyAction.More to "Less")
        }
        val widths = buttons.map { measureLabel(it.second) + Fonts.px(20f) }
        val scale = minOf(1f, width / widths.sum())
        var left = bounds.centerX - widths.sum() * scale / 2
        buttons.forEachIndexed { i, (action, label) ->
            val active = when (action) {
                StudyAction.Compare -> s.compare
                StudyAction.Blind -> s.blind
                StudyAction.Patterns -> s.patterns
                StudyAction.Threats -> s.threats
                StudyAction.Advanced -> s.advanced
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
        // Keep the two columns on different legal choices when resting on the pin.
        val forecast = hints.coach?.forecast
        val restingRecommendation = s.recommendation?.takeIf { s.pin != null && candidate == pinned && it != pinned }
        val matchedBlindPick = s.blind && candidate != null && candidate == s.selected && candidate == pinned
        val pick = if (matchedBlindPick) candidate else {
            candidate?.takeUnless { it == pinned } ?: restingRecommendation
                ?: pinned?.takeUnless { s.hidden }?.let { forecast?.bestAlternative(it) }
        }
        val showRecommendation = restingRecommendation != null && pick == restingRecommendation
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
            val limit = (y - reserve - table.humanRowTopY - table.handH * 1.8f - h).coerceIn(tileLine * 2, line * 14)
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
                matchedBlindPick && s.pin == null -> "Your pick matches the recommendation"
                a.win != null || b.win != null -> "Hand points now · ${a.win?.totalScore ?: 0} vs ${b.win?.totalScore ?: 0}"
                else -> comparison(a, b, s.advanced)
            }
            row(Row(title, ink = AppPalette.accent))
            y -= line
            if (!s.hidden && pinned != null && a != null) {
                val pinRow = heading(if (s.pin == null) "Recommended" else "Pinned", pinned, hints.coach, s.advanced)
                val pickRow = when {
                    pick == null -> Row("Select another move")
                    showRecommendation -> heading("Recommended", pick, hints.coach, s.advanced)
                    s.blind && pick == s.selected -> heading("Your pick", pick, hints.coach, s.advanced)
                    else -> heading("Preview", pick, hints.coach, s.advanced)
                }
                val headingH = height(pinRow, pickRow)
                row(pinRow, 0, 2, headingH)
                row(pickRow, 1, 2, headingH)
                y -= headingH
                val reference = if (s.pin == null) "recommended" else "pinned"
                fun forecastRows(move: Choice, baseline: Boolean) = buildList {
                    if (!s.advanced) return@buildList
                    forecast?.points(move, pinned)?.let { points ->
                        val rounded = abs(points).roundToInt()
                        if (baseline) {
                            add(Row("EV reference", ink = AppPalette.accent))
                        } else {
                            val estimate = when {
                                rounded == 0 -> "~0 pts vs. $reference"
                                points > 0 -> "~+$rounded pts vs. $reference"
                                else -> "~−$rounded pts vs. $reference"
                            }
                            add(Row(estimate, ink = AppPalette.accent))
                        }
                    }
                    forecast?.actions?.get(move)?.outcomes?.let {
                        add(Row("Win ${it.win}% · Draw ${it.draw}% · >25 loss ${it.largeLoss}%"))
                    }
                }
                val first = forecastRows(pinned, baseline = true) + rows(pinned, a, null, hints.coach, s.advanced)
                val second = if (pick != null && b != null)
                    forecastRows(pick, baseline = false) + rows(pick, b, a, hints.coach, s.advanced) else emptyList()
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
                val prob = if (s.advanced) hints.coach?.prospects?.get(combo) else null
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
                drawFaces(batch, drawer, cell, px, py)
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
        UiCursor.overLink(overLink)
    }
}
