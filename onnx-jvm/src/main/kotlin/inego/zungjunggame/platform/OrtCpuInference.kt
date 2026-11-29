package inego.zungjunggame.platform

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.badlogic.gdx.Gdx
import inego.zungjunggame.engines.nn.NnInference
import java.nio.FloatBuffer

/** Shared by the Android and desktop launchers. */
class OrtCpuInference private constructor(
    private val environment: OrtEnvironment,
    private val session: OrtSession,
    override val reportDecisionMicros: ((Long) -> Unit)?,
) : NnInference {
    override fun infer(features: FloatArray): FloatArray? = try {
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(features), INPUT_SHAPE).use { input ->
            session.run(mapOf(NnInference.FEATURES to input)).use { result ->
                (result.get(NnInference.LOGITS).get() as OnnxTensor).floatBuffer
                    .let { buffer -> FloatArray(buffer.remaining()).also { buffer.get(it) } }
            }
        }
    } catch (error: Exception) {
        Gdx.app.error("Neural policy", "ONNX inference failed", error)
        null
    }

    override fun dispose() {
        session.close()
    }

    companion object {
        private val INPUT_SHAPE = longArrayOf(1, NnInference.CHANNELS.toLong(), NnInference.TILES.toLong())
        private val OUTPUT_SHAPE = longArrayOf(1, NnInference.ACTIONS.toLong())

        @JvmStatic
        @JvmOverloads
        fun install(logDecisionTime: Boolean = false) {
            NnInference.open = { path -> open(path, logDecisionTime) }
        }

        private fun open(path: String, logDecisionTime: Boolean): NnInference? {
            val asset = Gdx.files.internal(path)
            if (!asset.exists()) return null

            return try {
                val environment = OrtEnvironment.getEnvironment()
                val session = OrtSession.SessionOptions().use { options ->
                    options.setIntraOpNumThreads(1)
                    environment.createSession(asset.readBytes(), options)
                }
                try {
                    val input = session.inputInfo[NnInference.FEATURES]?.info as? TensorInfo
                    val output = session.outputInfo[NnInference.LOGITS]?.info as? TensorInfo
                    require(session.inputNames == setOf(NnInference.FEATURES))
                    require(input?.type == OnnxJavaType.FLOAT && input.shape.contentEquals(INPUT_SHAPE))
                    require(output?.type == OnnxJavaType.FLOAT && output.shape.contentEquals(OUTPUT_SHAPE))
                    require(session.metadata.customMetadata["zj.policy_schema"] == "v2.1")
                    Gdx.app.log("Neural policy", "Loaded $path with ONNX Runtime CPU")
                    val report: ((Long) -> Unit)? = if (logDecisionTime) {
                        { micros -> Gdx.app.log("NN timing", "$path policy_us=$micros") }
                    } else null
                    OrtCpuInference(environment, session, report)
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
