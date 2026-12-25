package inego.zungjunggame.teavm

import com.badlogic.gdx.Gdx
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engines.EngineDecision
import inego.zungjunggame.engines.PlayingEngine
import inego.zungjunggame.engines.nn.NnPlayingEngine
import com.github.xpenatan.gdx.teavm.backends.web.BrowserFiber
import inego.zungjunggame.platform.ReverseModelManifest
import inego.zungjunggame.practice.*
import inego.zungjunggame.practice.ReverseBackendProvider.PracticeGenerationProgress
import org.teavm.jso.JSObject

internal class WebPractice : ReverseBackendProvider.PracticeGenerationRunner {
    companion object {
        fun install() {
            ReverseBackendProvider.runnerFactory = ::WebPractice
            ReverseBackendProvider.enabled = true
            PracticePathRecoveryProvider.factory = ::WebRecovery
        }
    }

    private var worker: JSObject? = null
    private var ticket = 0
    private var active = false
    override fun start(spec: PracticeExerciseSpec, seed: Long, onDone: (Result<PracticeExercise>) -> Unit) =
        start(spec, seed, {}, onDone)

    override fun start(spec: PracticeExerciseSpec, seed: Long, onProgress: (PracticeGenerationProgress) -> Unit,
                       onDone: (Result<PracticeExercise>) -> Unit) {
        active = true
        val id = ++ticket
        BrowserFiber.enter {
            val result = runCatching {
                val w = worker ?: PracticeBridge.open().also { worker = it }
                val manifest = ReverseModelManifest.ENTRIES.joinToString("|") {
                    "${it.fileName}:${it.sizeBytes}:${it.sha256}"
                }
                val ready = PracticeBridge.run(w, "init/${ReverseModelManifest.VERSION}/$manifest", PracticeBridge.feeds()) { bytes ->
                    BrowserFiber.enter {
                        if (id == ticket) {
                            onProgress(if (bytes < 0) PracticeGenerationProgress.Starting else
                                PracticeGenerationProgress.Downloading(bytes.toLong(), ReverseModelManifest.TOTAL_BYTES))
                            Gdx.graphics.requestRendering()
                        }
                    }
                }
                check(NativeOnnxPolicy.error(ready).isEmpty()) { NativeOnnxPolicy.error(ready) }
                onProgress(PracticeGenerationProgress.Generating)
                val generated = PracticeExerciseGenerator.generate(WebReverse(w), spec, seed)
                generated.exercise ?: error("exercise generation ${generated.status}: ${generated.rejections}")
            }
            if (id == ticket) {
                active = false
                if (result.isFailure) trimMemory()
                onDone(result)
                Gdx.graphics.requestRendering()
            }
        }
    }

    override fun trimMemory() {
        worker?.let { PracticeBridge.close(it) }
        worker = null
    }
    override fun cancel() {
        ticket++
        if (active) trimMemory()
        active = false
    }
    override fun dispose() { cancel(); trimMemory() }
}

private class WebReverse(private val worker: JSObject) : ReverseInferenceBackend {
    override fun dispose() {}
    private class Feed(val data: FloatArray, val shape: LongArray, val integer: Boolean)
    private fun floatTensor(data: FloatArray, shape: LongArray) = Feed(data, shape, false)
    private fun floatTensor(t: F32Tensor) = floatTensor(t.data, t.shape.map(Int::toLong).toLongArray())
    private fun longTensor(data: LongArray, shape: LongArray) = Feed(FloatArray(data.size) { data[it].toFloat() }, shape, true)

    private fun run(graph: String, vararg inputs: Pair<String, Feed>): Outputs {
        val feeds = PracticeBridge.feeds()
        for ((key, feed) in inputs) {
            val data = NativeOnnxPolicy.floats(feed.data.size)
            feed.data.forEachIndexed { i, v -> NativeOnnxPolicy.set(data, i, v) }
            PracticeBridge.put(feeds, key, data, feed.shape.joinToString(","), feed.integer)
        }
        val out = PracticeBridge.run(worker, graph, feeds) {}
        check(NativeOnnxPolicy.error(out).isEmpty()) { NativeOnnxPolicy.error(out) }
        return Outputs(out)
    }

    private class Outputs(val out: JSObject) {
        fun getValue(key: String): F32Tensor {
            val shape = PracticeBridge.shape(out, key).split(',').map(String::toInt).toIntArray()
            val data = PracticeBridge.data(out, key)
            return F32Tensor(shape, FloatArray(NativeOnnxPolicy.length(data)) { NativeOnnxPolicy.get(data, it) })
        }
    }

    override fun stage1Encode(inputs: IntArray, rows: Int, cols: Int): Stage1EncodeResult {
        val out = run("stage1_encode", *inputsOf(inputs, rows, cols))
        return Stage1EncodeResult(out.getValue("cross_k"), out.getValue("cross_v"), out.getValue("mask_add"))
    }

    override fun stage1Step(
        token: Long, kind: Long, nextKind: Long, feat: FloatArray, pos: Long,
        selfK: F32Tensor, selfV: F32Tensor,
        crossK: F32Tensor, crossV: F32Tensor, maskAdd: F32Tensor,
    ): Stage1StepResult {
        require(feat.size == 36) { "feat must have 36 elements, got ${feat.size}" }
        val out = run(
            "stage1_step",
            "token" to longScalar(token), "kind" to longScalar(kind),
            "next_kind" to longScalar(nextKind),
            "feat" to floatTensor(feat, longArrayOf(1, 1, 36)),
            "pos" to longScalar(pos),
            "self_k" to floatTensor(selfK), "self_v" to floatTensor(selfV),
            "cross_k" to floatTensor(crossK), "cross_v" to floatTensor(crossV),
            "mask_add" to floatTensor(maskAdd),
        )
        return Stage1StepResult(
            out.getValue("logits").data, out.getValue("new_k"), out.getValue("new_v"),
        )
    }

    override fun stage2Encode(inputs: IntArray, rows: Int, cols: Int): Stage2EncodeResult {
        val out = run("stage2_encode", *inputsOf(inputs, rows, cols))
        return Stage2EncodeResult(
            out.getValue("cross_k"), out.getValue("cross_v"), out.getValue("mask_add"),
            out.getValue("stage_logits").data, out.getValue("phase_logits").data,
            out.getValue("actor_logits").data, out.getValue("counts_logits"),
        )
    }

    override fun stage2State(feats: FloatArray, meta: IntArray, live: Float): Stage2StateResult {
        require(feats.size == 34 * 16) { "feats must have 34*16 elements, got ${feats.size}" }
        require(meta.size == 3) { "meta must have 3 elements, got ${meta.size}" }
        val out = run(
            "stage2_state",
            "feats" to floatTensor(feats, longArrayOf(1, 1, 34, 16)),
            "meta" to longTensor(meta.map { it.toLong() }.toLongArray(), longArrayOf(1, 1, 3)),
            "live" to floatTensor(floatArrayOf(live), longArrayOf(1, 1)),
        )
        return Stage2StateResult(out.getValue("state_embed"), out.getValue("state_tiles"))
    }

    override fun stage2Step(
        prevRow: IntArray, stage: Long, cumDraws: Long, pos: Long,
        stateEmbed: F32Tensor, stateTiles: F32Tensor,
        selfK: F32Tensor, selfV: F32Tensor,
        crossK: F32Tensor, crossV: F32Tensor, maskAdd: F32Tensor,
    ): Stage2StepResult {
        require(prevRow.size == 23) { "prevRow must have $23 fields, got ${prevRow.size}" }
        val out = run(
            "stage2_step",
            "prev_row" to longTensor(
                prevRow.map { it.toLong() }.toLongArray(), longArrayOf(1, 1, 23.toLong()),
            ),
            "stage" to longScalar(stage), "cum_draws" to longScalar(cumDraws),
            "pos" to longScalar(pos),
            "state_embed" to floatTensor(stateEmbed), "state_tiles" to floatTensor(stateTiles),
            "self_k" to floatTensor(selfK), "self_v" to floatTensor(selfV),
            "cross_k" to floatTensor(crossK), "cross_v" to floatTensor(crossV),
            "mask_add" to floatTensor(maskAdd),
        )
        return Stage2StepResult(
            out.getValue("logits").data, out.getValue("tile_logits").data,
            out.getValue("draw_tile_logits").data, out.getValue("origin_all").data,
            out.getValue("new_k"), out.getValue("new_v"),
        )
    }

    private fun inputsOf(inputs: IntArray, rows: Int, cols: Int): Array<out Pair<String, Feed>> {
        require(inputs.size == rows * cols) { "inputs size ${inputs.size} != $rows*$cols" }
        return arrayOf(
            "inputs" to longTensor(
                inputs.map { it.toLong() }.toLongArray(), longArrayOf(1, rows.toLong(), cols.toLong()),
            ),
        )
    }

    private fun longScalar(value: Long): Feed =
        longTensor(longArrayOf(value), longArrayOf(1, 1))

}

private class WebRecovery : PracticePathRecoveryRunner {
    private var ticket = 0
    override fun cancel() { ticket++ }
    override fun dispose() = cancel()

    override fun start(snapshot: GameState, goals: PracticeGoals, playerSeat: Int, engine: PlayingEngine,
                       onDone: (List<RevEvent>?) -> Unit) {
        val id = ++ticket
        BrowserFiber.enter {
            val policy = if (engine !is NnPlayingEngine) engine else object : PlayingEngine by engine {
                override fun select(state: GameState, choices: ChoiceList) =
                    EngineDecision(if (choices.size == 1) 0 else PracticeBridge.pick(engine, state, choices))
            }
            val result = runCatching {
                PracticePathRecovery.recover(snapshot, goals, playerSeat, policy) { id != ticket }
            }.getOrNull()
            if (id == ticket) {
                onDone(result)
                Gdx.graphics.requestRendering()
            }
        }
    }
}
