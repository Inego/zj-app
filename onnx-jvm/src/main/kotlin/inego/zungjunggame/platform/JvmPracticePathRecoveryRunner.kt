package inego.zungjunggame.platform

import com.badlogic.gdx.Gdx
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engines.PlayingEngine
import inego.zungjunggame.practice.PracticeGoals
import inego.zungjunggame.practice.PracticePathRecovery
import inego.zungjunggame.practice.PracticePathRecoveryRunner
import inego.zungjunggame.practice.RevEvent
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * JVM [PracticePathRecoveryRunner] over a single daemon worker thread.
 * The rollout's NN calls share the live engine's ORT session with the
 * render thread's opponent stepping; [OrtCpuInference] serializes those
 * runs, so this thread only ever contends for one decision at a time.
 * A monotonic token supersedes in-flight searches: [cancel] invalidates
 * the token and the rollout's cancelled predicate aborts at the next NN
 * call. Completion wakes the render loop via `requestRendering()`
 * because the app runs with continuous rendering off.
 */
class JvmPracticePathRecoveryRunner : PracticePathRecoveryRunner {

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "zj-practice-path-recovery").apply { isDaemon = true }
    }
    private val sequence = AtomicLong(0)
    @Volatile private var activeToken: Long = 0
    private val disposed = AtomicBoolean(false)

    override fun start(
        snapshot: GameState,
        goals: PracticeGoals,
        playerSeat: Int,
        engine: PlayingEngine,
        onDone: (List<RevEvent>?) -> Unit,
    ) {
        check(!disposed.get()) { "practice path recovery runner is disposed" }
        val token = sequence.incrementAndGet()
        activeToken = token
        worker.execute {
            val recovered = try {
                PracticePathRecovery.recover(
                    snapshot, goals, playerSeat, engine,
                    cancelled = { activeToken != token || disposed.get() },
                )
            } catch (_: Throwable) {
                null
            }
            if (activeToken == token && !disposed.get()) {
                activeToken = 0
                onDone(recovered)
            }
            requestRendering()
        }
    }

    override fun cancel() {
        sequence.incrementAndGet()
        activeToken = 0
    }

    override fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        cancel()
        // Let queued work observe the cancelled token and drain; native
        // session.run() does not honor interruption, and the shared ORT
        // session is owned (and closed) by the inference, not this runner.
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
