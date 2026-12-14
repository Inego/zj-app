package inego.zungjunggame.render.hint

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.StudyPreview
import inego.zungjunggame.engines.nn.NnCoachEvaluation
import inego.zungjunggame.engines.nn.WinningCombo
import inego.zungjunggame.engines.nn.actionIndex
import inego.zungjunggame.render.table.TableLayout
import inego.zungjunggame.render.table.TableLayoutEnv
import inego.zungjunggame.render.table.TableViewport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Phase3CoachTest {
    private val firstPattern = "pattern-1.1"
    private val secondPattern = "pattern-1.2"
    private val vocabulary = (0..160).joinToString(",", "[", "]") { i ->
        val ids = if (i == 160) "[]" else """["$firstPattern","$secondPattern"]"""
        val score = if (i == 160) 0 else 50 + i
        """{"id":$i,"pattern_ids":$ids,"score":$score,"value_honor_count":0}"""
    }

    private fun model(schema: String, phase3: Boolean = schema == "v2.5"): NnCoachEvaluation {
        val metadata = mutableMapOf("zj.policy_schema" to schema)
        val outputs = mutableMapOf("policy_logits" to FloatArray(76) { it.toFloat() })
        if (phase3) {
            metadata["zj.self_combos"] = vocabulary
            metadata["zj.q_point_scale"] = "25"
            metadata["zj.q_noise_floor"] = "null"
            metadata["zj.q_outcomes"] = """["draw","large_loss","win"]"""
            metadata["zj.opp_seats"] = "[3,1,2]"
            outputs["q_value"] = FloatArray(76) { if (it == 68) 0f else 0.16f }
            outputs["q_outcomes_logits"] = FloatArray(76 * 3) { listOf(0f, -2f, 2f)[it % 3] }
            outputs["q_combo_delta"] = FloatArray(76 * 161)
            outputs["q_combo_cond_logits"] = FloatArray(76 * 161)
            outputs["opp_win_logit"] = floatArrayOf(-3f, 3f, 0f)
            outputs["opp_combo_cond_logits"] = FloatArray(3 * 161) { i ->
                when (i) {
                    160, 161, 323 -> 8f
                    else -> -12f
                }
            }
        }
        return assertNotNull(NnCoachEvaluation.read(metadata::get, outputs::get))
    }

    @Test
    fun readsPhase3AndKeepsLegacyHeadsOptional() {
        val v25 = model("v2.5")
        assertEquals(25f, v25.qPointScale)
        assertNull(v25.qNoiseFloor)
        assertEquals(listOf(2f, 0f, -2f), v25.qOutcomeLogits?.take(3))
        assertEquals(76 * 161, v25.qComboDelta?.size)
        assertEquals(76 * 161, v25.qComboCondLogits?.size)
        assertEquals(listOf(3f, 0f, -3f), v25.oppWinLogit?.toList())
        val legacy = model("v2.1")
        assertEquals(v25.policyLogits.toList(), legacy.policyLogits.toList())
        assertNull(legacy.qValue)
        assertNull(legacy.qOutcomeLogits)
        assertNull(legacy.oppComboCondLogits)
    }

    @Test
    fun comparesOnlyLegalMovesUsingPolicyOrderForEvTies() {
        val actions = linkedMapOf(
            Choice.discard(27) to 27, Choice.concealedKong(27) to 61, Choice.promoteKong(31) to 65,
            Choice.keep(31) to 69, Choice.chow(2) to 73, Choice.chow(3) to 74, Choice.chow(4) to 75,
            Choice.pung(4) to 71, Choice.kong(4) to 72, Choice.pass() to 68, Choice.hu(5) to 70,
        )
        assertEquals(actions, actions.keys.associateWith { actionIndex(it, 4) })
        val pass = Choice.pass()
        val hu = Choice.hu(5)
        val forecast = assertNotNull(NeuralCoachDetails.from(model("v2.5"), listOf(pass, hu, Choice.pung(4)), 4).forecast)
        assertEquals(4.0, assertNotNull(forecast.points(hu, pass)), 0.00001)
        assertEquals(-4.0, assertNotNull(forecast.points(pass, hu)), 0.00001)
        assertNull(forecast.points(Choice.chow(4), pass))
        assertEquals(Choice.pung(4), forecast.bestAlternative(pass))
        assertEquals(CoachOutcomes(88, 50, 12), forecast.actions[hu]?.outcomes)
    }

    @Test
    fun opponentCombosUseSeatOrderConditionalSharesAndOtherOnlyWhenFirst() {
        val coach = NeuralCoachDetails.from(model("v2.5"), listOf(Choice.pass()), 4)
        val combos = assertNotNull(coach.opponentCombos)
        assertEquals(listOf(50, 51, 0), combos.map { it.first().combo.score })
        assertEquals(listOf(100, 100, 100), combos.map { it.first().shareOfWins })
        assertTrue(combos.all { seat -> seat.drop(1).none { it.combo.ids.isEmpty() } })
        assertEquals(listOf(RelativeThreat.Higher, RelativeThreat.Moderate, RelativeThreat.Lower), coach.opponentThreats)
    }

    private fun cells(study: StudyState, coach: NeuralCoachDetails, width: Float, hover: Choice? = null): List<StudyCell> {
        val viewport = TableViewport(width, if (width < 500) 780f else 720f)
        val table = TableLayout.compute(viewport, env = TableLayoutEnv(width < 500, { it }, 16f) { _, _, _ -> 1f })
        return StudyOverlay.layout(TableHintState(study = study, coach = coach), table, hover) { 7f * it.length }
            .also { rows ->
                assertTrue(rows.all { it.rect.left >= table.parkBounds.left && it.rect.right <= table.parkBounds.right })
            }
    }

    @Test
    fun compareRendersForecastsAndFacesForDiscardsClaimsAndHuAfterBlindPick() {
        val pass = Choice.pass()
        val hu = Choice.hu(5)
        val scenarios = listOf(
            Choice.discard(3) to Choice.discard(5),
            pass to Choice.chow(2),
            pass to Choice.pung(4),
            pass to Choice.kong(4),
            pass to Choice.concealedKong(4),
            pass to Choice.promoteKong(4),
            hu to pass,
        )
        val blind = TableHintState(study = StudyState(compare = true, blind = true),
            ui = TableHintState.uiFor(listOf(Choice.discard(3), hu)))
        assertTrue(blind.highlightedChoices().isEmpty())
        assertTrue(blind.recommendedDiscardTypes().isEmpty())
        for (width in listOf(360f, 1280f)) for ((recommended, candidate) in scenarios) {
            val legal = listOf(recommended, candidate)
            val coach = NeuralCoachDetails.from(model("v2.5"), legal, 4)
            val study = StudyState(expanded = true, advanced = true, compare = true, recommendation = recommended, neural = true,
                previews = legal.associateWith { StudyPreview(2) })
            val revealed = cells(study, coach, width, candidate)
            assertTrue(revealed.any { it.label.startsWith("Recommended") })
            assertTrue(revealed.any { it.label.startsWith("~") && "vs. recommended" in it.label })
            assertEquals(2, revealed.count { "Win 88% · Draw 50% · >25 loss 12%" == it.label })
            if (candidate != pass) assertTrue(revealed.any { it.label.startsWith("Preview") && it.faces.isNotEmpty() })
            val pinned = cells(study.copy(pin = candidate, selected = candidate), coach, width)
            assertTrue(pinned.any { it.label.startsWith("Pinned") })
            assertTrue(pinned.any { it.label.startsWith("~") && "vs. pinned" in it.label })
            val hidden = cells(study.copy(blind = true), coach, width, candidate)
            assertFalse(hidden.any { it.label.startsWith("Recommended") || it.label.startsWith("~") })
            val afterPick = cells(study.copy(blind = true, selected = candidate), coach, width)
            assertTrue(afterPick.any { it.label.startsWith("~") && "vs. recommended" in it.label })
            val match = cells(study.copy(blind = true, selected = recommended), coach, width)
            assertTrue(match.any { it.label == "Your pick matches the recommendation" })
            assertTrue(match.any { it.label == "~0 pts vs. recommended" })
        }
    }

    @Test
    fun threatsRendersJointScoresAndLinks() {
        val study = StudyState(expanded = true, advanced = true, threats = true, neural = true)
        val newCoach = NeuralCoachDetails.from(model("v2.5"), listOf(Choice.pass()), 4)
        val new = (0..4).flatMap { cells(study.copy(page = it), newCoach, 360f) }
        assertTrue(new.any { "50 pts · 100% of their wins" in it.label })
        assertTrue(new.any { it.label == "Right · Higher relative threat" })
        assertTrue(new.any { it.pageId == firstPattern })
        assertFalse(new.any { "%" in it.label && "of their wins" !in it.label })
    }

    @Test
    fun gentleHintShowsOnlyMoreButtonAndOneLineSummaryUntilExpanded() {
        val rec = Choice.discard(3)
        val alt = Choice.discard(5)
        val legal = listOf(rec, alt)
        val coach = NeuralCoachDetails.from(model("v2.5"), legal, 4)
        val study = StudyState(recommendation = rec, neural = true, previews = legal.associateWith { StudyPreview(2) })
        val viewport = TableViewport(1280f, 720f)
        val table = TableLayout.compute(viewport, env = TableLayoutEnv(false, { it }, 16f) { _, _, _ -> 1f })
        // Tier 0: before Hint is pressed, nothing is shown.
        val idle = StudyOverlay.layout(TableHintState(study = study, coach = coach), table, null) { 7f * it.length }
        assertTrue(idle.isEmpty())
        // Tier 1: Hint active shows only the More button near Hint and 1-line gentle summary.
        val hintHit = HintButtonOverlay.Hit(1100f, 180f, 80f, 36f)
        val active = StudyOverlay.layout(
            TableHintState(study = study, coach = coach, ui = TableHintState.uiFor(listOf(rec))),
            table, null, hintHit,
        ) { 7f * it.length }
        val more = assertNotNull(active.firstOrNull { it.action == StudyAction.More })
        assertEquals("More", more.label)
        assertTrue(more.rect.right < hintHit.cx - hintHit.w * 0.5f)
        assertEquals(2, active.size)
        // Tier 1 hover explains why an alternative is worse in plain terms instead of cryptic counts or "~N pts worse".
        val recPreview = StudyPreview(2, improving = mapOf(1 to 4, 4 to 4))
        val slowerPreview = StudyPreview(2, improving = mapOf(1 to 2))
        val hovered = StudyOverlay.layout(
            TableHintState(
                study = study.copy(previews = mapOf(rec to recPreview, alt to slowerPreview)),
                coach = coach,
                ui = TableHintState.uiFor(listOf(rec)),
            ),
            table, alt, hintHit,
        ) { 7f * it.length }
        val hoverText = hovered.flatMap { it.faces.map(StudyFaces::after) + it.label }.joinToString(" ")
        assertTrue("loses draw" in hoverText && "to build sets" in hoverText, hoverText)
        assertTrue(hovered.any { cell -> cell.faces.any { 4 in it.tiles } })
        assertFalse("helpful tiles" in hoverText || "pts worse" in hoverText, hoverText)
        // Indirect 5-block lost draws (e.g. losing 1s when discarding 6s) describe the broken connected shape instead.
        val connHand = MutableList(34) { 0 }.apply { this[22] = 1; this[23] = 1; this[25] = 1 } // 5s, 6s, 8s
        val rec8s = Choice.discard(25)
        val alt6s = Choice.discard(23)
        val connCoach = NeuralCoachDetails.from(model("v2.5"), listOf(rec8s, alt6s), 4)
        val indirectLost = StudyOverlay.layout(
            TableHintState(
                study = StudyState(
                    recommendation = rec8s, neural = true, hand = connHand,
                    previews = mapOf(
                        rec8s to StudyPreview(2, improving = mapOf(18 to 4, 24 to 4, 21 to 4)), // 1s, 7s, 4s
                        alt6s to StudyPreview(2, improving = mapOf(21 to 4)),
                    ),
                ),
                coach = connCoach,
                ui = TableHintState.uiFor(listOf(rec8s)),
            ),
            table, alt6s, hintHit,
        ) { 7f * it.length }
        val indirectText = indirectLost.flatMap { it.faces.map(StudyFaces::after) + it.label }.joinToString(" ")
        assertTrue("breaks" in indirectText && "fewer draws to build sets" in indirectText, indirectText)
        assertTrue(indirectLost.any { cell -> cell.faces.any { it.tiles == listOf(22, 23) } })
        assertFalse(indirectLost.any { cell -> cell.faces.any { 18 in it.tiles } })
        // Breaking a pair with many lost draws explains the concrete hand impact without raw tile-count jargon.
        val pairHand = MutableList(34) { 0 }.apply { this[5] = 2; this[3] = 1 }
        val bigDrop = StudyPreview(2, improving = (10..21).associateWith { 4 })
        val pairBroken = StudyOverlay.layout(
            TableHintState(
                study = study.copy(hand = pairHand, previews = mapOf(rec to bigDrop, alt to StudyPreview(2, improving = mapOf(10 to 2)))),
                coach = coach,
                ui = TableHintState.uiFor(listOf(rec)),
            ),
            table, alt, hintHit,
        ) { 7f * it.length }
        val pairText = pairBroken.flatMap { it.faces.map(StudyFaces::after) + it.label }.joinToString(" ")
        assertTrue("breaks your only pair" in pairText && "far fewer draws to build sets" in pairText, pairText)
        // When the recommended discard is itself Caution/High risk, explain the risk on a second line with clickable links.
        val riskyRecCoach = coach.copy(danger = mapOf(3 to Danger.Caution), wants = mapOf(3 to listOf(0, 1, 2)))
        val riskyRec = StudyOverlay.layout(
            TableHintState(study = study, coach = riskyRecCoach, ui = TableHintState.uiFor(listOf(rec))),
            table, null, hintHit,
        ) { 7f * it.length }
        val visibleBars = riskyRec.filter { it.action == StudyAction.None && !it.transparent }
        assertEquals(2, visibleBars.size)
        val line1 = (visibleBars[0].faces.map(StudyFaces::after) + visibleBars[0].label).joinToString(" ")
        val line2 = (visibleBars[1].faces.map(StudyFaces::after) + visibleBars[1].label).joinToString(" ")
        assertFalse("Caution" in line1, line1)
        assertTrue("Caution:" in line2 && "Right may want this for" in line2, line2)
        assertTrue(riskyRec.any { it.pageId == firstPattern })
        // Already-open hands never say "opens your hand"; claiming a Chow that consumes the only pair says so.
        val pass = Choice.pass()
        val chow = Choice.chow(15) // 7p-8p-9p
        val openCoach = NeuralCoachDetails.from(model("v2.5"), listOf(pass, chow), 17)
        val openHand = MutableList(34) { 0 }.apply { this[15] = 1; this[16] = 2; this[10] = 1 }
        val openStudy = StudyState(
            recommendation = pass, neural = true, hand = openHand,
            excluded = setOf(inego.zungjunggame.engine.PatternIds.CONCEALED_HAND),
            previews = mapOf(pass to StudyPreview(2), chow to StudyPreview(1)),
        )
        val openChow = StudyOverlay.layout(
            TableHintState(study = openStudy, coach = openCoach, ui = TableHintState.uiFor(listOf(pass))),
            table, chow, hintHit,
        ) { 7f * it.length }
        val openText = openChow.flatMap { it.faces.map(StudyFaces::after) + it.label }.joinToString(" ")
        assertTrue("completes a set, but breaks your only pair" in openText, openText)
        assertFalse("opens your hand" in openText, openText)
        // Tier 2 gentle default hides raw percentage and EV point telemetry.
        val gentleCompare = cells(study.copy(expanded = true, compare = true), coach, 1280f, alt)
        assertFalse(gentleCompare.any { "Win 88%" in it.label || "vs. recommended" in it.label })
    }

    @Test
    fun stickyHoverKeepsLastHoveredOptionUntilAnotherChoiceIsHovered() {
        val rec = Choice.discard(3)
        val risky = Choice.discard(5)
        val close = Choice.discard(6)
        val legal = listOf(rec, risky, close)
        val baseCoach = NeuralCoachDetails.from(model("v2.5"), legal, 4)
        val coach = baseCoach.copy(
            danger = mapOf(3 to Danger.Safe, 5 to Danger.Caution, 6 to Danger.Safe),
            wants = mapOf(5 to listOf(0, 1, 2)),
        )
        val study = StudyState(recommendation = rec, neural = true, previews = legal.associateWith { StudyPreview(2) })
        val hints = TableHintState(study = study, coach = coach, ui = TableHintState.uiFor(listOf(rec)))
        val table = TableLayout.compute(TableViewport(1280f, 720f), env = TableLayoutEnv(false, { it }, 16f) { _, _, _ -> 1f })
        val hintHit = HintButtonOverlay.Hit(1100f, 180f, 80f, 36f)
        val panel = StudyPanel()

        // 1. Hover risky tile -> stays shown even when cursor moves anywhere on the board.
        val onRisky = panel.layout(hints, table, risky, painting = true, hintHit = hintHit, pointerX = 640f, pointerY = 90f) { 7f * it.length }
        assertNotNull(onRisky.firstOrNull { it.pageId == firstPattern })
        val awayFromRisky = panel.layout(hints, table, null, painting = true, hintHit = hintHit, pointerX = 100f, pointerY = 300f) { 7f * it.length }
        assertTrue(awayFromRisky.any { it.pageId == firstPattern })

        // 2. Hover a linkless close alternative -> also stays shown when cursor moves onto empty felt.
        val onClose = panel.layout(hints, table, close, painting = true, hintHit = hintHit, pointerX = 700f, pointerY = 90f) { 7f * it.length }
        assertTrue(onClose.any { it.faces.any { f -> f.after.contains("close alternative") } })
        val awayFromClose = panel.layout(hints, table, null, painting = true, hintHit = hintHit, pointerX = 200f, pointerY = 400f) { 7f * it.length }
        assertTrue(awayFromClose.any { it.faces.any { f -> f.after.contains("close alternative") } })

        // 3. Hover recommended tile -> returns to recommended option's info.
        val hoverRec = panel.layout(hints, table, rec, painting = true, hintHit = hintHit, pointerX = 500f, pointerY = 90f) { 7f * it.length }
        assertFalse(hoverRec.any { it.faces.any { f -> f.after.contains("close alternative") } })
    }

    @Test
    fun optionGradesMarksCloseDangerAndHidesInBlindMode() {
        val rec = Choice.discard(0)
        val close = Choice.discard(1)
        val caution = Choice.discard(2)
        val high = Choice.discard(3)
        val quiet = Choice.discard(4)
        val shantenDrop = Choice.discard(5)
        val legal = listOf(rec, close, caution, high, quiet, shantenDrop)
        val forecast = DecisionForecast(
            actions = mapOf(
                rec to ActionForecast(0.0f, CoachOutcomes(30, 50, 2), 2.0f, 0),
                close to ActionForecast(-0.02f, CoachOutcomes(29, 51, 2), 1.5f, 1),
                caution to ActionForecast(-0.04f, CoachOutcomes(28, 50, 2), 0.5f, 2),
                high to ActionForecast(-0.20f, CoachOutcomes(20, 40, 10), -1.0f, 3),
                quiet to ActionForecast(-0.04f, CoachOutcomes(28, 52, 2), -2.0f, 4),
                shantenDrop to ActionForecast(-0.10f, CoachOutcomes(22, 50, 5), -2.5f, 5),
            ),
            pointScale = 25f,
        )
        val coach = NeuralCoachDetails(
            danger = mapOf(
                0 to Danger.Safe, 1 to Danger.Safe, 2 to Danger.Caution,
                3 to Danger.High, 4 to Danger.Safe, 5 to Danger.Safe,
            ),
            readiness = null, wants = emptyMap(), prospects = emptyMap(), severe = emptySet(), wall = null,
            forecast = forecast,
        )
        val previews = legal.associateWith { if (it == shantenDrop) StudyPreview(3) else StudyPreview(2) }
        val study = StudyState(recommendation = rec, neural = true, previews = previews)
        val hints = TableHintState(study = study, coach = coach, ui = TableHintState.uiFor(listOf(rec)))

        val grades = StudyOverlay.optionGrades(hints)
        assertEquals(OptionGrade.Recommended, grades[rec])
        assertEquals(OptionGrade.Close, grades[close])
        assertEquals(OptionGrade.Caution, grades[caution])
        assertEquals(OptionGrade.Avoid, grades[high])
        assertEquals(OptionGrade.Neutral, grades[quiet])
        // Safe unready discard that drops shanten (+ indirect largeLoss bump) must NOT get an amber bar.
        assertEquals(OptionGrade.Neutral, grades[shantenDrop])

        // 1-to-1 agreement between Close bar and "close alternative" hover text.
        val table = TableLayout.compute(TableViewport(1280f, 720f), env = TableLayoutEnv(false, { it }, 16f) { _, _, _ -> 1f })
        val closeCells = StudyOverlay.layout(hints, table, close) { 7f * it.length }
        val quietCells = StudyOverlay.layout(hints, table, quiet) { 7f * it.length }
        assertTrue(closeCells.any { it.faces.any { f -> f.after.contains("close alternative") } })
        assertFalse(quietCells.any { it.faces.any { f -> f.after.contains("close alternative") } })

        // Blind practice hides all grades until the user picks.
        val blindHints = hints.copy(study = study.copy(blind = true))
        assertTrue(StudyOverlay.optionGrades(blindHints).isEmpty())
    }

    @Test
    fun opponentCombosRejectsPatternsImpossibleGivenPublicMelds() {
        val state = GameState()
        state.currentPlayer = 1 // South (You); Left is seat 0 ((1 + 3) % 4)
        state.allowChickenHands = true
        // Left has two open 3m-4m-5m chows (chow index 2: 3m-4m-5m), guaranteeing Two Identical Sequences.
        state.players[0].openChows[2] = 2

        val patternless = WinningCombo(listOf(PatternIds.CHICKEN_HAND), 1, 0)
        val pureOneSuitOnly = WinningCombo(listOf(PatternIds.PURE_ONE_SUIT), 80, 0)
        val allTriplets = WinningCombo(listOf(PatternIds.ALL_TRIPLETS), 30, 0)
        val twoIdentical = WinningCombo(listOf(PatternIds.TWO_IDENTICAL_SEQUENCES), 10, 0)
        val other = WinningCombo(emptyList(), 0, 0)
        val combos = listOf(patternless, pureOneSuitOnly, allTriplets, twoIdentical, other)

        // Neural head mistakenly puts Patternless Hand highest for Left (offset 2).
        val oppLogits = FloatArray(3 * combos.size)
        val leftBase = 2 * combos.size
        oppLogits[leftBase + 0] = 5.0f  // Patternless Hand (impossible!)
        oppLogits[leftBase + 1] = 4.0f  // Pure One-Suit without Two Identical Sequences (impossible!)
        oppLogits[leftBase + 2] = 3.0f  // All Triplets (impossible with open chows!)
        oppLogits[leftBase + 3] = 1.0f  // Two Identical Sequences (legal!)
        oppLogits[leftBase + 4] = 0.0f  // Other

        val eval = NnCoachEvaluation(
            policyLogits = FloatArray(inego.zungjunggame.engines.nn.NnInference.ACTIONS),
            selfCombos = combos,
            oppComboCondLogits = oppLogits,
        )
        val details = NeuralCoachDetails.from(eval, state, listOf(Choice.discard(0)))
        val leftCombos = details.opponentCombos!![2]
        assertTrue(leftCombos.none { PatternIds.CHICKEN_HAND in it.combo.ids })
        assertTrue(leftCombos.none { it.combo == pureOneSuitOnly })
        assertTrue(leftCombos.none { it.combo == allTriplets })
        assertEquals(twoIdentical, leftCombos.first { it.combo.ids.isNotEmpty() }.combo)
    }
}
