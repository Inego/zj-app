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
    private val coach: Lazy<OrtSession>,
    override val reportDecisionMicros: ((Long) -> Unit)?,
    private val decisionLog: DecisionLog?,
) : NnInference {
    override fun infer(features: FloatArray): FloatArray? =
        run(features, session, POLICY) { it.floats(NnInference.LOGITS) }

    override fun evaluateCoach(features: FloatArray): NnCoachEvaluation? {
        val full = try {
            coach.value
        } catch (error: Exception) {
            Gdx.app.error("Neural policy", "Could not open coaching heads", error)
            return super.evaluateCoach(features)
        }
        return run(features, full, full.outputNames) { result ->
            NnCoachEvaluation.read { result.floats(it) }
        }
    }

    private fun OrtSession.Result.floats(name: String): FloatArray? {
        val tensor = get(name).orElse(null) as? OnnxTensor ?: return null
        val buffer = tensor.floatBuffer
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    private inline fun <T> run(
        features: FloatArray, target: OrtSession, outputs: Set<String>, read: (OrtSession.Result) -> T,
    ): T? = try {
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(features), INPUT_SHAPE).use { input ->
            target.run(mapOf(NnInference.FEATURES to input), outputs).use { read(it) }
        }
    } catch (error: Exception) {
        Gdx.app.error("Neural policy", "ONNX inference failed", error)
        null
    }

    override fun dispose() {
        decisionLog?.flush()
        if (coach.isInitialized() && coach.value !== session) coach.value.close()
        session.close()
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

        // See add_policy_view in the exporter. Fetch selection alone does not
        // prune ORT execution. Reconstruct the smaller graph once at load.
        private fun policyView(bytes: ByteArray): ByteArray? {
            val tail = bytes.decodeToString((bytes.size - 512).coerceAtLeast(0))
            val spec = tail.substringAfterLast("ZJVIEW1:", "")
            if (spec.isEmpty()) return null
            val parts = spec.split(':')
            val header = parts.first().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val runs = parts.drop(1).map { part ->
                val start = part.substringBefore(',').toInt()
                val size = part.substringAfter(',').toInt()
                require(size in 1..bytes.size && start in 0..bytes.size - size)
                start until start + size
            }
            val length = header.size + runs.sumOf { it.last.toLong() - it.first + 1 }
            require(length <= bytes.size)
            val result = header.copyOf(length.toInt())
            var offset = header.size
            for (run in runs) {
                bytes.copyInto(result, offset, run.first, run.last + 1)
                offset += run.last - run.first + 1
            }
            return result
        }

        private fun create(environment: OrtEnvironment, bytes: ByteArray): OrtSession {
            val session = OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(1)
                environment.createSession(bytes, options)
            }
            try {
                val input = session.inputInfo[NnInference.FEATURES]?.info as? TensorInfo
                val output = session.outputInfo[NnInference.LOGITS]?.info as? TensorInfo
                require(session.inputNames == setOf(NnInference.FEATURES))
                require(input?.type == OnnxJavaType.FLOAT && input.shape.contentEquals(INPUT_SHAPE))
                require(output?.type == OnnxJavaType.FLOAT && output.shape.contentEquals(OUTPUT_SHAPE))
                require(session.metadata.customMetadata["zj.policy_schema"] in setOf("v2.1", "v2.2"))
                return session
            } catch (error: Exception) {
                session.close()
                throw error
            }
        }

        @JvmStatic
        @JvmOverloads
        fun install(logDecisionTime: Boolean = false, diagnosticsDir: File? = null) {
            NnInference.open = { path -> open(path, logDecisionTime, diagnosticsDir) }
        }

        private fun open(path: String, logDecisionTime: Boolean, diagnosticsDir: File?): NnInference? {
            val asset = Gdx.files.internal(path)
            if (!asset.exists()) return null

            return try {
                val environment = OrtEnvironment.getEnvironment()
                val bytes = asset.readBytes()
                val view = policyView(bytes)
                val session = create(environment, view ?: bytes)
                val coach = if (view == null) lazyOf(session)
                    else lazy { create(environment, asset.readBytes()) }
                try {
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
                    OrtCpuInference(environment, session, coach, report, decisionLog)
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
