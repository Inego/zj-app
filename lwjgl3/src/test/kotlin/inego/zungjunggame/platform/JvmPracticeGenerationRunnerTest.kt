package inego.zungjunggame.platform

import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.practice.PracticeDifficulty
import inego.zungjunggame.practice.PracticeExerciseSpec
import java.io.File as JavaFile
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume

/**
 * Task 3.2 JVM runner lifecycle over the real fp16w reverse backend:
 * generation completes off the calling thread, and a cancelled request's
 * callback is dropped (monotonic token) when a later request completes.
 * Gated on `-PreverseOnnxDir`, like the other reverse e2e tests.
 */
class JvmPracticeGenerationRunnerTest {

    @Test
    fun generationCompletesAndCancelDropsStaleCallback() {
        val onnxDirPath = System.getProperty("zj.reverseOnnxDir")
        Assume.assumeTrue("zj.reverseOnnxDir not provided", !onnxDirPath.isNullOrEmpty())
        Assume.assumeTrue("onnx dir missing: $onnxDirPath", JavaFile(onnxDirPath).isDirectory)

        val runner = JvmPracticeGenerationRunner(JavaFile(onnxDirPath))
        try {
            val spec = PracticeExerciseSpec(
                requiredPatterns = setOf(PatternIds.ALL_SEQUENCES),
                difficulty = PracticeDifficulty.EASY,
                playerSeat = 0,
                allowChickenHands = false,
            )
            val callbacks = ConcurrentLinkedQueue<String>()
            val done = CountDownLatch(1)

            runner.start(spec, seed = 7L) { result ->
                callbacks += if (result.isSuccess) "first" else "first-failure"
                done.countDown()
            }
            runner.cancel()
            runner.start(spec, seed = 8L) { result ->
                callbacks += if (result.isSuccess) "second" else "second-failure:${result.exceptionOrNull()?.message}"
                done.countDown()
            }
            assertTrue(done.await(120, TimeUnit.SECONDS), "second generation never completed")
            assertEquals(listOf("second"), callbacks.toList(), "cancelled first callback must be dropped")
        } finally {
            runner.dispose()
        }
    }
}
