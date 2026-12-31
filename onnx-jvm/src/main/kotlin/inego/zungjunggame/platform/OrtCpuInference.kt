package inego.zungjunggame.platform

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.badlogic.gdx.Gdx
import inego.zungjunggame.engines.nn.NnCoachEvaluation
import inego.zungjunggame.engines.nn.NnInference
import java.io.File
import java.nio.FloatBuffer

/** Shared by the Android and desktop launchers. */
class OrtCpuInference private constructor(
    private val environment: OrtEnvironment,
    private val session: OrtSession,
    private val supportsDynamicBatch: Boolean,
    override val reportDecisionMicros: ((Long) -> Unit)?,
    private val decisionLog: DecisionLog?,
) : NnInference {
    override fun infer(features: FloatArray): FloatArray? =
        run(features, INPUT_SHAPE, POLICY) { it.floats(NnInference.LOGITS) }

    override fun inferBatch(features: FloatArray, batchSize: Int): FloatArray? {
        if (batchSize <= 0) return FloatArray(0)
        if (batchSize == 1 || !supportsDynamicBatch) return super.inferBatch(features, batchSize)
        val shape = longArrayOf(batchSize.toLong(), NnInference.CHANNELS.toLong(), NnInference.TILES.toLong())
        return run(features, shape, POLICY) { result ->
            result.floats(NnInference.LOGITS)?.takeIf { it.size == batchSize * NnInference.ACTIONS }
        }
    }

    override fun evaluateCoach(features: FloatArray): NnCoachEvaluation? =
        run(features, INPUT_SHAPE, session.outputNames) { result ->
            NnCoachEvaluation.read(session.metadata.customMetadata::get) { result.floats(it) }
        }

    private fun OrtSession.Result.floats(name: String): FloatArray? {
        val tensor = get(name).orElse(null) as? OnnxTensor ?: return null
        val buffer = tensor.floatBuffer
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    // The practice happy-path rollout runs the same session on a worker
    // thread while the render thread steps live opponents, so run() and
    // dispose() are serialized on sessionLock: a close can never land
    // mid-run, and two runs never race on the OrtSession. The lock is held
    // for one decision's inference (~1–3 ms), imperceptible to either side.
    private val sessionLock = Any()

    private inline fun <T> run(
        features: FloatArray, shape: LongArray, outputs: Set<String>, read: (OrtSession.Result) -> T,
    ): T? = synchronized(sessionLock) {
        try {
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(features), shape).use { input ->
                session.run(mapOf(NnInference.FEATURES to input), outputs).use { read(it) }
            }
        } catch (error: Exception) {
            Gdx.app.error("Neural policy", "ONNX inference failed", error)
            null
        }
    }

    override fun dispose() {
        decisionLog?.flush()
        synchronized(sessionLock) {
            session.close()
        }
    }

    /**
     * Appends one `epoch_ms,model,policy_us` line per decision to a file the
     * platform owns. Logcat is a convenience, not a transport: this handset
     * redacts it, so a field build needs its own sink.
     */
    private class DecisionLog(private val file: File) {
        private val pending = StringBuilder()
        private var count = 0
        private var lastFlush = System.currentTimeMillis()

        @Synchronized
        fun append(model: String, micros: Long) {
            pending.append(System.currentTimeMillis()).append(',')
                .append(model).append(',').append(micros).append('\n')
            count++
            if (count >= FLUSH_EVERY || System.currentTimeMillis() - lastFlush >= FLUSH_AFTER_MS) {
                flushLocked()
            }
        }

        @Synchronized
        fun flush() = flushLocked()

        private fun flushLocked() {
            if (count == 0) return
            try {
                file.parentFile?.mkdirs()
                file.appendText(pending.toString())
            } catch (_: Exception) {
                // Diagnostics must never break the game.
            } finally {
                pending.setLength(0)
                count = 0
                lastFlush = System.currentTimeMillis()
            }
        }

        companion object {
            private const val FLUSH_EVERY = 32
            private const val FLUSH_AFTER_MS = 2_000L
        }
    }

    companion object {
        private val POLICY = setOf(NnInference.LOGITS)
        private val INPUT_SHAPE = longArrayOf(1, NnInference.CHANNELS.toLong(), NnInference.TILES.toLong())
        private val OUTPUT_SHAPE = longArrayOf(1, NnInference.ACTIONS.toLong())

        private fun create(environment: OrtEnvironment, bytes: ByteArray, threads: Int): OrtSession {
            val session = OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(threads)
                environment.createSession(bytes, options)
            }
            try {
                val input = session.inputInfo[NnInference.FEATURES]?.info as? TensorInfo
                val output = session.outputInfo[NnInference.LOGITS]?.info as? TensorInfo
                require(session.inputNames == setOf(NnInference.FEATURES))
                require(
                    input?.type == OnnxJavaType.FLOAT &&
                        input.shape.size == 3 &&
                        (input.shape[0] == 1L || input.shape[0] == -1L) &&
                        input.shape[1] == NnInference.CHANNELS.toLong() &&
                        input.shape[2] == NnInference.TILES.toLong(),
                )
                require(
                    output?.type == OnnxJavaType.FLOAT &&
                        output.shape.size == 2 &&
                        (output.shape[0] == 1L || output.shape[0] == -1L) &&
                        output.shape[1] == NnInference.ACTIONS.toLong(),
                )
                require(session.metadata.customMetadata["zj.policy_schema"] == "v3.2")
                return session
            } catch (error: Exception) {
                session.close()
                throw error
            }
        }

        @JvmStatic
        @JvmOverloads
        fun install(logDecisionTime: Boolean = false, diagnosticsDir: File? = null, bundledThreads: Int = 1) {
            NnInference.open = { path -> open(path, logDecisionTime, diagnosticsDir, bundledThreads) }
        }

        private fun open(path: String, logDecisionTime: Boolean, diagnosticsDir: File?, bundledThreads: Int): NnInference? {
            val asset = Gdx.files.internal(path)
            if (!asset.exists()) return null

            return try {
                val environment = OrtEnvironment.getEnvironment()
                val modelFile = path.substringAfterLast('/')
                val threads = if (modelFile == "bundled.onnx" || modelFile == "v3-xl-coach-fp16w.onnx") bundledThreads else 1
                val session = create(environment, asset.readBytes(), threads)
                try {
                    val inInfo = session.inputInfo[NnInference.FEATURES]?.info as? TensorInfo
                    val outInfo = session.outputInfo[NnInference.LOGITS]?.info as? TensorInfo
                    val dynamicBatch = inInfo?.shape?.firstOrNull() == -1L && outInfo?.shape?.firstOrNull() == -1L
                    Gdx.app.log("Neural policy", "Loaded $path with ONNX Runtime CPU")
                    val model = path.substringAfterLast('/')
                    val decisionLog = if (logDecisionTime && diagnosticsDir != null) {
                        DecisionLog(File(diagnosticsDir, "nn-timing.csv"))
                    } else null
                    val report: ((Long) -> Unit)? = if (logDecisionTime) {
                        { micros ->
                            Gdx.app.log("NN timing", "$path policy_us=$micros")
                            decisionLog?.append(model, micros)
                        }
                    } else null
                    OrtCpuInference(environment, session, dynamicBatch, report, decisionLog)
                } catch (error: Exception) {
                    session.close()
                    throw error
                }
            } catch (error: Exception) {
                Gdx.app.error("Neural policy", "Couldn't open $path", error)
                null
            } catch (error: LinkageError) {
                Gdx.app.error("Neural policy", "Couldn't load ONNX Runtime CPU", error)
                null
            }
        }
    }
}
