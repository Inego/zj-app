package inego.zungjunggame.render.hint

import inego.zungjunggame.engine.*
import inego.zungjunggame.engines.nn.NnCoachEvaluation
import inego.zungjunggame.engines.nn.WinningCombo
import inego.zungjunggame.engines.nn.actionIndex
import kotlin.math.exp
import kotlin.math.roundToInt

/** Scannable per-option quality tier for hand tiles and claim buttons. */
enum class OptionGrade { Recommended, Close, Caution, Avoid, Neutral }

internal fun NeuralCoachDetails.expectedWinningTilesInWall(preview: StudyPreview): Double? {
    val shares = wall ?: return null
    if (preview.shanten != 0 || preview.improving.isEmpty()) return null
    var expected = 0.0
    for ((tile, copies) in preview.improving) {
        val share = shares.getOrNull(tile)?.takeIf { it in 0.0..1.0 } ?: return null
        expected += copies * share
    }
    return expected
}

private fun probabilityPercent(logit: Float) = 100.0 / (1.0 + exp(-logit.toDouble()))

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

data class CoachOutcomes(val win: Double, val draw: Double, val largeLoss: Double)
data class OpponentCombo(val combo: WinningCombo, val shareOfWins: Int)
enum class RelativeThreat { Lower, Moderate, Higher }

data class ActionForecast(
    val value: Float?, val outcomes: CoachOutcomes?, val policyLogit: Float, val index: Int,
    /** Percent of wins, most likely first. Includes Other in the normalization. */
    val combosGivenWin: Map<WinningCombo, Double> = emptyMap(),
)

private fun NnCoachEvaluation.winningShares(index: Int): Map<WinningCombo, Double> {
    val logits = qComboCondLogits ?: return emptyMap()
    val offset = index * selfCombos.size
    val order = selfCombos.indices.sortedByDescending { logits[offset + it] }
    if (order.isEmpty()) return emptyMap()
    val peak = logits[offset + order.first()].toDouble()
    val weights = DoubleArray(selfCombos.size) { exp(logits[offset + it] - peak) }
    val total = weights.sum()
    return order.associate { selfCombos[it] to 100 * weights[it] / total }
}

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
    val dealInPercent: Map<Int, Double> = emptyMap(),
    val waitPercent: Map<Int, List<Double>> = emptyMap(),
    internal val discardWinScores: Map<Int, List<Set<WinningCombo>?>> = emptyMap(),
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
            val forecast = if (result.qValue != null || result.qOutcomeLogits != null || result.qComboCondLogits != null) {
                DecisionForecast(legal.associateWith { move ->
                    val index = actionIndex(move, lastDiscarded)
                    val outcomes = result.qOutcomeLogits?.let { logits ->
                        val base = index * 3
                        CoachOutcomes(probabilityPercent(logits[base]), probabilityPercent(logits[base + 1]),
                            probabilityPercent(logits[base + 2]))
                    }
                    ActionForecast(result.qValue?.get(index), outcomes, result.policyLogits[index], index,
                        result.winningShares(index))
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
            val waitPercent = result.oppWaitLogits?.let { logits ->
                tiles.associateWith { tile ->
                    List(3) { seat -> probabilityPercent(logits[seat * NUM_TILE_TYPES + tile]) }
                }
            }.orEmpty()
            val wants = waitPercent.mapValues { (_, chances) -> chances.indices.sortedByDescending { chances[it] } }
            val discardWinScores = if (state == null) emptyMap() else tiles.distinct().associateWith { tile ->
                List(NUM_PLAYERS - 1) { index ->
                    DiscardWinScores.possible(state, (state.currentPlayer + index + 1) % NUM_PLAYERS, tile)
                        ?.mapTo(linkedSetOf()) { it.components.combo(it.totalScore) }
                }
            }
            val wall = result.oppOwnerLogits?.let { z ->
                List(NUM_TILE_TYPES) { tile ->
                    val i = tile * 4
                    1.0 / (0..3).sumOf { exp((z[i + it] - z[i + 3]).toDouble()) }
                }
            }
            val prospects = linkedMapOf<WinningCombo, String>()
            fun pct(p: Double) = formatChancePercent(p * 100)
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
            val dealInPercent = result.dealInLogits?.let { logits ->
                tiles.associateWith { probabilityPercent(logits[it]) }
            }.orEmpty()
            return NeuralCoachDetails(danger, ready, wants, prospects, severe, wall,
                forecast, opponentCombos, opponentThreats, dealInPercent, waitPercent, discardWinScores)
        }
    }
}

data class StudyState(
    val excluded: Set<String> = emptySet(),
    val hand: List<Int> = emptyList(),
    val neural: Boolean = false,
    val recommendation: Choice? = null,
    val previews: Map<Choice, StudyPreview> = emptyMap(),
)

/** The first decisive check for each live alternative to giving up readiness. */
internal enum class ReadyComparison(val defensive: Boolean) {
    MissingOutcomes(false), WinDropBelowThreshold(false), NoClearRiskReduction(false),
    ImmediateDanger(true), LargeLoss(true), HigherReturn(false),
}

/** The same target informs the recommendation, alternative explanations and grades. */
internal data class StudyGoal(val combo: WinningCombo, val source: String, val percent: Double? = null)

internal fun StudyState.goal(coach: NeuralCoachDetails?): StudyGoal? {
    val preview = previews[recommendation]
    preview?.win?.let { return StudyGoal(it.components.combo(it.totalScore), "win") }
    recommendation?.let { coach.scoringForecasts(it).firstOrNull()?.let { goal -> return goal } }
    if (preview?.waits?.isNotEmpty() == true) {
        val wait = preview.waits.filter { it.score > 0 }.maxByOrNull { it.unseen } ?: return null
        return StudyGoal(wait.components.combo(wait.score), "scored wait")
    }
    val prospect = coach?.prospects?.keys?.firstOrNull { it.ids.isNotEmpty() && it.ids.none(excluded::contains) }
    return prospect?.let { StudyGoal(it, "model prospect") }
}

internal fun ActionForecast.comboPercent(combo: WinningCombo): Double? {
    val share = combosGivenWin[combo] ?: return null
    return outcomes?.win?.let { it * share / 100 }
}

/** Named combinations in model order. The probability is for winning with that exact combination. */
internal fun NeuralCoachDetails?.scoringForecasts(choice: Choice): Sequence<StudyGoal> {
    val action = this?.forecast?.actions?.get(choice) ?: return emptySequence()
    return action.combosGivenWin.keys.asSequence().filter { it.ids.isNotEmpty() }.map { combo ->
        StudyGoal(combo, "action forecast", action.comboPercent(combo))
    }
}

internal data class OpponentWait(val seat: Int, val tile: Int, val percent: Double)

internal data class DiscardThreat(val seat: Int, val exactScore: Int?, val combo: WinningCombo?)

internal fun NeuralCoachDetails.discardThreat(tile: Int): DiscardThreat? {
    val scores = discardWinScores[tile]
    val seat = wants[tile]?.firstOrNull { scores?.get(it)?.isEmpty() != true } ?: return null
    val completions = scores?.get(seat)
    val exactScore = completions?.firstOrNull()?.score?.takeIf { score -> completions.all { it.score == score } }
    return DiscardThreat(seat, exactScore, completions?.singleOrNull())
}

private fun reducesRisk(risk: Double, recommendedRisk: Double) = risk >= 5 && risk - recommendedRisk >= 3

/** Only cite a wait that the recommended discard actually helps avoid. */
internal fun NeuralCoachDetails.foldThreat(rec: Choice, readyDiscards: Set<Choice>): OpponentWait? {
    val recommendedRisk = waitPercent[rec.tile()] ?: return null
    return readyDiscards.mapNotNull { choice ->
        val tile = choice.tile()
        val chances = waitPercent[tile] ?: return@mapNotNull null
        val seat = wants[tile]?.firstOrNull {
            discardWinScores[tile]?.get(it)?.isEmpty() != true &&
                reducesRisk(chances[it], if (discardWinScores[rec.tile()]?.get(it)?.isEmpty() == true) 0.0 else recommendedRisk[it])
        }
            ?: return@mapNotNull null
        OpponentWait(seat, tile, chances[seat])
    }.maxByOrNull { it.percent }
}

private fun compareFasterAlternative(coach: NeuralCoachDetails?, rec: Choice, alt: Choice): ReadyComparison {
    val forecast = coach?.forecast ?: return ReadyComparison.MissingOutcomes
    val recOut = forecast.actions[rec]?.outcomes ?: return ReadyComparison.MissingOutcomes
    val altOut = forecast.actions[alt]?.outcomes ?: return ReadyComparison.MissingOutcomes
    if (altOut.win - recOut.win < 3) return ReadyComparison.WinDropBelowThreshold
    val recRisk = rec.takeIf { it.kind == ChoiceKind.Discard }?.let { coach.dealInPercent[it.tile()] }
    val altRisk = alt.takeIf { it.kind == ChoiceKind.Discard }?.let { coach.dealInPercent[it.tile()] }
    if (altRisk != null && recRisk != null && reducesRisk(altRisk, recRisk)) return ReadyComparison.ImmediateDanger
    if (altOut.largeLoss - recOut.largeLoss >= 2) return ReadyComparison.LargeLoss
    if ((forecast.points(rec, alt) ?: 0.0) >= 1.5) return ReadyComparison.HigherReturn
    return ReadyComparison.NoClearRiskReduction
}

internal fun StudyState.readyHandSacrifice(coach: NeuralCoachDetails?): Map<Choice, ReadyComparison> {
    val rec = recommendation?.takeIf { it.kind == ChoiceKind.Discard } ?: return emptyMap()
    if (!neural || previews[rec]?.shanten?.let { it > 0 } != true) return emptyMap()
    return previews.filter { (choice, preview) ->
        choice.kind == ChoiceKind.Discard && preview.shanten == 0 && preview.unseen > 0
    }.mapValues { (choice, _) -> compareFasterAlternative(coach, rec, choice) }
}

/** A higher-scoring payoff that justifies declining faster or immediate alternatives. */
internal data class ScoringChance(val combo: WinningCombo, val percent: Double?)

internal const val MIN_FORECAST_PERCENT = 0.5

/** Why the recommendation declines a faster, safer, or immediate alternative. */
internal sealed interface RecommendationTradeoff {
    /** Recommendation skips a legal Hu win to aim for a higher score. */
    data class SkippedWin(
        val winChoice: Choice,
        val winDetails: HandScoreDetails,
        val payoff: ScoringChance?,
    ) : RecommendationTradeoff

    /** Recommendation breaks a live ready hand (for defense or higher return). */
    data class ReadySacrifice(
        val alternatives: Map<Choice, ReadyComparison>,
        val payoff: ScoringChance?,
        val foldThreat: OpponentWait?,
    ) : RecommendationTradeoff

    /**
     * Recommendation has a higher-scoring payoff above its leading (mode) combo —
     * either dominating the mode in expected winning points (>= 2x) on its own, or
     * justifying declining a faster, higher-win-rate alternative.
     */
    data class HigherScoringUpside(
        val payoff: ScoringChance,
        val alternatives: Set<Choice> = emptySet(),
    ) : RecommendationTradeoff
}

/**
 * Pick the strongest higher-scoring payoff that justifies declining [baseline] alternatives.
 *
 * Terminal wins (`Hu`) contribute their exact score and 0% chance of any higher combo.
 * Non-terminal alternatives contribute their leading named score and predicted share/win
 * rate, so the payoff must improve both conditional share (+3pp) and overall probability.
 * Qualifying combos (at least 5% of wins and [minPercent] overall) are ranked by expected
 * score gain above the highest baseline score.
 */
internal fun StudyState.higherScoringPayoff(
    coach: NeuralCoachDetails?,
    baseline: Set<Choice>,
    minPercent: Double = MIN_FORECAST_PERCENT,
): ScoringChance? {
    val recChoice = recommendation ?: return null
    if (baseline.isEmpty()) return null
    val forecast = coach?.forecast
    val baselineScore = baseline.maxOfOrNull { choice ->
        previews[choice]?.win?.totalScore
            ?: forecast?.actions?.get(choice)?.combosGivenWin?.keys?.firstOrNull { it.ids.isNotEmpty() }?.score
            ?: return null
    } ?: return null

    if (forecast == null) {
        val wait = previews[recChoice]?.waits
            ?.filter { it.score > baselineScore && it.unseen > 0 }
            ?.maxByOrNull { it.score }
            ?: return null
        return ScoringChance(wait.components.combo(wait.score), percent = null)
    }

    val rec = forecast.actions[recChoice] ?: return null
    val win = rec.outcomes?.win ?: return null
    return rec.combosGivenWin.entries
        .filter { (combo, share) ->
            share >= 5 && combo.ids.isNotEmpty() && combo.score > baselineScore &&
                win * share / 100 >= minPercent &&
                baseline.all { choice ->
                    if (previews[choice]?.win != null) return@all true
                    val alt = forecast.actions[choice] ?: return@all false
                    val other = alt.combosGivenWin[combo] ?: return@all false
                    share - other >= 3 && win * share > (alt.outcomes?.win ?: return@all false) * other
                }
        }
        .maxByOrNull { (combo, share) -> share * (combo.score - baselineScore) }
        ?.let { ScoringChance(it.key, win * it.value / 100) }
}

internal fun StudyState.recommendationTradeoff(coach: NeuralCoachDetails?): RecommendationTradeoff? {
    val rec = recommendation ?: return null
    if (previews[rec]?.win != null) return null

    previews.entries.firstNotNullOfOrNull { (choice, preview) -> preview.win?.let { choice to it } }
        ?.let { (winChoice, winDetails) ->
            return RecommendationTradeoff.SkippedWin(
                winChoice = winChoice,
                winDetails = winDetails,
                payoff = higherScoringPayoff(coach, setOf(winChoice)),
            )
        }

    val ready = readyHandSacrifice(coach)
    if (ready.isNotEmpty()) {
        val payoff = if (ready.values.all { it == ReadyComparison.HigherReturn }) {
            higherScoringPayoff(coach, ready.keys)
        } else null
        val threat = if (ready.values.all { it.defensive }) coach?.foldThreat(rec, ready.keys) else null
        return RecommendationTradeoff.ReadySacrifice(ready, payoff, threat)
    }

    val forecast = coach?.forecast?.takeIf { neural } ?: return null
    val recAction = forecast.actions[rec] ?: return null
    val win = recAction.outcomes?.win ?: return null
    val leading = recAction.combosGivenWin.entries.firstOrNull { it.key.ids.isNotEmpty() } ?: return null
    val leadingEv = leading.value * leading.key.score

    val evDominant = recAction.combosGivenWin.entries
        .filter { (combo, share) ->
            share >= 5 && combo.ids.isNotEmpty() && combo.score > leading.key.score &&
                win * share / 100 >= MIN_FORECAST_PERCENT &&
                share * combo.score >= 2.0 * leadingEv
        }
        .maxByOrNull { (combo, share) -> share * (combo.score - leading.key.score) }
        ?.let { ScoringChance(it.key, win * it.value / 100) }
    if (evDominant != null) {
        return RecommendationTradeoff.HigherScoringUpside(evDominant)
    }

    val faster = previews.keys.filterTo(linkedSetOf()) { choice ->
        choice != rec && compareFasterAlternative(coach, rec, choice) == ReadyComparison.HigherReturn
    }
    if (faster.isEmpty()) return null
    val payoff = higherScoringPayoff(coach, faster)
        ?.takeIf { it.combo.score > leading.key.score }
        ?: return null
    return RecommendationTradeoff.HigherScoringUpside(payoff, faster)
}

internal fun List<HandScoreComponent>.combo(score: Int) = WinningCombo(
    map { it.id }.sorted(), score, firstOrNull { it.id == PatternIds.VALUE_HONOR_SETS }?.points?.div(10) ?: 0,
)
