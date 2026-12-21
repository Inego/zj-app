package inego.zungjunggame.practice

/** FP32 tensor value crossing the backend boundary: row-major data + shape.
 *  Shapes carry the dynamic KV time dimension (0 at Tpast=0). */
class F32Tensor(val shape: IntArray, val data: FloatArray) {
    override fun equals(other: Any?): Boolean =
        other is F32Tensor && shape.contentEquals(other.shape) && data.contentEquals(other.data)

    override fun hashCode(): Int = 31 * shape.contentHashCode() + data.contentHashCode()
}

data class Stage1EncodeResult(
    val crossK: F32Tensor,
    val crossV: F32Tensor,
    val maskAdd: F32Tensor,
)

data class Stage1StepResult(
    val logits: FloatArray,
    val newK: F32Tensor,
    val newV: F32Tensor,
) {
    override fun equals(other: Any?): Boolean =
        other is Stage1StepResult && logits.contentEquals(other.logits) &&
            newK == other.newK && newV == other.newV

    override fun hashCode(): Int =
        31 * (31 * logits.contentHashCode() + newK.hashCode()) + newV.hashCode()
}

data class Stage2EncodeResult(
    val crossK: F32Tensor,
    val crossV: F32Tensor,
    val maskAdd: F32Tensor,
    val stageLogits: FloatArray,
    val phaseLogits: FloatArray,
    val actorLogits: FloatArray,
    val countsLogits: F32Tensor,
) {
    override fun equals(other: Any?): Boolean =
        other is Stage2EncodeResult && crossK == other.crossK && crossV == other.crossV &&
            maskAdd == other.maskAdd && stageLogits.contentEquals(other.stageLogits) &&
            phaseLogits.contentEquals(other.phaseLogits) &&
            actorLogits.contentEquals(other.actorLogits) && countsLogits == other.countsLogits

    override fun hashCode(): Int {
        var result = crossK.hashCode()
        result = 31 * result + crossV.hashCode()
        result = 31 * result + maskAdd.hashCode()
        result = 31 * result + stageLogits.contentHashCode()
        result = 31 * result + phaseLogits.contentHashCode()
        result = 31 * result + actorLogits.contentHashCode()
        return 31 * result + countsLogits.hashCode()
    }
}

data class Stage2StateResult(
    val stateEmbed: F32Tensor,
    val stateTiles: F32Tensor,
)

/** Stage-2 step outputs flattened: logits 2301, tile/draw_tile 34 each,
 *  originAll 36*3 (rows 0..33 per-tile conditioned, 34 no-tile, 35 base). */
data class Stage2StepResult(
    val logits: FloatArray,
    val tileLogits: FloatArray,
    val drawTileLogits: FloatArray,
    val originAll: FloatArray,
    val newK: F32Tensor,
    val newV: F32Tensor,
) {
    override fun equals(other: Any?): Boolean =
        other is Stage2StepResult && logits.contentEquals(other.logits) &&
            tileLogits.contentEquals(other.tileLogits) &&
            drawTileLogits.contentEquals(other.drawTileLogits) &&
            originAll.contentEquals(other.originAll) && newK == other.newK && newV == other.newV

    override fun hashCode(): Int {
        var result = logits.contentHashCode()
        result = 31 * result + tileLogits.contentHashCode()
        result = 31 * result + drawTileLogits.contentHashCode()
        result = 31 * result + originAll.contentHashCode()
        result = 31 * result + newK.hashCode()
        return 31 * result + newV.hashCode()
    }
}

/**
 * Platform-neutral reverse-model session backend, mirroring Python's
 * `TorchKVBackend` / `OrtBackend` subgraph calls over the KV-cached graphs.
 * Implementations live in `onnx-jvm` (JVM/Android ORT) and TeaVM (web);
 * `core` stays free of `ai.onnxruntime` and `java.io`.
 *
 * All `inputs` matrices are flattened row-major int64 rows of 20 columns
 * (see [ReverseRequestEncoder]); step inputs use batch 1 shapes.
 */
interface ReverseInferenceBackend : AutoCloseable {
    fun stage1Encode(inputs: IntArray, rows: Int, cols: Int): Stage1EncodeResult

    fun stage1Step(
        token: Long, kind: Long, nextKind: Long, feat: FloatArray, pos: Long,
        selfK: F32Tensor, selfV: F32Tensor,
        crossK: F32Tensor, crossV: F32Tensor, maskAdd: F32Tensor,
    ): Stage1StepResult

    fun stage2Encode(inputs: IntArray, rows: Int, cols: Int): Stage2EncodeResult

    /** feats: raw counts (34*16), meta: [kind, turn, pendingSeat], live: float. */
    fun stage2State(feats: FloatArray, meta: IntArray, live: Float): Stage2StateResult

    /** prevRow: 23 field values of the row just emitted. */
    fun stage2Step(
        prevRow: IntArray, stage: Long, cumDraws: Long, pos: Long,
        stateEmbed: F32Tensor, stateTiles: F32Tensor,
        selfK: F32Tensor, selfV: F32Tensor,
        crossK: F32Tensor, crossV: F32Tensor, maskAdd: F32Tensor,
    ): Stage2StepResult

    fun dispose()

    override fun close() = dispose()
}
