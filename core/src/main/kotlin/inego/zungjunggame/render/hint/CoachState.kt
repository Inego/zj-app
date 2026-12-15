package inego.zungjunggame.render.hint

import inego.zungjunggame.engine.*
import inego.zungjunggame.engines.nn.NnCoachEvaluation
import inego.zungjunggame.engines.nn.WinningCombo
import inego.zungjunggame.engines.nn.actionIndex
import kotlin.math.exp
import kotlin.math.roundToInt

enum class StudyAction { More, Advanced, Compare, Blind, Threats, Patterns, First, Second, Third, Fourth, Pin, Next, Undo, Replay, None }

/** Scannable per-option quality tier for hand tiles and claim buttons. */
enum class OptionGrade { Recommended, Close, Caution, Avoid, Neutral }

enum class Danger {
    Safe, Low, Caution, High;

    companion object {
        fun fromLogit(logit: Float): Danger {
            val risk = 1.0 / (1.0 + exp(-logit.toDouble()))
            return when {
                risk < 0.01 -> Safe
                risk < 0.05 -> Low
                risk < 0.10 -> Caution
                else -> High
            }
        }
    }
}

data class PublicSeat(val melds: List<List<Int>>, val discards: List<Int>)

data class CoachOutcomes(val win: Int, val draw: Int, val largeLoss: Int)
data class OpponentCombo(val combo: WinningCombo, val shareOfWins: Int)
enum class RelativeThreat { Lower, Moderate, Higher }

data class ActionForecast(val value: Float?, val outcomes: CoachOutcomes?, val policyLogit: Float, val index: Int)

/** Forecasts for the legal choices of one decision. */
data class DecisionForecast(val actions: Map<Choice, ActionForecast>, val pointScale: Float) {
    fun points(move: Choice, reference: Choice): Double? {
        val value = actions[move]?.value ?: return null
        val baseline = actions[reference]?.value ?: return null
        return (value.toDouble() - baseline.toDouble()) * pointScale
    }

    fun bestAlternative(reference: Choice): Choice? = actions.entries
        .filter { it.key != reference && it.value.value != null }
        .maxWithOrNull(compareBy<Map.Entry<Choice, ActionForecast>> { it.value.value }
            .thenBy { it.value.policyLogit }.thenBy { -it.value.index })?.key
}

/** Only audited signals cross the presentation boundary. */
data class NeuralCoachDetails(
    val danger: Map<Int, Danger>,
    val readiness: List<Int>?,
    val wants: Map<Int, List<Int>>,
    val prospects: Map<WinningCombo, String>,
    val severe: Set<Int>,
    val wall: List<Double>?,
    val forecast: DecisionForecast? = null,
    val opponentCombos: List<List<OpponentCombo>>? = null,
    val opponentThreats: List<RelativeThreat>? = null,
) {
    companion object {
        fun from(result: NnCoachEvaluation, state: GameState, legal: List<Choice>): NeuralCoachDetails =
            from(result, legal, state.lastDiscarded, state)

        internal fun from(
            result: NnCoachEvaluation,
            legal: List<Choice>,
            lastDiscarded: Int,
            state: GameState? = null,
        ): NeuralCoachDetails {
            fun sigmoidPercent(logit: Float) = (100.0 / (1.0 + exp(-logit.toDouble()))).roundToInt()
            val forecast = if (result.qValue != null || result.qOutcomeLogits != null) {
                DecisionForecast(legal.associateWith { move ->
                    val index = actionIndex(move, lastDiscarded)
                    val outcomes = result.qOutcomeLogits?.let { logits ->
                        val base = index * 3
                        CoachOutcomes(sigmoidPercent(logits[base]), sigmoidPercent(logits[base + 1]),
                            sigmoidPercent(logits[base + 2]))
                    }
                    ActionForecast(result.qValue?.get(index), outcomes, result.policyLogits[index], index)
                }, result.qPointScale)
            } else null
            val opponentCombos = result.oppComboCondLogits?.let { logits ->
                val size = result.selfCombos.size
                List(3) { seat ->
                    val offset = seat * size
                    val order = result.selfCombos.indices.sortedByDescending { logits[offset + it] }
                    if (order.isEmpty()) emptyList() else {
                        val peak = logits[offset + order.first()].toDouble()
                        val total = order.sumOf { exp(logits[offset + it] - peak) }
                        order.filter { result.selfCombos[it].ids.isNotEmpty() || it == order.first() }
                            .take(2).map { index ->
                                OpponentCombo(result.selfCombos[index],
                                    (100.0 * exp(logits[offset + index] - peak) / total).roundToInt())
                            }
                    }
                }
            }
            val opponentThreats = result.oppWinLogit?.let { win ->
                // Combine relative win and readiness ranks without assigning probability bands.
                fun rank(logits: FloatArray, seat: Int) = logits.count { it < logits[seat] } - logits.count { it > logits[seat] }
                val scores = List(3) { seat -> rank(win, seat) + (result.oppTenpaiLogits?.let { rank(it, seat) } ?: 0) }
                scores.map { score ->
                    when {
                        score == scores.minOrNull() && score < scores.max() -> RelativeThreat.Lower
                        score == scores.max() && score > scores.min() -> RelativeThreat.Higher
                        else -> RelativeThreat.Moderate
                    }
                }
            }
            val tiles = legal.filter { it.kind == ChoiceKind.Discard }.map { it.tile() }
            val danger = result.dealInLogits?.let { logits ->
                tiles.associateWith { Danger.fromLogit(logits[it]) }
            }.orEmpty()
            val ready = result.oppTenpaiLogits?.let { z -> (0..2).sortedByDescending { z[it] } }
            val wants = result.oppWaitLogits?.let { z ->
                tiles.associateWith { t -> (0..2).sortedByDescending { z[it * NUM_TILE_TYPES + t] } }
            }.orEmpty()
            val wall = result.oppOwnerLogits?.let { z ->
                List(NUM_TILE_TYPES) { tile ->
                    val i = tile * 4
                    1.0 / (0..3).sumOf { exp((z[i + it] - z[i + 3]).toDouble()) }
                }
            }
            val prospects = linkedMapOf<WinningCombo, String>()
            fun pct(p: Double) = if (p < 0.005) "<1%" else "${(p * 100.0).roundToInt()}%"
            val joint = result.selfComboCondLogits
            if (joint != null && joint.isNotEmpty()) {
                val top = joint.max()
                val total = joint.sumOf { exp((it - top).toDouble()) }
                val win = result.selfWinLogit?.firstOrNull()?.let { 1.0 / (1.0 + exp(-it.toDouble())) }
                for (i in joint.indices.sortedByDescending { joint[it] }) {
                    val combo = result.selfCombos[i]
                    if (combo.ids.isEmpty() && joint[i] != top) continue
                    val mix = exp((joint[i] - top).toDouble()) / total
                    prospects[combo] = if (win != null) {
                        "${pct(win * mix)} (${pct(mix)} of wins)"
                    } else {
                        "${pct(mix)} of wins"
                    }
                }
            }
            val extra = result.dealInExtraLiabilityPred
            val high = result.dealInOver25Logits
            val severe = if (extra == null || high == null || tiles.size < 2) emptySet() else {
                val mean = tiles.map { extra[it] }.average()
                val typical = tiles.map { high[it] }.sorted()[(tiles.size - 1) / 2]
                tiles.filter { danger[it] in listOf(Danger.Caution, Danger.High) &&
                    extra[it] > 1.5 * mean && high[it] > typical }.toSet()
            }
            return NeuralCoachDetails(danger, ready, wants, prospects, severe, wall,
                forecast, opponentCombos, opponentThreats)
        }
    }
}

data class StudyState(
    val expanded: Boolean = false,
    val advanced: Boolean = false,
    val compare: Boolean = false,
    val blind: Boolean = false,
    val patterns: Boolean = false,
    val focus: WinningCombo? = null,
    val excluded: Set<String> = emptySet(),
    val hand: List<Int> = emptyList(),
    val threats: Boolean = false,
    val canUndo: Boolean = false,
    val neural: Boolean = false,
    val selected: Choice? = null,
    val pin: Choice? = null,
    val recommendation: Choice? = null,
    val page: Int = 0,
    val previews: Map<Choice, StudyPreview> = emptyMap(),
    val seats: List<PublicSeat> = emptyList(),
    val exactOptions: List<WinningCombo> = emptyList(),
) {
    val inspecting get() = compare || threats || patterns
    val hidden get() = blind && selected == null
}

internal fun List<HandScoreComponent>.combo(score: Int) = WinningCombo(
    map { it.id }.sorted(), score, firstOrNull { it.id == PatternIds.VALUE_HONOR_SETS }?.points?.div(10) ?: 0,
)

internal fun StudyState.options(coach: NeuralCoachDetails?): List<WinningCombo> {
    if (previews.values.any { it.shanten <= 1 }) return exactOptions
    return coach?.prospects.orEmpty().keys.filter { it.ids.none(excluded::contains) }.take(4)
}

/** Compute once per decision. Direct wins and waits precede longer routes. */
internal fun Collection<StudyPreview>.winningOptions(): List<WinningCombo> {
    val options = linkedSetOf<WinningCombo>()
    for (preview in this) preview.win?.let { options.add(it.components.combo(it.totalScore)) }
    fun collect(waits: Sequence<ScoredWait>) {
        val counts = linkedMapOf<WinningCombo, Int>()
        for (wait in waits) {
            val draw = wait.components.combo(wait.score)
            val claim = wait.claimComponents.combo(wait.claimScore)
            if (draw.score > 0) counts[draw] = (counts[draw] ?: 0) + wait.unseen
            if (claim.score > 0 && draw != claim) counts[claim] = (counts[claim] ?: 0) + wait.unseen
        }
        options.addAll(counts.keys.sortedByDescending { counts[it] })
    }
    collect(asSequence().flatMap { it.waits })
    collect(asSequence().flatMap { it.lines }.map { it.wait })
    return options.take(4)
}

internal fun StudyState.contributors(): Set<Int> {
    val ids = focus?.ids ?: return emptySet()
    val specific = ids.filterNot { it == PatternIds.CONCEALED_HAND }.ifEmpty { ids }
    return specific.flatMap { contributors(it) }.toSet()
}

internal fun StudyState.contributors(id: String): Set<Int> {
    val suit = (0..2).maxBy { s -> (0..8).sumOf { hand[s * 9 + it] } }
    return hand.indices.filter { t ->
        val terminal = t >= 27 || t % 9 in listOf(0, 8)
        hand[t] > 0 && when {
            id == PatternIds.NO_TERMINALS -> !terminal
            id == PatternIds.MIXED_ONE_SUIT -> t >= 27 || t / 9 == suit
            id in listOf(PatternIds.PURE_ONE_SUIT, PatternIds.NINE_GATES, PatternIds.NINE_TILE_STRAIGHT) -> t / 9 == suit
            id.startsWith(PatternIds.DRAGONS) -> t >= 31
            id.startsWith(PatternIds.WINDS) -> t in 27..30
            id == PatternIds.ALL_HONORS || id == PatternIds.VALUE_HONOR_SETS -> t >= 27
            id.startsWith(PatternIds.TERMINALS_GROUP) || id == PatternIds.THIRTEEN_TERMINALS -> terminal
            id == PatternIds.SEVEN_PAIRS || id.startsWith("pattern-4.") ||
                id.startsWith(PatternIds.SIMILAR_TRIPLETS) || id.startsWith(PatternIds.CONSECUTIVE_TRIPLETS) -> hand[t] >= 2
            id == PatternIds.CONCEALED_HAND -> true
            id == PatternIds.CHICKEN_HAND -> false
            else -> t < 27 && (-2..2).any { d -> d != 0 && t % 9 + d in 0..8 && hand[t + d] > 0 }
        }
    }.toSet()
}
