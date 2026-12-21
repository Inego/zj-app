package inego.zungjunggame.practice

import kotlin.math.exp
import kotlin.random.Random

/**
 * Port of `sample_completion` (KV-cached path) from
 * `training/reverse_completion.py`. The Stage-1 encode runs once per request
 * (see [ReverseGenerator]); each attempt resets only the self-attention KV
 * cache and position counter. Forced single-option steps are buffered and
 * flushed into `stage1Step` only when a sampled step needs logits — Python's
 * decode-skip optimization, preserved exactly.
 */
class Stage1Sampler(
    private val backend: ReverseInferenceBackend,
    private val encoded: Stage1EncodeResult,
) {
    fun sample(request: PracticeRequest, rng: Random): CompletionPosition {
        val view = RequestView(request)
        val state = SamplerState(view)
        val tokens = mutableListOf<Int>()
        val kinds = mutableListOf<Int>()
        val nextKinds = mutableListOf<Int>()
        val feats = mutableListOf<FloatArray>()
        fun emptyCache(): F32Tensor {
            val shape = encoded.crossK.shape
            return F32Tensor(
                intArrayOf(shape[0], shape[1], shape[2], 0, shape[4]),
                FloatArray(0),
            )
        }

        var selfK = emptyCache()
        var selfV = emptyCache()
        var processed = 0
        var lastLogits: FloatArray? = null

        fun append(kind: String, value: Int) {
            tokens += COMPLETION_OFFSETS.getValue(kind) + value
            val kindIndex = COMPLETION_KIND_ORDER.indexOf(kind)
            kinds += kindIndex
            state.advance(kind, value)
            val nextKind = state.nextKind()
            nextKinds += COMPLETION_KIND_ORDER.indexOf(nextKind)
            feats += state.stepFeat(nextKind)
        }

        append("bos", 0)
        var exhausted = true
        for (iteration in 0 until COMPLETION_MAX_TOKENS) {
            val kind = state.nextKind()
            if (kind == "end") {
                append("end", 0)
                exhausted = false
                break
            }
            val allowed = state.allowed(kind)
            val opts = allowed.indices.filter { allowed[it] }
            if (opts.isEmpty()) {
                throw CompletionRejectedException(
                    "empty mask for $kind (phase=${state.phase} actor=${state.actor} seat=${state.seat})",
                )
            }
            if (opts.size == 1) {
                append(kind, opts[0])
                continue
            }
            while (processed < tokens.size) {
                val out = backend.stage1Step(
                    token = tokens[processed].toLong(),
                    kind = kinds[processed].toLong(),
                    nextKind = nextKinds[processed].toLong(),
                    feat = feats[processed],
                    pos = processed.toLong(),
                    selfK = selfK, selfV = selfV,
                    crossK = encoded.crossK, crossV = encoded.crossV, maskAdd = encoded.maskAdd,
                )
                selfK = out.newK
                selfV = out.newV
                lastLogits = out.logits
                processed++
            }
            val logits = requireNotNull(lastLogits) { "stage1 step without logits" }
            val lo = COMPLETION_OFFSETS.getValue(kind)
            val weights = DoubleArray(opts.size) { logits[lo + opts[it]].toDouble() }
            val value = sampleWeighted(rng, opts, weights)
            append(kind, value)
        }
        if (exhausted) throw CompletionRejectedException("token budget exceeded")
        return state.toPosition()
    }

    companion object {
        /** Max-shifted softmax sampling over [options] with raw logit [scores]
         *  per option (Python `sample` helper / masked softmax). */
        fun sampleWeighted(rng: Random, options: List<Int>, scores: DoubleArray): Int {
            require(options.isNotEmpty() && options.size == scores.size)
            val high = scores.max()
            val weights = DoubleArray(scores.size) { exp(scores[it] - high) }
            return sampleByWeights(rng, options, weights)
        }

        fun sampleWeighted(rng: Random, options: List<Int>, scores: FloatArray): Int =
            sampleWeighted(rng, options, DoubleArray(scores.size) { scores[it].toDouble() })

        /** Python `sample(rng, headScores, allowed)`: score each option by
         *  `headScores[option]` (options may repeat, e.g. hand tiles), then
         *  max-shifted softmax. Empty allowed raises as a rejected attempt. */
        fun sampleFromHead(rng: Random, options: List<Int>, headScores: FloatArray): Int {
            if (options.isEmpty()) throw ReverseRejectedException("empty legal mask")
            var high = Double.NEGATIVE_INFINITY
            for (option in options) {
                val score = headScores[option].toDouble()
                if (score > high) high = score
            }
            val weights = DoubleArray(options.size) { exp(headScores[options[it]].toDouble() - high) }
            return sampleByWeights(rng, options, weights)
        }

        /** Sampling with already-positive weights (mirrors `random.choices`
         *  cumulative-bisect semantics). */
        fun <T> sampleByWeights(rng: Random, options: List<T>, weights: DoubleArray): T {
            var total = 0.0
            val cumulative = DoubleArray(weights.size)
            for (i in weights.indices) {
                total += weights[i]
                cumulative[i] = total
            }
            val x = rng.nextDouble() * total
            var index = cumulative.indexOfFirst { it > x }
            if (index < 0) index = cumulative.lastIndex
            return options[index]
        }
    }
}
