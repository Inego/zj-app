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

    override fun name(): String = "ONNX V2 policy"

    override fun clone(): PlayingEngine = NnPlayingEngine(runtime, fallback.clone())

    override fun rank(state: GameState, choices: ChoiceList): IntArray {
        if (choices.size <= 1) return IntArray(choices.size)
        if (asynchronous) return fallback.rank(state, choices)
        val report = runtime.reportDecisionMicros
        val started = report?.let { TimeSource.Monotonic.markNow() }
        val logits = runtime.infer(V2PolicyFeatures.encode(state, choices))
        val best = rankLegal(logits, actions(state, choices)) ?: return fallback.rank(state, choices)
        if (report != null && started != null) report(started.elapsedNow().inWholeMicroseconds)
        return best
    }

    override fun selectIndex(state: GameState, choices: ChoiceList): Int =
        botIndex(state, choices, rank(state, choices))

    fun requestCoachEval(state: GameState, choices: ChoiceList, done: (NnCoachEvaluation?) -> Unit) {
        runtime.requestCoach(V2PolicyFeatures.encode(state, choices), done)
    }

    fun requestRank(state: GameState, choices: ChoiceList, done: (IntArray?) -> Unit) {
        if (choices.size <= 1) {
            done(IntArray(choices.size))
            return
        }
        val actions = actions(state, choices)
        runtime.request(V2PolicyFeatures.encode(state, choices)) { logits -> done(rankLegal(logits, actions)) }
    }

    /** Match the training engine's lowest action-index tie break. */
    fun botIndex(state: GameState, choices: ChoiceList, best: IntArray): Int =
        best.minBy { actionIndex(state, choices[it]) }

    fun fallbackRank(state: GameState, choices: ChoiceList): IntArray = fallback.rank(state, choices)

    fun coachRank(state: GameState, choices: ChoiceList, evaluation: NnCoachEvaluation?): IntArray =
        rankLegal(evaluation?.policyLogits, actions(state, choices)) ?: fallbackRank(state, choices)

    private fun actions(state: GameState, choices: ChoiceList): IntArray =
        IntArray(choices.size) { actionIndex(state, choices[it]) }

    private fun rankLegal(logits: FloatArray?, actions: IntArray): IntArray? {
        if (logits == null || logits.size != NnInference.ACTIONS || logits.any { !it.isFinite() }) return null
        val best = actions.maxOf { logits[it] }
        return actions.indices.filter { logits[actions[it]] == best }.toIntArray()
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
