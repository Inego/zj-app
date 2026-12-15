package inego.zungjunggame.render.hint

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.StudyPreview
import inego.zungjunggame.engines.nn.NnCoachEvaluation
import inego.zungjunggame.engines.nn.WinningCombo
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
    fun opponentCombosUseSeatOrderConditionalSharesAndOtherOnlyWhenFirst() {
        val coach = NeuralCoachDetails.from(model("v2.5"), listOf(Choice.pass()), 4)
        val combos = assertNotNull(coach.opponentCombos)
        assertEquals(listOf(50, 51, 0), combos.map { it.first().combo.score })
        assertEquals(listOf(100, 100, 100), combos.map { it.first().shareOfWins })
        assertTrue(combos.all { seat -> seat.drop(1).none { it.combo.ids.isEmpty() } })
        assertEquals(listOf(RelativeThreat.Higher, RelativeThreat.Moderate, RelativeThreat.Lower), coach.opponentThreats)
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
                rec to ActionForecast(0.0f, CoachOutcomes(30.0, 50.0, 2.0), 2.0f, 0),
                close to ActionForecast(-0.02f, CoachOutcomes(29.0, 51.0, 2.0), 1.5f, 1),
                caution to ActionForecast(-0.04f, CoachOutcomes(28.0, 50.0, 2.0), 0.5f, 2),
                high to ActionForecast(-0.20f, CoachOutcomes(20.0, 40.0, 10.0), -1.0f, 3),
                quiet to ActionForecast(-0.04f, CoachOutcomes(28.0, 52.0, 2.0), -2.0f, 4),
                shantenDrop to ActionForecast(-0.10f, CoachOutcomes(22.0, 50.0, 5.0), -2.5f, 5),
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
    }

    @Test
    fun androidHintTapFollowUsesParallaxDeadzoneAndDampedNudge() {
        val hit = HintButtonOverlay.Hit(cx = 500f, cy = 200f, w = 80f, h = 40f)
        // Slight downward touch (typical capacitive parallax) stays inside deadzone -> no movement.
        assertEquals(null, HintButtonOverlay.computeTapFollowTarget(hit, pressX = 505f, pressY = 195f, parallaxY = 3f))
        // Off-center tap beyond deadzone nudges gently (half of excess) without jumping to the edge.
        val nudged = assertNotNull(
            HintButtonOverlay.computeTapFollowTarget(hit, pressX = 538f, pressY = 200f, parallaxY = 3f),
        )
        assertTrue(nudged.first > hit.cx && nudged.first < 538f)
        assertEquals(hit.cy, nudged.second, 0.01f)
    }
}
