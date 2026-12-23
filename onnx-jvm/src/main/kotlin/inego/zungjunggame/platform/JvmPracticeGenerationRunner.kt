package inego.zungjunggame.platform

import com.badlogic.gdx.Gdx
import inego.zungjunggame.practice.PracticeExercise
import inego.zungjunggame.practice.PracticeExerciseGenerator
import inego.zungjunggame.practice.PracticeExerciseSpec
import inego.zungjunggame.practice.ReverseBackendProvider
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * JVM [ReverseBackendProvider.PracticeGenerationRunner] over a single
 * daemon worker thread (Task 3.2). The ORT reverse sessions are opened
 * lazily on that worker thread only — never on the render thread and
 * never concurrently — and reused across requests. A monotonic token
 * drops callbacks of cancelled/superseded requests, and completion wakes
 * the render loop via `requestRendering()` because the app runs with
 * continuous rendering off.
 */
class JvmPracticeGenerationRunner private constructor(
    private val directory: File?,
    private val graphBytesProvider: (() -> Map<String, ByteArray>)?,
) : ReverseBackendProvider.PracticeGenerationRunner {

    /** Backend over the fp16w graphs in an external [directory] (tests/tools). */
    constructor(directory: File) : this(directory, null)

    /**
     * Backend over graphs supplied lazily by [bytesProvider] — invoked on
     * the worker thread at first use, so bundling the graphs as classpath
     * resources costs nothing at startup (the main NN model opens the same
     * lazy way). Keys are graph names without the `.onnx` suffix.
     */
    constructor(bytesProvider: () -> Map<String, ByteArray>) : this(null, bytesProvider)

    init {
        require((directory == null) != (graphBytesProvider == null)) {
            "exactly one of directory / graphBytesProvider"
        }
    }

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "zj-practice-generation").apply { isDaemon = true }
    }
    private val sequence = AtomicLong(0)
    @Volatile private var activeToken: Long = 0
    private val disposed = AtomicBoolean(false)

    /** Opened on the worker thread by the first generation task. */
    @Volatile private var backend: OrtReverseInference? = null

    override fun start(
        spec: PracticeExerciseSpec,
        seed: Long,
        onDone: (Result<PracticeExercise>) -> Unit,
    ) {
        check(!disposed.get()) { "practice generation runner is disposed" }
        val token = sequence.incrementAndGet()
        activeToken = token
        worker.execute {
            val result = try {
                val inference = backend ?: (
                    graphBytesProvider?.let { OrtReverseInference(it(), threads = 1) }
                        ?: OrtReverseInference(directory!!, threads = 1)
                    ).also { backend = it }
                val generated = PracticeExerciseGenerator.generate(inference, spec, seed)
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
            if (activeToken == token && !disposed.get()) {
                activeToken = 0
                onDone(result)
            }
            requestRendering()
        }
    }

    override fun cancel() {
        // Invalidate the in-flight token; its callback is dropped when the
        // worker finishes (the next start gets a fresh, larger token).
        sequence.incrementAndGet()
        activeToken = 0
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
}
