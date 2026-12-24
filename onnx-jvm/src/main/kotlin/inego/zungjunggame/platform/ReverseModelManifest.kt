package inego.zungjunggame.platform

/**
 * Immutable manifest of the five weight-only FP16 (`fp16w`) reverse ONNX
 * graphs hosted at `https://www.zungjung.org/models/reverse/v1/`.
 *
 * Pinning sizes and SHA-256 digests in the binary locks each app release to
 * the exact schemas (`stage1-completion-v1` / `stage2-v2`) validated by
 * [OrtReverseInference], avoids an extra manifest round-trip, and lets the
 * server serve every `.onnx` file with immutable caching. A future model
 * update bumps [VERSION] to `v2` so older installs never break.
 */
object ReverseModelManifest {
    const val VERSION = "v1"
    const val DEFAULT_BASE_URL = "https://www.zungjung.org/models/reverse/$VERSION/"

    data class Entry(
        val graphName: String,
        val fileName: String,
        val sizeBytes: Long,
        val sha256: String,
    )

    val ENTRIES: List<Entry> = listOf(
        Entry(
            graphName = "stage1_encode",
            fileName = "stage1_encode.onnx",
            sizeBytes = 8_827_930L,
            sha256 = "9e43d62c7793ce66a5be358d157722ffcad07e9091841e8e7e53e17413a5c15c",
        ),
        Entry(
            graphName = "stage1_step",
            fileName = "stage1_step.onnx",
            sizeBytes = 11_633_622L,
            sha256 = "5a4ed120bb95f98439a99e67b25466782c8cac80bc65118949dfd9ae73468c92",
        ),
        Entry(
            graphName = "stage2_encode",
            fileName = "stage2_encode.onnx",
            sizeBytes = 5_117_314L,
            sha256 = "d93492492866b5b2a6b08d94f4879cf25395615bcf4abbc2088d6a67bfb3c69a",
        ),
        Entry(
            graphName = "stage2_state",
            fileName = "stage2_state.onnx",
            sizeBytes = 3_604_622L,
            sha256 = "b26de6cbd04c8bc7956b8a288e6389acb9818bd529d93052480a4c2c61270427",
        ),
        Entry(
            graphName = "stage2_step",
            fileName = "stage2_step.onnx",
            sizeBytes = 13_889_611L,
            sha256 = "33fad1977ab515d96f712fea90505dbd4a22af360fdd3146fd41c76f2adc00ac",
        ),
    )

    val TOTAL_BYTES: Long = ENTRIES.sumOf { it.sizeBytes }

    fun fingerprint(entries: List<Entry> = ENTRIES): String =
        entries.joinToString("\n") { "${it.fileName}:${it.sizeBytes}:${it.sha256}" } + "\n"
}
