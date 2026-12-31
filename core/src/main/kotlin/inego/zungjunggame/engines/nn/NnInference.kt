package inego.zungjunggame.engines.nn

import com.badlogic.gdx.utils.Disposable
import com.badlogic.gdx.utils.JsonReader

data class WinningCombo(val ids: List<String>, val score: Int, val honors: Int = 0) {
    companion object {
        fun decode(json: String?): List<WinningCombo> {
            if (json == null) return emptyList()
            return runCatching {
                val table = JsonReader().parse(json)
                List(table.size) { i ->
                    val item = table[i]
                    require(item.getInt("id") == i)
                    val ids = item["pattern_ids"].asStringArray().toList()
                    val points = item.getInt("score")
                    require(if (i == table.size - 1) ids.isEmpty() && points == 0 else ids.isNotEmpty() && points > 0)
                    WinningCombo(ids, points, item.getInt("value_honor_count"))
                }
            }.getOrDefault(emptyList())
        }
    }
}

/** Raw row-major logits. Older checkpoints omit some or all auxiliary heads. */
class NnCoachEvaluation(
    val policyLogits: FloatArray,
    val valueLogits: FloatArray? = null,
    val dealInLogits: FloatArray? = null,
    val opponentOver25Logits: FloatArray? = null,
    val oppTenpaiLogits: FloatArray? = null,
    val oppWaitLogits: FloatArray? = null,
    val oppOver25AnyLogits: FloatArray? = null,
    val oppOwnerLogits: FloatArray? = null,
    val dealInOver25Logits: FloatArray? = null,
    val dealInPaymentPred: FloatArray? = null,
    val dealInExtraLiabilityPred: FloatArray? = null,
    val selfCombos: List<WinningCombo> = emptyList(),
    val selfComboCondLogits: FloatArray? = null,
    val selfWinLogit: FloatArray? = null,
    val qValue: FloatArray? = null,
    val qOutcomeLogits: FloatArray? = null,
    val qComboDelta: FloatArray? = null,
    val qComboCondLogits: FloatArray? = null,
    val oppWinLogit: FloatArray? = null,
    val oppComboCondLogits: FloatArray? = null,
    val qPointScale: Float = 25f,
    val qNoiseFloor: Float? = null,
) {
    companion object {
        private val outcomes = listOf("win", "draw", "large_loss")

        fun read(metadata: (String) -> String? = { null }, output: (String) -> FloatArray?): NnCoachEvaluation? {
            val combos = WinningCombo.decode(metadata("zj.self_combos"))
            fun head(name: String, size: Int) =
                output(name)?.takeIf { it.size == size && it.all(Float::isFinite) }
            val actions = NnInference.ACTIONS
            val comboCount = combos.size
            fun positive(key: String) = metadata(key)?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f }
            val channels = metadata("zj.q_outcomes")?.let { json ->
                runCatching { JsonReader().parse(json).asStringArray().toList() }.getOrNull()
            } ?: outcomes.takeIf { metadata("zj.q_outcomes") == null }
            val outcomeLogits = if (channels?.size == outcomes.size && channels.toSet() == outcomes.toSet()) {
                head("q_outcomes_logits", actions * outcomes.size)?.let { raw ->
                    val index = outcomes.map(channels::indexOf)
                    FloatArray(raw.size) { i -> raw[i / outcomes.size * outcomes.size + index[i % outcomes.size]] }
                }
            } else null
            val relativeSeats = listOf(1, 2, 3)
            val seats = metadata("zj.opp_seats")?.let { json ->
                runCatching { JsonReader().parse(json).asIntArray().toList() }.getOrNull()
            } ?: relativeSeats.takeIf { metadata("zj.opp_seats") == null }
            fun opponentHead(name: String, width: Int): FloatArray? {
                if (seats?.size != 3 || seats.toSet() != relativeSeats.toSet()) return null
                val raw = head(name, 3 * width) ?: return null
                val order = relativeSeats.map(seats::indexOf)
                return FloatArray(raw.size) { raw[order[it / width] * width + it % width] }
            }
            return NnCoachEvaluation(
                head(NnInference.LOGITS, NnInference.ACTIONS) ?: return null,
                head("value_logits", 53),
                head("deal_in_logits", 34),
                head("opponent_over_25_logits", 3),
                head("opp_tenpai_logits", 3),
                opponentHead("opp_wait_logits", NnInference.TILES),
                head("opp_over_25_any_logits", 3),
                head("opp_owner_logits", 34 * 4),
                head("deal_in_over_25_logits", 34),
                head("deal_in_payment_pred", 34),
                head("deal_in_extra_liability_pred", 34),
                combos, head("self_combo_cond_logits", combos.size), head("self_win_logit", 1),
                qValue = head("q_value", actions),
                qOutcomeLogits = outcomeLogits,
                qComboDelta = if (comboCount > 0) head("q_combo_delta", actions * comboCount) else null,
                qComboCondLogits = if (comboCount > 0) head("q_combo_cond_logits", actions * comboCount) else null,
                oppWinLogit = opponentHead("opp_win_logit", 1),
                oppComboCondLogits = if (comboCount > 0) opponentHead("opp_combo_cond_logits", comboCount) else null,
                qPointScale = positive("zj.q_point_scale") ?: 25f,
                qNoiseFloor = positive("zj.q_noise_floor"),
            )
        }
    }
}

/** Platform session shared by V2.1 and V2.2 engines. */
interface NnInference : Disposable {
    val asynchronous: Boolean get() = false

    /**
     * How far this session is from answering. The default is the native
     * behaviour: `open` has already built the session when it returns.
     */
    val load: NnLoad get() = NnLoad.Ready
    val reportDecisionMicros: ((Long) -> Unit)? get() = null

    fun infer(features: FloatArray): FloatArray? = null

    /**
     * Synchronous batched policy logits for [batchSize] packed `[B, CHANNELS, TILES]`
     * inputs, returning a flat `FloatArray(batchSize * ACTIONS)` or null on failure.
     */
    fun inferBatch(features: FloatArray, batchSize: Int): FloatArray? {
        if (batchSize <= 0) return FloatArray(0)
        if (batchSize == 1) return infer(features)
        val stride = CHANNELS * TILES
        val out = FloatArray(batchSize * ACTIONS)
        val single = FloatArray(stride)
        for (b in 0 until batchSize) {
            features.copyInto(single, 0, b * stride, (b + 1) * stride)
            val logits = infer(single) ?: return null
            logits.copyInto(out, b * ACTIONS)
        }
        return out
    }

    /** Delivers one result on the game thread. Null means the runtime failed. */
    fun request(features: FloatArray, done: (FloatArray?) -> Unit) = done(infer(features))

    /**
     * Delivers batched policy logits (`batchSize * ACTIONS` floats) asynchronously
     * without requiring a render frame wake. Null means the runtime failed.
     */
    fun requestBatch(features: FloatArray, batchSize: Int, done: (FloatArray?) -> Unit) =
        done(inferBatch(features, batchSize))

    fun evaluateCoach(features: FloatArray): NnCoachEvaluation? =
        infer(features)?.let { NnCoachEvaluation(it) }

    fun requestCoach(features: FloatArray, done: (NnCoachEvaluation?) -> Unit) {
        if (asynchronous) request(features) { logits -> done(logits?.let { NnCoachEvaluation(it) }) }
        else done(evaluateCoach(features))
    }

    companion object {
        const val CATALOG = "nn/index.txt"
        const val FEATURES = "features"
        const val LOGITS = "policy_logits"
        const val CHANNELS = V3PolicyFeatures.CHANNELS
        const val TILES = 34
        const val ACTIONS = 76

        /** Installed by the platform launcher before the app graph is built. */
        var open: (String) -> NnInference? = { null }
    }
}
