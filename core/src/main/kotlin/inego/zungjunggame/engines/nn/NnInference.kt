package inego.zungjunggame.engines.nn

import com.badlogic.gdx.utils.Disposable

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
) {
    companion object {
        fun read(output: (String) -> FloatArray?): NnCoachEvaluation? {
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
