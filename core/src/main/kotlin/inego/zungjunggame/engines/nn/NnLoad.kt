package inego.zungjunggame.engines.nn

/**
 * How far a platform policy session is from answering.
 *
 * Desktop and Android build their session inside `open`, so they are [Ready] as
 * soon as one exists. Web returns a Worker transport immediately and downloads
 * the ONNX Runtime plus the model behind it, which is what the setup card and
 * the live-game loading card show while they wait.
 */
sealed interface NnLoad {
    /** Nothing has asked this session to open yet. */
    data object Idle : NnLoad

    /**
     * The runtime or the model is arriving. [totalBytes] is 0 when the asset's
     * raw size is unknown, in which case there is progress but no percentage.
     */
    data class Downloading(val loadedBytes: Long, val totalBytes: Long) : NnLoad {
        val fraction: Float
            get() = if (totalBytes > 0) {
                (loadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
            } else {
                0f
            }
    }

    /** The bytes are in hand; the runtime is starting the session. */
    data object Starting : NnLoad

    /** The session can answer now. */
    data object Ready : NnLoad

    /** This build or platform has no runtime for the model; callers use their fallback. */
    data object Unavailable : NnLoad

    /** The session failed to start; callers use their fallback. */
    data class Failed(val reason: String) : NnLoad

    /** True while the session is not yet usable and may still become so. */
    val busy: Boolean
        get() = this is Idle || this is Downloading || this is Starting
}
