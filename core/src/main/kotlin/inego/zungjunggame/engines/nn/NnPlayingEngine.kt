package inego.zungjunggame.engines.nn

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engines.PlayingEngine
import kotlin.time.TimeSource

/** Reuses a platform session across bots, hints, and synchronous policy clones. */
class NnPlayingEngine(
    private val runtime: NnInference,
    private val fallback: PlayingEngine,
) : PlayingEngine {
    val asynchronous: Boolean get() = runtime.asynchronous

    override fun name(): String = "ONNX V3 policy"

    override fun clone(): PlayingEngine = NnPlayingEngine(runtime, fallback.clone())

    override fun rank(state: GameState, choices: ChoiceList): IntArray {
        if (choices.size <= 1) return IntArray(choices.size)
        if (asynchronous) return fallback.rank(state, choices)
        val report = runtime.reportDecisionMicros
        val started = report?.let { TimeSource.Monotonic.markNow() }
        val logits = runtime.infer(V3PolicyFeatures.encode(state, choices))
        val best = rankLegal(logits, actions(state, choices)) ?: return fallback.rank(state, choices)
        if (report != null && started != null) report(started.elapsedNow().inWholeMicroseconds)
        return best
    }

    override fun selectIndex(state: GameState, choices: ChoiceList): Int =
        botIndex(state, choices, rank(state, choices))

    fun requestCoachEval(state: GameState, choices: ChoiceList, done: (NnCoachEvaluation?) -> Unit) {
        runtime.requestCoach(V3PolicyFeatures.encode(state, choices), done)
    }

    fun requestRank(state: GameState, choices: ChoiceList, done: (IntArray?) -> Unit) {
        if (choices.size <= 1) {
            done(IntArray(choices.size))
            return
        }
        val actions = actions(state, choices)
        runtime.request(V3PolicyFeatures.encode(state, choices)) { logits -> done(rankLegal(logits, actions)) }
    }

    /** Match the training engine's lowest action-index tie break. */
    fun botIndex(state: GameState, choices: ChoiceList, best: IntArray): Int =
        best.minBy { actionIndex(state, choices[it]) }

    fun fallbackRank(state: GameState, choices: ChoiceList): IntArray = fallback.rank(state, choices)

    fun coachRank(state: GameState, choices: ChoiceList, evaluation: NnCoachEvaluation?): IntArray =
        rankLegal(evaluation?.policyLogits, actions(state, choices)) ?: fallbackRank(state, choices)

    /**
     * Synchronous batched deterministic selection for [count] decisions (`choices[i].size >= 2`).
     * Writes the chosen choice index into `outIndices[0 until count]`.
     */
    fun selectIndicesBatch(
        states: Array<GameState>,
        choices: Array<ChoiceList>,
        count: Int,
        outIndices: IntArray,
    ) {
        if (count <= 0) return
        val features = packBatchFeatures(states, choices, count)
        val logits = if (asynchronous) null else runtime.inferBatch(features, count)
        for (i in 0 until count) {
            val act = actions(states[i], choices[i])
            val best = rankLegalSlice(logits, i * NnInference.ACTIONS, act)
                ?: fallback.rank(states[i], choices[i])
            outIndices[i] = botIndex(states[i], choices[i], best)
        }
    }

    /**
     * Asynchronous batched deterministic selection for [count] decisions (`choices[i].size >= 2`).
     * Invokes [done] with an `IntArray(count)` of chosen choice indices.
     * Callers must keep `states[0 until count]` and `choices[0 until count]` unchanged until [done] fires.
     */
    fun requestSelectIndicesBatch(
        states: Array<GameState>,
        choices: Array<ChoiceList>,
        count: Int,
        done: (IntArray) -> Unit,
    ) {
        if (count <= 0) {
            done(IntArray(0))
            return
        }
        val features = packBatchFeatures(states, choices, count)
        val actionLists = Array(count) { i -> actions(states[i], choices[i]) }
        runtime.requestBatch(features, count) { logits ->
            val out = IntArray(count)
            for (i in 0 until count) {
                val best = rankLegalSlice(logits, i * NnInference.ACTIONS, actionLists[i])
                    ?: fallback.rank(states[i], choices[i])
                out[i] = botIndex(states[i], choices[i], best)
            }
            done(out)
        }
    }

    private fun packBatchFeatures(
        states: Array<GameState>,
        choices: Array<ChoiceList>,
        count: Int,
    ): FloatArray {
        val stride = V3PolicyFeatures.SIZE
        val packed = FloatArray(count * stride)
        for (i in 0 until count) {
            V3PolicyFeatures.encode(states[i], choices[i]).copyInto(packed, i * stride)
        }
        return packed
    }

    private fun actions(state: GameState, choices: ChoiceList): IntArray =
        IntArray(choices.size) { actionIndex(state, choices[it]) }

    private fun rankLegal(logits: FloatArray?, actions: IntArray): IntArray? =
        if (logits != null && logits.size == NnInference.ACTIONS) rankLegalSlice(logits, 0, actions) else null

    private fun rankLegalSlice(logits: FloatArray?, offset: Int, actions: IntArray): IntArray? {
        if (logits == null || offset + NnInference.ACTIONS > logits.size) return null
        for (k in 0 until NnInference.ACTIONS) {
            if (!logits[offset + k].isFinite()) return null
        }
        var best = Float.NEGATIVE_INFINITY
        for (a in actions) {
            val v = logits[offset + a]
            if (v > best) best = v
        }
        var count = 0
        for (a in actions) {
            if (logits[offset + a] == best) count++
        }
        val out = IntArray(count)
        var p = 0
        for (i in actions.indices) {
            if (logits[offset + actions[i]] == best) out[p++] = i
        }
        return out
    }

}

/** The exported policy and counterfactual heads share this action vocabulary. */
internal fun actionIndex(state: GameState, choice: Choice): Int =
    actionIndex(choice, state.lastDiscarded)

internal fun actionIndex(choice: Choice, lastDiscarded: Int): Int = when (choice.kind) {
    ChoiceKind.Discard -> choice.tile()
    ChoiceKind.ConcealedKong, ChoiceKind.PromoteKong -> 34 + choice.tile()
    ChoiceKind.Pass -> 68
    ChoiceKind.Keep -> 69
    ChoiceKind.Hu -> 70
    ChoiceKind.Pung -> 71
    ChoiceKind.Kong -> 72
    ChoiceKind.Chow -> 75 - (lastDiscarded - choice.chowFirstTile())
}
