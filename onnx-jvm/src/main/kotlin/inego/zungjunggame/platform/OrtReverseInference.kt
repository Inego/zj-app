package inego.zungjunggame.platform

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import inego.zungjunggame.practice.F32Tensor
import inego.zungjunggame.practice.ReverseInferenceBackend
import inego.zungjunggame.practice.Stage1EncodeResult
import inego.zungjunggame.practice.Stage1StepResult
import inego.zungjunggame.practice.Stage2EncodeResult
import inego.zungjunggame.practice.Stage2StateResult
import inego.zungjunggame.practice.Stage2StepResult
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * JVM/Android ONNX Runtime implementation of [ReverseInferenceBackend] over
 * the five fp16w reverse graphs (weight-only FP16 storage, FP32 compute —
 * see zj-nn Task 2.1 report). Shared by desktop (`lwjgl3`) and Android
 * consumers exactly like [OrtCpuInference]: a bare source tree compiled into
 * each consumer, owning only session/tensor lifecycle.
 */
class OrtReverseInference private constructor(
    private val environment: OrtEnvironment,
    private val sessions: Map<String, OrtSession>,
) : ReverseInferenceBackend {

    constructor(directory: File, threads: Int = 1) : this(
        OrtEnvironment.getEnvironment(),
        loadSessionsFromDirectory(directory, threads),
    )

    constructor(graphBytes: Map<String, ByteArray>, threads: Int = 1) : this(
        OrtEnvironment.getEnvironment(),
        loadSessions(graphBytes, threads),
    )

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
        require(prevRow.size == FIELD_COUNT) { "prevRow must have $FIELD_COUNT fields, got ${prevRow.size}" }
        val out = run(
            "stage2_step",
            "prev_row" to longTensor(
                prevRow.map { it.toLong() }.toLongArray(), longArrayOf(1, 1, FIELD_COUNT.toLong()),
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

    // Sessions are reused on the runner's single worker. Bind cancellation
    // only for this deal, so a retry can reuse the same sessions immediately.
    private var activeDeal: CancelSignal? = null

    internal fun <T> withCancellation(signal: CancelSignal, block: () -> T): T {
        check(activeDeal == null)
        activeDeal = signal
        return try {
            block()
        } finally {
            activeDeal = null
        }
    }

    private var disposed = false

    override fun dispose() {
        if (disposed) return
        disposed = true
        sessions.values.forEach { it.close() }
    }

    // ------------------------------------------------------------ tensor plumbing

    private fun inputsOf(inputs: IntArray, rows: Int, cols: Int): Array<out Pair<String, OnnxTensor>> {
        require(inputs.size == rows * cols) { "inputs size ${inputs.size} != $rows*$cols" }
        return arrayOf(
            "inputs" to longTensor(
                inputs.map { it.toLong() }.toLongArray(), longArrayOf(1, rows.toLong(), cols.toLong()),
            ),
        )
    }

    private fun longScalar(value: Long): OnnxTensor =
        longTensor(longArrayOf(value), longArrayOf(1, 1))

    private fun floatTensor(data: FloatArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), shape)

    // No copy: ORT only reads feed buffers (same pattern as OrtCpuInference),
    // and cross/self K/V are ~1-2 MB per step.
    private fun floatTensor(tensor: F32Tensor): OnnxTensor =
        floatTensor(tensor.data, tensor.shape.map { it.toLong() }.toLongArray())

    private fun longTensor(data: LongArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(environment, LongBuffer.wrap(data), shape)

    private fun run(graph: String, vararg feeds: Pair<String, OnnxTensor>): Map<String, F32Tensor> {
        val session = sessions.getValue(graph)
        val feedMap = feeds.toMap()
        try {
            if (activeDeal?.isCancelled == true) {
                throw java.util.concurrent.CancellationException("Practice generation cancelled")
            }
            session.run(feedMap).use { result ->
                return session.outputNames.associateWith { name ->
                    val tensor = result.get(name).orElse(null) as? OnnxTensor
                        ?: throw IllegalStateException("$graph: missing output $name")
                    // Actual runtime shape (declared outputInfo carries -1 dynamics).
                    val shape = tensor.info.shape
                    val buffer = tensor.floatBuffer
                    val data = FloatArray(buffer.remaining())
                    buffer.get(data)
                    F32Tensor(shape.map { it.toInt() }.toIntArray(), data)
                }
            }
        } finally {
            feedMap.values.forEach { it.close() }
        }
    }

    companion object {
        val GRAPHS = listOf("stage1_encode", "stage1_step", "stage2_encode", "stage2_state", "stage2_step")

        /** Stage-2 FIELDS count (event..score_hi3). */
        const val FIELD_COUNT = 23

        private val INT64_INPUTS = setOf(
            "inputs", "token", "kind", "next_kind", "pos", "meta", "prev_row", "stage", "cum_draws",
        )

        private data class GraphSpec(val schema: String, val inputs: Set<String>, val outputs: Set<String>)

        private val SPECS = mapOf(
            "stage1_encode" to GraphSpec(
                "stage1-completion-v1", setOf("inputs"), setOf("cross_k", "cross_v", "mask_add"),
            ),
            "stage1_step" to GraphSpec(
                "stage1-completion-v1",
                setOf("token", "kind", "next_kind", "feat", "pos", "self_k", "self_v", "cross_k", "cross_v", "mask_add"),
                setOf("logits", "new_k", "new_v"),
            ),
            "stage2_encode" to GraphSpec(
                "stage2-v2", setOf("inputs"),
                setOf("cross_k", "cross_v", "mask_add", "stage_logits", "phase_logits", "actor_logits", "counts_logits"),
            ),
            "stage2_state" to GraphSpec(
                "stage2-v2", setOf("feats", "meta", "live"), setOf("state_embed", "state_tiles"),
            ),
            "stage2_step" to GraphSpec(
                "stage2-v2",
                setOf("prev_row", "stage", "cum_draws", "pos", "state_embed", "state_tiles", "self_k", "self_v", "cross_k", "cross_v", "mask_add"),
                setOf("logits", "tile_logits", "draw_tile_logits", "origin_all", "new_k", "new_v"),
            ),
        )

        private fun loadSessionsFromDirectory(directory: File, threads: Int): Map<String, OrtSession> {
            val environment = OrtEnvironment.getEnvironment()
            val sessions = LinkedHashMap<String, OrtSession>()
            try {
                for ((name, spec) in SPECS) {
                    val file = File(directory, "$name.onnx")
                    require(file.isFile) { "missing reverse model: ${file.absolutePath}" }
                    // Load from native file path instead of ByteArray so Android does not
                    // duplicate 41 MiB of weights on the ART/Dalvik heap before native init.
                    val session = OrtSession.SessionOptions().use { options ->
                        options.setIntraOpNumThreads(threads)
                        options.setInterOpNumThreads(1)
                        environment.createSession(file.absolutePath, options)
                    }
                    sessions[name] = session
                    validate(name, spec, session)
                }
                return sessions
            } catch (error: Exception) {
                sessions.values.forEach { runCatching { it.close() } }
                throw error
            }
        }

        private fun loadSessions(graphBytes: Map<String, ByteArray>, threads: Int): Map<String, OrtSession> {
            require(graphBytes.keys == SPECS.keys) {
                "expected graphs ${SPECS.keys}, got ${graphBytes.keys}"
            }
            val environment = OrtEnvironment.getEnvironment()
            val sessions = LinkedHashMap<String, OrtSession>()
            try {
                for ((name, spec) in SPECS) {
                    val session = OrtSession.SessionOptions().use { options ->
                        options.setIntraOpNumThreads(threads)
                        options.setInterOpNumThreads(1)
                        environment.createSession(graphBytes.getValue(name), options)
                    }
                    sessions[name] = session
                    validate(name, spec, session)
                }
                return sessions
            } catch (error: Exception) {
                sessions.values.forEach { runCatching { it.close() } }
                throw error
            }
        }

        private fun validate(name: String, spec: GraphSpec, session: OrtSession) {
            require(session.inputNames == spec.inputs) {
                "$name: input names ${session.inputNames} != ${spec.inputs}"
            }
            require(session.outputNames == spec.outputs) {
                "$name: output names ${session.outputNames} != ${spec.outputs}"
            }
            require(session.metadata.customMetadata["zj.reverse_schema"] == spec.schema) {
                "$name: zj.reverse_schema ${session.metadata.customMetadata["zj.reverse_schema"]} != ${spec.schema}"
            }
            for ((inputName, nodeInfo) in session.inputInfo) {
                val info = nodeInfo.info as? TensorInfo
                    ?: throw IllegalStateException("$name/$inputName: not a tensor input")
                val expected = if (inputName in INT64_INPUTS) OnnxJavaType.INT64 else OnnxJavaType.FLOAT
                require(info.type == expected) { "$name/$inputName: type ${info.type} != $expected" }
            }
            for ((outputName, nodeInfo) in session.outputInfo) {
                val info = nodeInfo.info as? TensorInfo
                    ?: throw IllegalStateException("$name/$outputName: not a tensor output")
                require(info.type == OnnxJavaType.FLOAT) { "$name/$outputName: type ${info.type} != FLOAT" }
            }
        }
    }
}
