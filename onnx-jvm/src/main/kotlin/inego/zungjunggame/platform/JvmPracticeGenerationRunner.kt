package inego.zungjunggame.platform

import com.badlogic.gdx.Gdx
import inego.zungjunggame.practice.PracticeExercise
import inego.zungjunggame.practice.PracticeExerciseGenerator
import inego.zungjunggame.practice.PracticeExerciseSpec
import inego.zungjunggame.practice.ReverseBackendProvider
import inego.zungjunggame.practice.ReverseBackendProvider.PracticeGenerationProgress
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * JVM/Android [ReverseBackendProvider.PracticeGenerationRunner] over a single
 * daemon worker thread (Task 3.2). The ORT reverse sessions are opened lazily
 * on that worker thread only — never on the render thread and never
 * concurrently — and reused across requests. A monotonic token drops callbacks
 * of cancelled/superseded requests (and immediately aborts an in-flight model
 * download via [CancelSignal]), and completion/progress wakes the render loop
 * via `requestRendering()` because the app runs with continuous rendering off.
 */
class JvmPracticeGenerationRunner private constructor(
    private val directory: File?,
    private val graphBytesProvider: (() -> Map<String, ByteArray>)?,
    private val modelStore: ReverseModelStore?,
    private val threads: Int,
) : ReverseBackendProvider.PracticeGenerationRunner {

    /** Backend over the fp16w graphs in an external [directory] (tests/tools). */
    constructor(directory: File, threads: Int = 1) : this(directory, null, null, threads)

    /**
     * Backend over graphs supplied lazily by [bytesProvider] — invoked on
     * the worker thread at first use, so bundling the graphs as classpath
     * resources costs nothing at startup (the main NN model opens the same
     * lazy way). Keys are graph names without the `.onnx` suffix.
     */
    constructor(bytesProvider: () -> Map<String, ByteArray>) :
        this(null, bytesProvider, null, 1)

    /**
     * Backend over an on-demand [modelStore] (Android): downloads and verifies
     * the five graphs on first use with streaming progress, then opens the ORT
     * sessions directly from disk without duplicating 41 MiB on the JVM heap.
     */
    constructor(modelStore: ReverseModelStore, threads: Int = 1) :
        this(null, null, modelStore, threads)

    init {
        val sources = listOfNotNull(directory, graphBytesProvider, modelStore).size
        require(sources == 1) {
            "exactly one of directory / graphBytesProvider / modelStore"
        }
    }

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "zj-practice-generation").apply { isDaemon = true }
    }
    private val sequence = AtomicLong(0)
    @Volatile private var activeToken: Long = 0
    private val activeCancel = AtomicReference<CancelSignal?>(null)
    private val disposed = AtomicBoolean(false)

    /** Opened on the worker thread by the first generation task. */
    @Volatile private var backend: OrtReverseInference? = null

    override fun start(
        spec: PracticeExerciseSpec,
        seed: Long,
        onDone: (Result<PracticeExercise>) -> Unit,
    ) = start(spec, seed, onProgress = {}, onDone = onDone)

    override fun start(
        spec: PracticeExerciseSpec,
        seed: Long,
        onProgress: (PracticeGenerationProgress) -> Unit,
        onDone: (Result<PracticeExercise>) -> Unit,
    ) {
        check(!disposed.get()) { "practice generation runner is disposed" }
        val token = sequence.incrementAndGet()
        activeToken = token
        val cancelSignal = CancelSignal()
        activeCancel.getAndSet(cancelSignal)?.cancel()

        worker.execute {
            fun report(progress: PracticeGenerationProgress) {
                if (activeToken == token && !disposed.get()) {
                    onProgress(progress)
                    requestRendering()
                }
            }

            val result = try {
                if (cancelSignal.isCancelled || activeToken != token || disposed.get()) {
                    throw CancellationException("Practice generation cancelled")
                }
                val inference = backend ?: openBackend(cancelSignal, ::report).also { backend = it }
                if (cancelSignal.isCancelled || activeToken != token || disposed.get()) {
                    throw CancellationException("Practice generation cancelled")
                }
                report(PracticeGenerationProgress.Generating)
                val generated = inference.withCancellation(cancelSignal) {
                    PracticeExerciseGenerator.generate(inference, spec, seed)
                }
                val exercise = generated.exercise
                if (generated.status == "verified" && exercise != null) {
                    Result.success(exercise)
                } else {
                    Result.failure(
                        IllegalStateException(
                            "exercise generation ${generated.status}: ${generated.rejections}",
                        ),
                    )
                }
            } catch (error: Throwable) {
                Result.failure(error)
            }
            activeCancel.compareAndSet(cancelSignal, null)
            if (activeToken == token && !disposed.get()) {
                activeToken = 0
                onDone(result)
            }
            requestRendering()
        }
    }

    private fun openBackend(
        cancelSignal: CancelSignal,
        report: (PracticeGenerationProgress) -> Unit,
    ): OrtReverseInference {
        val store = modelStore
        if (store != null) {
            var lastReportMs = 0L
            val dir = store.ensureReady(cancelSignal) { loaded, total ->
                val now = System.nanoTime() / 1_000_000L
                if (loaded == 0L || loaded >= total || now - lastReportMs >= PROGRESS_THROTTLE_MS) {
                    lastReportMs = now
                    report(PracticeGenerationProgress.Downloading(loaded, total))
                }
            }
            report(PracticeGenerationProgress.Starting)
            return OrtReverseInference(dir, threads = threads)
        }
        report(PracticeGenerationProgress.Starting)
        return graphBytesProvider?.let { OrtReverseInference(it(), threads = threads) }
            ?: OrtReverseInference(directory!!, threads = threads)
    }

    override fun cancel() {
        // Invalidate the in-flight token and abort any active download call;
        // its callback is dropped when the worker finishes.
        sequence.incrementAndGet()
        activeToken = 0
        activeCancel.getAndSet(null)?.cancel()
    }

    override fun trimMemory() {
        if (disposed.get()) return
        try {
            worker.execute {
                backend?.dispose()
                backend = null
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Already shut down.
        }
    }

    override fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        cancel()
        // Dispose the ORT sessions on the worker thread itself, as the final
        // queued task: native session.run() does not honor interruption, so
        // closing from the render thread (or shutdownNow) could close a
        // session still in use. shutdown() lets queued work finish first.
        try {
            worker.execute {
                backend?.dispose()
                backend = null
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Already shut down: nothing can be running on the worker.
        }
        worker.shutdown()
    }

    private fun requestRendering() {
        try {
            Gdx.graphics?.requestRendering()
        } catch (_: Throwable) {
            // Headless (tests/no Gdx app): the host polls on its next tick.
        }
    }

    companion object {
        private const val PROGRESS_THROTTLE_MS = 100L
    }
}
