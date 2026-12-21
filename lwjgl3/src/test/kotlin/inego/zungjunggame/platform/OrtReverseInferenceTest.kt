package inego.zungjunggame.platform

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import com.badlogic.gdx.utils.JsonReader
import com.badlogic.gdx.utils.JsonValue
import inego.zungjunggame.practice.F32Tensor
import java.io.File
import java.nio.FloatBuffer
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.Assume

/**
 * Task 2.2 JVM ORT parity: loads the local fp16w graphs via
 * [OrtReverseInference] and replays the Python ORT capture from
 * kotlin-golden.json (same graphs, Python ORT runtime), asserting
 * max |Δ| < 1e-5 per subgraph including Tpast=0,1,2 KV growth.
 * Skipped cleanly unless `zj.reverseGolden` + `zj.reverseOnnxDir` are set
 * (Gradle: `-PreverseGolden=<path> -PreverseOnnxDir=<fp16w dir>`).
 */
class OrtReverseInferenceTest {

    private fun goldenRoot(): JsonValue? {
        val goldenPath = System.getProperty("zj.reverseGolden")
        val onnxDir = System.getProperty("zj.reverseOnnxDir")
        Assume.assumeTrue("zj.reverseGolden/zj.reverseOnnxDir not provided",
            !goldenPath.isNullOrEmpty() && !onnxDir.isNullOrEmpty())
        Assume.assumeTrue("golden missing: $goldenPath", File(goldenPath).exists())
        Assume.assumeTrue("onnx dir missing: $onnxDir", File(onnxDir).isDirectory)
        return JsonReader().parse(File(goldenPath).readText(Charsets.UTF_8))
    }

    @Test
    fun tpastZeroTensorAccepted() {
        val environment = OrtEnvironment.getEnvironment()
        val shape = longArrayOf(6, 1, 8, 0, 32)
        try {
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(FloatArray(0)), shape).use { tensor ->
                println("Tpast=0 createTensor(6,1,8,0,32): OK shape=${tensor.info.shape.toList()}")
            }
        } catch (error: Throwable) {
            println("Tpast=0 createTensor(6,1,8,0,32): FAILED ${error.message}")
            throw error
        }
    }

    @Test
    fun ortCaptureParity() {
        val root = goldenRoot() ?: return
        val onnxDir = File(System.getProperty("zj.reverseOnnxDir"))
        val capture = root.get("ort_capture")
        val maxDeltas = LinkedHashMap<String, Double>()
        OrtReverseInference(onnxDir, threads = 1).use { inference ->
            // stage1_encode
            val s1EncIn = capture.get("stage1_encode").get("inputs").get("inputs")
            val s1EncShape = shapeOf(s1EncIn)
            val rows = s1EncShape[1]
            val cols = s1EncShape[2]
            val encoded1 = inference.stage1Encode(flattenLongs(s1EncIn.get("data")), rows, cols)
            maxDeltas["stage1_encode"] = maxOf(
                delta(encoded1.crossK, capture.get("stage1_encode").get("outputs").get("cross_k")),
                delta(encoded1.crossV, capture.get("stage1_encode").get("outputs").get("cross_v")),
                delta(encoded1.maskAdd, capture.get("stage1_encode").get("outputs").get("mask_add")),
            )
            // stage1_step at Tpast=0,1,2 (exact input replay; cross refs = golden encode outputs)
            val s1CrossK = tensorFromJson(capture.get("stage1_encode").get("outputs").get("cross_k"))
            val s1CrossV = tensorFromJson(capture.get("stage1_encode").get("outputs").get("cross_v"))
            val s1Mask = tensorFromJson(capture.get("stage1_encode").get("outputs").get("mask_add"))
            var s1Max = 0.0
            for (step in capture.get("stage1_step").get("steps")) {
                val inputs = step.get("inputs")
                val result = inference.stage1Step(
                    token = scalarLong(inputs.get("token")),
                    kind = scalarLong(inputs.get("kind")),
                    nextKind = scalarLong(inputs.get("next_kind")),
                    feat = flattenFloats(inputs.get("feat").get("data")),
                    pos = scalarLong(inputs.get("pos")),
                    selfK = tensorFromJson(inputs.get("self_k")),
                    selfV = tensorFromJson(inputs.get("self_v")),
                    crossK = s1CrossK, crossV = s1CrossV, maskAdd = s1Mask,
                )
                s1Max = maxOf(
                    s1Max,
                    deltaFlat(result.logits, step.get("outputs").get("logits")),
                    delta(result.newK, step.get("outputs").get("new_k")),
                    delta(result.newV, step.get("outputs").get("new_v")),
                )
            }
            maxDeltas["stage1_step"] = s1Max
            // stage2_encode
            val s2EncIn = capture.get("stage2_encode").get("inputs").get("inputs")
            val s2EncShape = shapeOf(s2EncIn)
            val encoded2 = inference.stage2Encode(
                flattenLongs(s2EncIn.get("data")), s2EncShape[1], s2EncShape[2],
            )
            val s2EncOut = capture.get("stage2_encode").get("outputs")
            maxDeltas["stage2_encode"] = maxOf(
                delta(encoded2.crossK, s2EncOut.get("cross_k")),
                delta(encoded2.crossV, s2EncOut.get("cross_v")),
                delta(encoded2.maskAdd, s2EncOut.get("mask_add")),
                deltaFlat(encoded2.stageLogits, s2EncOut.get("stage_logits")),
                deltaFlat(encoded2.phaseLogits, s2EncOut.get("phase_logits")),
                deltaFlat(encoded2.actorLogits, s2EncOut.get("actor_logits")),
                delta(encoded2.countsLogits, s2EncOut.get("counts_logits")),
            )
            // stage2_state
            val stateInputs = capture.get("stage2_state").get("inputs")
            val stateResult = inference.stage2State(
                feats = flattenFloats(stateInputs.get("feats").get("data")),
                meta = flattenLongs(stateInputs.get("meta").get("data")).map { it.toInt() }.toIntArray(),
                live = flattenDoubles(stateInputs.get("live").get("data"))[0].toFloat(),
            )
            val stateOut = capture.get("stage2_state").get("outputs")
            maxDeltas["stage2_state"] = maxOf(
                delta(stateResult.stateEmbed, stateOut.get("state_embed")),
                delta(stateResult.stateTiles, stateOut.get("state_tiles")),
            )
            // stage2_step at Tpast=0,1,2
            val s2CrossK = tensorFromJson(s2EncOut.get("cross_k"))
            val s2CrossV = tensorFromJson(s2EncOut.get("cross_v"))
            val s2Mask = tensorFromJson(s2EncOut.get("mask_add"))
            var s2Max = 0.0
            for (step in capture.get("stage2_step").get("steps")) {
                val inputs = step.get("inputs")
                val result = inference.stage2Step(
                    prevRow = flattenLongs(inputs.get("prev_row").get("data")).map { it.toInt() }.toIntArray(),
                    stage = scalarLong(inputs.get("stage")),
                    cumDraws = scalarLong(inputs.get("cum_draws")),
                    pos = scalarLong(inputs.get("pos")),
                    stateEmbed = tensorFromJson(inputs.get("state_embed")),
                    stateTiles = tensorFromJson(inputs.get("state_tiles")),
                    selfK = tensorFromJson(inputs.get("self_k")),
                    selfV = tensorFromJson(inputs.get("self_v")),
                    crossK = s2CrossK, crossV = s2CrossV, maskAdd = s2Mask,
                )
                val outputs = step.get("outputs")
                s2Max = maxOf(
                    s2Max,
                    deltaFlat(result.logits, outputs.get("logits")),
                    deltaFlat(result.tileLogits, outputs.get("tile_logits")),
                    deltaFlat(result.drawTileLogits, outputs.get("draw_tile_logits")),
                    deltaFlat(result.originAll, outputs.get("origin_all")),
                    delta(result.newK, outputs.get("new_k")),
                    delta(result.newV, outputs.get("new_v")),
                )
            }
            maxDeltas["stage2_step"] = s2Max
        }
        println("ORT capture max|delta| per graph: $maxDeltas")
        val worst = maxDeltas.values.max()
        assertTrue(worst < 1e-5, "worst max|delta|=$worst >= 1e-5: $maxDeltas")
    }

    // ------------------------------------------------------------------- helpers

    private fun shapeOf(arrayJson: JsonValue): IntArray =
        arrayJson.get("shape").map { it.asInt() }.toIntArray()

    private fun flattenDoubles(data: JsonValue): DoubleArray {
        val out = mutableListOf<Double>()
        fun walk(v: JsonValue) {
            if (v.isArray) for (child in v) walk(child) else out += v.asDouble()
        }
        walk(data)
        return out.toDoubleArray()
    }

    private fun flattenFloats(data: JsonValue): FloatArray =
        flattenDoubles(data).map { it.toFloat() }.toFloatArray()

    private fun flattenLongs(data: JsonValue): IntArray {
        // int64 matrix stored as JSON numbers; bridge takes IntArray flattened.
        return flattenDoubles(data).map { it.toInt() }.toIntArray()
    }

    private fun scalarLong(arrayJson: JsonValue): Long =
        flattenDoubles(arrayJson.get("data"))[0].toLong()

    private fun tensorFromJson(arrayJson: JsonValue): F32Tensor =
        F32Tensor(shapeOf(arrayJson), flattenFloats(arrayJson.get("data")))

    private fun delta(actual: F32Tensor, goldenJson: JsonValue): Double {
        val golden = tensorFromJson(goldenJson)
        require(actual.shape.contentEquals(golden.shape)) {
            "shape ${actual.shape.toList()} != ${golden.shape.toList()}"
        }
        return deltaFlat(actual.data, goldenJson)
    }

    private fun deltaFlat(actual: FloatArray, goldenJson: JsonValue): Double {
        val golden = flattenFloats(goldenJson.get("data"))
        require(actual.size == golden.size) { "size ${actual.size} != ${golden.size}" }
        var max = 0.0
        for (i in actual.indices) {
            val d = kotlin.math.abs(actual[i].toDouble() - golden[i].toDouble())
            if (d > max) max = d
        }
        return max
    }
}
