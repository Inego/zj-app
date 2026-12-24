package inego.zungjunggame.practice

/**
 * Installation point for the JVM reverse-generation backend (Task 3.2),
 * mirroring the `NnInference` / `McHints` provider pattern: `core` stays
 * free of threads, file IO and ONNX Runtime; the desktop launcher installs
 * a [PracticeGenerationRunner] factory at startup when the fp16w reverse
 * models are available, and platforms without them simply never do.
 */
object ReverseBackendProvider {

    /** Gates the Pattern Practice entry points (menus/setup start button). */
    @Volatile
    var enabled: Boolean = false

    /** Human-readable reason generation is unavailable, shown on the setup card. */
    @Volatile
    var unavailableReason: String? = null

    /** Creates a runner on demand; null when no backend was installed. */
    @Volatile
    var runnerFactory: (() -> PracticeGenerationRunner)? = null

    /**
     * Stage reported while a [PracticeGenerationRunner] prepares and runs
     * an exercise. Desktop goes straight to [Generating]; platforms that
     * fetch reverse models on demand emit [Downloading] then [Starting].
     */
    sealed interface PracticeGenerationProgress {
        data class Downloading(val loadedBytes: Long, val totalBytes: Long) : PracticeGenerationProgress {
            val percent: Int?
                get() = if (totalBytes > 0L) {
                    ((loadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                } else {
                    null
                }
        }

        data object Starting : PracticeGenerationProgress

        data object Generating : PracticeGenerationProgress
    }

    /**
     * Non-blocking exercise generation. Implementations run the reverse
     * generator off the calling (render) thread and invoke [start]'s
     * callback exactly once unless cancelled; a cancelled request never
     * invokes its callback. A `budget_exhausted`/`invalid_combo` result
     * from the generator is delivered as a failure carrying the status and
     * rejection counts.
     */
    interface PracticeGenerationRunner : AutoCloseable {
        fun start(
            spec: PracticeExerciseSpec,
            seed: Long,
            onDone: (Result<PracticeExercise>) -> Unit,
        )

        fun start(
            spec: PracticeExerciseSpec,
            seed: Long,
            onProgress: (PracticeGenerationProgress) -> Unit,
            onDone: (Result<PracticeExercise>) -> Unit,
        ) = start(spec, seed, onDone)

        /** Drops any in-flight request; its callback is never invoked. */
        fun cancel()

        /**
         * Releases cached native sessions under OS memory pressure without
         * shutting down the runner; a later [start] reopens them lazily.
         */
        fun trimMemory() {}

        override fun close() = dispose()

        /** Releases backend resources (e.g. ORT sessions). Default: no-op. */
        fun dispose() {}
    }
}
