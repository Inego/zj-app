package inego.zungjunggame.engines.nn

/**
 * One progress reading for every bundled policy a surface has to wait for.
 *
 * The aggregate exists because a local game may select a bot model and a hint
 * model, and one worker fetches them: the player waits for the slowest, and the
 * setup card and the loading card both have room for one line and one bar.
 */
data class NnLoadSummary(
    /** True while at least one policy can still become ready. */
    val busy: Boolean,
    /**
     * Whole percent over the policies still downloading, 0..99, or null when no
     * size is known (or nothing is downloading and the runtime is starting).
     * 100 is not used: the bytes are in hand but the session is not answering
     * until it reports [NnLoad.Ready], and the surfaces say "starting".
     */
    val percent: Int?,
    /** True when a policy that was waited for cannot start. */
    val failed: Boolean,
) {
    companion object {
        val Ready = NnLoadSummary(busy = false, percent = null, failed = false)

        fun of(loads: List<NnLoad>): NnLoadSummary {
            val busy = loads.filter { it.busy }
            val downloading = busy.filterIsInstance<NnLoad.Downloading>()
            val total = downloading.sumOf { it.totalBytes }
            val loaded = downloading.sumOf { it.loadedBytes }
            val percent = if (downloading.isNotEmpty() && total > 0) {
                ((loaded * 100) / total).toInt().coerceIn(0, 99)
            } else {
                null
            }
            return NnLoadSummary(
                busy = busy.isNotEmpty(),
                percent = percent,
                failed = loads.any { it is NnLoad.Failed || it is NnLoad.Unavailable },
            )
        }
    }
}
