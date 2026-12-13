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
    val selfPatternUncondLogits: FloatArray? = null,
    val selfPatternCondLogits: FloatArray? = null,
    val dealInOver25Logits: FloatArray? = null,
    val dealInPaymentPred: FloatArray? = null,
    val dealInExtraLiabilityPred: FloatArray? = null,
    val oppPatternLogits: FloatArray? = null,
    val selfPatternIds: List<String> = emptyList(),
    val oppPatternIds: List<String> = emptyList(),
    val selfCombos: List<WinningCombo> = emptyList(),
    val selfComboCondLogits: FloatArray? = null,
    val selfWinLogit: FloatArray? = null,
) {
    companion object {
        fun read(metadata: (String) -> String? = { null }, output: (String) -> FloatArray?): NnCoachEvaluation? {
            fun ids(key: String) = metadata(key)?.removeSurrounding("[", "]")?.split(',')
                ?.map { it.trim().trim('"') }?.takeIf { list ->
                    list.distinct().size == list.size && list.all { it.startsWith("pattern-") || it == "scoring-chicken-hand" }
                }.orEmpty()
            val combos = WinningCombo.decode(metadata("zj.self_combos"))
            val own = ids("zj.self_pattern_ids")
            val opp = ids("zj.opp_pattern_ids")
            fun head(name: String, size: Int) =
                output(name)?.takeIf { it.size == size && it.all(Float::isFinite) }
            return NnCoachEvaluation(
                head(NnInference.LOGITS, NnInference.ACTIONS) ?: return null,
                head("value_logits", 53),
                head("deal_in_logits", 34),
                head("opponent_over_25_logits", 3),
                head("opp_tenpai_logits", 3),
                head("opp_wait_logits", 3 * 34),
                head("opp_over_25_any_logits", 3),
                head("opp_owner_logits", 34 * 4),
                head("self_pattern_uncond_logits", own.size),
                head("self_pattern_cond_logits", own.size),
                head("deal_in_over_25_logits", 34),
                head("deal_in_payment_pred", 34),
                head("deal_in_extra_liability_pred", 34),
                head("opp_pattern_logits", 3 * opp.size),
                own, opp, combos, head("self_combo_cond_logits", combos.size), head("self_win_logit", 1),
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

    /** Delivers one result on the game thread. Null means the runtime failed. */
    fun request(features: FloatArray, done: (FloatArray?) -> Unit) = done(infer(features))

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
        const val CHANNELS = V2PolicyFeatures.CHANNELS
        const val TILES = 34
        const val ACTIONS = 76

        /** Installed by the platform launcher before the app graph is built. */
        var open: (String) -> NnInference? = { null }
    }
}
