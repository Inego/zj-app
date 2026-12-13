package inego.zungjunggame.render.hint

import inego.zungjunggame.engine.*
import inego.zungjunggame.engines.nn.NnCoachEvaluation
import kotlin.math.exp

enum class StudyAction { Compare, Blind, Threats, Pin, Next, Undo, Replay, None }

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

/** Only qualitative, audited signals cross the presentation boundary. */
data class NeuralCoachDetails(
    val danger: Map<Int, Danger>,
    val readiness: List<Int>?,
    val wants: Map<Int, List<Int>>,
    val wall: List<Double>?,
) {
    companion object {
        fun from(result: NnCoachEvaluation, legal: List<Choice>): NeuralCoachDetails {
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
            return NeuralCoachDetails(danger, ready, wants, wall)
        }
    }
}

data class StudyState(
    val compare: Boolean = false,
    val blind: Boolean = false,
    val threats: Boolean = false,
    val canUndo: Boolean = false,
    val neural: Boolean = false,
    val selected: Choice? = null,
    val pin: Choice? = null,
    val recommendation: Choice? = null,
    val page: Int = 0,
    val previews: Map<Choice, StudyPreview> = emptyMap(),
    val seats: List<PublicSeat> = emptyList(),
) {
    val inspecting get() = compare || threats
    val hidden get() = blind && selected == null
}
