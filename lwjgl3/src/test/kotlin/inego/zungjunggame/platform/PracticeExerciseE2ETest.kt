package inego.zungjunggame.platform

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engines.DefaultEngine
import inego.zungjunggame.engines.PlayingEngine
import inego.zungjunggame.engines.nn.NnInference
import inego.zungjunggame.engines.nn.NnPlayingEngine
import inego.zungjunggame.practice.ExerciseStatus
import inego.zungjunggame.practice.GuidedWithFallback
import inego.zungjunggame.practice.LiveOpponents
import inego.zungjunggame.practice.PracticeDifficulty
import inego.zungjunggame.practice.PracticeExercise
import inego.zungjunggame.practice.PracticeExerciseGenerator
import inego.zungjunggame.practice.PracticeExerciseSession
import inego.zungjunggame.practice.PracticeExerciseSpec
import inego.zungjunggame.practice.PracticePathRecovery
import java.io.File as JavaFile
import java.nio.FloatBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume

/**
 * Task 3.1 e2e: exercise generation across the pattern/difficulty
 * matrix, guided-replay playability (must be 100% SOLVED), and a live-AI
 * opponent leg (measurement only — divergence never fails the test; the
 * player seat is driven target-seeking once off the reference line).
 * Gated on `-PreverseOnnxDir`; coach model via `-PcoachOnnx` or the
 * default `onnx-models/v3-xl-coach-fp16w.onnx` when present.
 */
class PracticeExerciseE2ETest {

    private data class Case(val label: String, val patterns: Set<String>, val difficulty: PracticeDifficulty)

    private val cases = listOf(
        Case("all-sequences-easy", setOf(PatternIds.ALL_SEQUENCES), PracticeDifficulty.EASY),
        Case("concealed-hand-easy", setOf(PatternIds.CONCEALED_HAND), PracticeDifficulty.EASY),
        Case("no-terminals-medium", setOf(PatternIds.NO_TERMINALS), PracticeDifficulty.MEDIUM),
        Case("all-triplets-medium", setOf(PatternIds.ALL_TRIPLETS), PracticeDifficulty.MEDIUM),
        Case("seven-pairs-medium", setOf(PatternIds.SEVEN_PAIRS), PracticeDifficulty.MEDIUM),
        Case("thirteen-terminals-easy", setOf(PatternIds.THIRTEEN_TERMINALS), PracticeDifficulty.EASY),
        Case("nine-gates-medium", setOf(PatternIds.NINE_GATES), PracticeDifficulty.MEDIUM),
        Case(
            "pure-one-suit-all-triplets-hard",
            setOf(PatternIds.PURE_ONE_SUIT, PatternIds.ALL_TRIPLETS), PracticeDifficulty.HARD,
        ),
        Case(
            "all-sequences-similar-medium",
            setOf(PatternIds.ALL_SEQUENCES, PatternIds.THREE_SIMILAR_SEQUENCES), PracticeDifficulty.MEDIUM,
        ),
        Case(
            "mixed-value-honors-hard",
            setOf(PatternIds.MIXED_ONE_SUIT, PatternIds.VALUE_HONOR_SETS), PracticeDifficulty.HARD,
        ),
        Case(
            "one-kong-all-triplets-hard",
            setOf(PatternIds.ONE_KONG, PatternIds.ALL_TRIPLETS), PracticeDifficulty.HARD,
        ),
        Case(
            "triple-combo-hard",
            setOf(
                PatternIds.ALL_SEQUENCES, PatternIds.CONCEALED_HAND,
                PatternIds.TWO_IDENTICAL_SEQUENCES,
            ),
            PracticeDifficulty.HARD,
        ),
        // Open-meld coverage: three identical chows are emitted as open
        // chow melds, and excess triplets over TWO_CONCEALED_TRIPLETS as
        // open pungs (both need a concrete `from` for Stage 1 to complete).
        Case(
            "three-identical-sequences-medium",
            setOf(PatternIds.THREE_IDENTICAL_SEQUENCES), PracticeDifficulty.MEDIUM,
        ),
        Case(
            "all-triplets-two-concealed-medium",
            setOf(PatternIds.ALL_TRIPLETS, PatternIds.TWO_CONCEALED_TRIPLETS),
            PracticeDifficulty.MEDIUM,
        ),
    )

    @Test
    fun practiceExerciseEndToEnd() {
        val onnxDirPath = System.getProperty("zj.reverseOnnxDir")
        Assume.assumeTrue("zj.reverseOnnxDir not provided", !onnxDirPath.isNullOrEmpty())
        Assume.assumeTrue("onnx dir missing: $onnxDirPath", JavaFile(onnxDirPath).isDirectory)

        val backend = OrtReverseInference(JavaFile(onnxDirPath), threads = 1)
        val coach = loadCoachEngine()
        val generated = mutableListOf<Pair<Case, PracticeExercise>>()
        try {
            for ((idx, case) in cases.withIndex()) {
                val spec = PracticeExerciseSpec(
                    requiredPatterns = case.patterns,
                    difficulty = case.difficulty,
                    playerSeat = 0,
                    allowChickenHands = false,
                )
                val result = PracticeExerciseGenerator.generate(
                    backend = backend,
                    spec = spec,
                    seed = 20261221L + 7919L * idx,
                )
                val exercise = result.exercise
                println(
                    "exercise ${case.label}: status=${result.status} targetTries=${result.targetTries} " +
                        "reverseAttempts=${result.totalReverseAttempts} elapsedMs=${result.elapsedMs} " +
                        "liveRemaining=${exercise?.trace?.cutState?.liveWallSize} " +
                        "achievedScore=${exercise?.achievedScore?.totalScore} " +
                        "achievedIds=${exercise?.achievedScore?.components?.map { it.id }} " +
                        "rejections=${result.rejections}",
                )
                assertEquals("verified", result.status, "${case.label} generation failed: ${result.rejections}")
                val verifiedExercise = exercise ?: error("${case.label}: missing exercise")
                val ids = verifiedExercise.achievedScore.components.map { it.id }.toSet()
                assertTrue(ids.containsAll(case.patterns), "${case.label}: achieved $ids missing ${case.patterns}")
                generated += case to verifiedExercise
            }
        } finally {
            backend.dispose()
        }

        var guidedSolved = 0
        var liveFinished = 0
        var liveDiverged = 0
        var liveSolved = 0
        var recoveryAttempts = 0
        var recoveryHits = 0
        for ((case, exercise) in generated) {
            val guided = PracticeExerciseSession(
                exercise,
                GuidedWithFallback(exercise.trace.events, DefaultEngine()),
            )
            replayGuided(guided)
            println(
                "guided ${case.label}: status=${guided.status} errors=${guided.errorCount} " +
                    "playerMoves=${guided.playerMoves}",
            )
            assertEquals(ExerciseStatus.SOLVED, guided.status, "${case.label} guided replay must solve")
            assertEquals(0, guided.errorCount)
            guidedSolved++

            // Happy-path recovery probe (measurement only): diverge at the
            // first player decision, then roll the coach engine forward
            // from the snapshot under the same goal guards the session uses.
            val diverged = PracticeExerciseSession(
                exercise,
                GuidedWithFallback(exercise.trace.events, coach.engine),
                autoAdvance = false,
            )
            diverged.advanceToPlayerTurn()
            val firstHint = diverged.referenceHint()
            val alternative = diverged.legalPlayerChoices()
                .firstOrNull { it.kind == ChoiceKind.Discard && it != firstHint }
            if (alternative != null && diverged.status == ExerciseStatus.IN_PROGRESS) {
                diverged.submitPlayerChoiceStep(alternative)
                val snapshot = diverged.beginRecoverySnapshot()
                if (snapshot != null) {
                    val startedMs = System.currentTimeMillis()
                    val recovered = PracticePathRecovery.recover(
                        snapshot, diverged.goals, diverged.playerSeat, coach.engine,
                    )
                    val elapsedMs = System.currentTimeMillis() - startedMs
                    recoveryAttempts++
                    if (recovered != null) recoveryHits++
                    println(
                        "recovery(${coach.label}) ${case.label}: recovered=${recovered != null} " +
                            "events=${recovered?.size ?: 0} elapsedMs=$elapsedMs",
                    )
                    assertTrue(
                        elapsedMs < 5_000,
                        "${case.label} recovery rollout took ${elapsedMs}ms (expected well under 200ms on Desktop CPU)",
                    )
                    if (recovered != null) {
                        assertTrue(
                            diverged.installRecoveredPath(diverged.playerMoves, recovered),
                            "${case.label} installRecoveredPath failed",
                        )
                        var rGuard = 0
                        while (diverged.status == ExerciseStatus.IN_PROGRESS && rGuard++ < 600) {
                            diverged.advanceToPlayerTurn()
                            if (diverged.status != ExerciseStatus.IN_PROGRESS) break
                            val hint = diverged.referenceHint()
                                ?: error("${case.label} recovered path lost reference line at move $rGuard")
                            diverged.submitPlayerChoiceStep(hint)
                        }
                        assertEquals(
                            ExerciseStatus.SOLVED,
                            diverged.status,
                            "${case.label} recovered path must replay to SOLVED",
                        )
                    }
                }
            }

            val live = PracticeExerciseSession(exercise, LiveOpponents(coach.engine))
            val divergence = replayLive(live, exercise)
            println(
                "live(${coach.label}) ${case.label}: status=${live.status} errors=${live.errorCount} " +
                    "playerMoves=${live.playerMoves} divergedAtMove=$divergence",
            )
            if (live.status != ExerciseStatus.IN_PROGRESS) liveFinished++
            if (divergence >= 0) liveDiverged++
            if (live.status == ExerciseStatus.SOLVED) liveSolved++
        }
        coach.runtime?.dispose()
        println(
            "exercise summary: generated=${generated.size}/${cases.size} guidedSolved=$guidedSolved/${cases.size} " +
                "liveFinished=$liveFinished/${cases.size} liveSolved=$liveSolved/${cases.size} " +
                "liveDiverged=$liveDiverged/${cases.size} recovery=$recoveryHits/$recoveryAttempts coach=${coach.label}",
        )
        assertEquals(cases.size, guidedSolved)
    }

    private fun replayGuided(session: PracticeExerciseSession) {
        var guard = 0
        while (session.status == ExerciseStatus.IN_PROGRESS && guard++ < 600) {
            val hint = session.referenceHint()
                ?: error(
                    "guided replay lost the reference line at move $guard (status=${session.status}, " +
                        "onLine=${session.onReferenceLine}, refIndex=${session.referenceEventIndex}, " +
                        "nextRef=${session.debugNextReference()}, decision=${session.state.decisionType}, " +
                        "current=${session.state.currentPlayer}, legal=${session.legalPlayerChoices()})",
                )
            session.submitPlayerChoice(hint)
        }
        check(session.status != ExerciseStatus.IN_PROGRESS) { "guided replay did not terminate" }
    }

    /** Returns the player-move index where the live line diverged, or -1. */
    private fun replayLive(session: PracticeExerciseSession, exercise: PracticeExercise): Int {
        var divergedAt = -1
        var guard = 0
        while (session.status == ExerciseStatus.IN_PROGRESS && guard++ < 600) {
            val hint = session.referenceHint()
            if (hint == null && divergedAt < 0) divergedAt = session.playerMoves
            // Off-line, drive the player target-seeking (not blind discards):
            // WallMode.PERSONAL preserves seat 0's own draws, so this
            // measures true playability against live opponents.
            val choice = hint ?: targetSeekingChoice(session, exercise)
            if (!session.submitPlayerChoice(choice).applied) break
        }
        return divergedAt
    }

    /**
     * Target-seeking fallback: take a satisfying Hu first; declare/claim
     * only melds present in the synthesized target; otherwise discard the
     * tile most surplus to the target's remaining concealed+meld counts.
     */
    private fun targetSeekingChoice(
        session: PracticeExerciseSession,
        exercise: PracticeExercise,
    ): Choice {
        val legal = session.legalPlayerChoices()
        check(legal.isNotEmpty()) { "no legal player choices in target-seeking fallback" }
        val seatObs = exercise.request.target.seats[exercise.spec.playerSeat]
        val targetMelds = seatObs?.melds.orEmpty()
        val exposedKeys = exposedMeldKeys(session.state.players[exercise.spec.playerSeat])
        val remainingMelds = targetMelds.filter { meld ->
            val key = meld.kind to meld.tiles.sorted()
            val idx = exposedKeys.indexOf(key)
            if (idx >= 0) {
                exposedKeys.removeAt(idx)
                false
            } else {
                true
            }
        }

        val hu = legal.firstOrNull { it.kind == ChoiceKind.Hu }
        if (hu != null && huSatisfiesRequired(session, exercise.spec.requiredPatterns)) return hu

        legal.firstOrNull { it.kind == ChoiceKind.ConcealedKong }?.let { choice ->
            if (remainingMelds.any { it.kind == "concealed_kong" && it.tiles.firstOrNull() == choice.payload }) {
                return choice
            }
        }
        legal.firstOrNull { it.kind == ChoiceKind.PromoteKong }?.let { choice ->
            if (remainingMelds.any { it.kind == "kong" && it.tiles.firstOrNull() == choice.payload }) {
                return choice
            }
        }
        legal.firstOrNull { it.kind == ChoiceKind.Kong }?.let { choice ->
            if (remainingMelds.any { it.kind == "kong" && it.tiles.firstOrNull() == choice.payload }) {
                return choice
            }
        }
        legal.firstOrNull { it.kind == ChoiceKind.Pung }?.let { choice ->
            if (remainingMelds.any { it.kind == "pung" && it.tiles.firstOrNull() == choice.payload }) {
                return choice
            }
        }
        legal.firstOrNull { it.kind == ChoiceKind.Chow }?.let { choice ->
            val tiles = listOf(choice.payload, choice.payload + 1, choice.payload + 2)
            if (remainingMelds.any { it.kind == "chow" && it.tiles.sorted() == tiles }) return choice
        }

        val discards = legal.filter { it.kind == ChoiceKind.Discard }
        if (discards.isNotEmpty()) {
            val keepCounts = IntArray(34)
            for (tile in seatObs?.concealed.orEmpty()) keepCounts[tile]++
            for (meld in targetMelds) for (tile in meld.tiles) keepCounts[tile]++
            val ps = session.state.players[exercise.spec.playerSeat]
            for (i in 0 until ps.meldCount) {
                for (tile in exposedMeldTiles(ps, i)) keepCounts[tile]--
            }
            val surplus = discards.maxOf { choice ->
                ps.concealed[choice.payload] - keepCounts[choice.payload].coerceAtLeast(0)
            }
            if (surplus > 0) {
                return discards.first {
                    ps.concealed[it.payload] - keepCounts[it.payload].coerceAtLeast(0) == surplus
                }
            }
            return discards.first()
        }

        legal.firstOrNull { it.kind == ChoiceKind.Keep }?.let { return it }
        legal.firstOrNull { it.kind == ChoiceKind.Pass }?.let { return it }
        return hu ?: legal.first()
    }

    private fun exposedMeldTiles(ps: PlayerState, slot: Int): List<Int> {
        val value = ps.meldValue[slot]
        return if (ps.meldKind[slot] == PlayerState.MELD_CHOW) {
            val first = (value / 7) * 9 + (value % 7)
            listOf(first, first + 1, first + 2)
        } else {
            val copies = if (ps.pungsKongs[value] == PlayerState.PK_OPEN_PUNG) 3 else 4
            List(copies) { value }
        }
    }

    private fun exposedMeldKeys(ps: PlayerState): MutableList<Pair<String, List<Int>>> {
        val keys = mutableListOf<Pair<String, List<Int>>>()
        for (i in 0 until ps.meldCount) {
            val kind = if (ps.meldKind[i] == PlayerState.MELD_CHOW) {
                "chow"
            } else {
                when (ps.pungsKongs[ps.meldValue[i]]) {
                    PlayerState.PK_OPEN_PUNG -> "pung"
                    PlayerState.PK_OPEN_KONG -> "kong"
                    else -> "concealed_kong"
                }
            }
            keys += kind to exposedMeldTiles(ps, i).sorted()
        }
        return keys
    }

    private fun huSatisfiesRequired(
        session: PracticeExerciseSession,
        required: Set<String>,
    ): Boolean {
        val state = session.state
        val ps = state.players[session.playerSeat].copy()
        var claimedDiscard = -1
        var winningTile = -1
        if (state.decisionType == DecisionType.ReactToDiscard && state.lastDiscarded >= 0) {
            winningTile = state.lastDiscarded
            if (ps.concealed[winningTile] >= 4) return false
            ps.concealed[winningTile]++
            claimedDiscard = winningTile
        } else if (state.lastDrawnPlayer == session.playerSeat && state.lastDrawnTile >= 0) {
            winningTile = state.lastDrawnTile
        }
        val details = Scoring.computeHandScoreDetails(
            ps, session.playerSeat, state.eastSeat,
            allowChickenHands = false,
            claimedDiscard = claimedDiscard,
            winningTile = winningTile,
        )
        return details.components.map { it.id }.toSet().containsAll(required)
    }

    // --------------------------------------------------------------- coach NN

    private class Coach(val label: String, val engine: PlayingEngine, val runtime: NnInference?)

    private fun loadCoachEngine(): Coach {
        val file = resolveCoachFile()
            ?: return Coach("default-engine(fallback, coach onnx missing)", DefaultEngine(), null)
        return try {
            val runtime = DirectOrtRuntime(file)
            Coach(
                "nn-coach:${file.name}",
                NnPlayingEngine(runtime, DefaultEngine()),
                runtime,
            )
        } catch (error: Exception) {
            println("exercise coach load failed (${error.message}); falling back to DefaultEngine")
            Coach("default-engine(fallback, coach load failed)", DefaultEngine(), null)
        }
    }

    private fun resolveCoachFile(): JavaFile? {
        val prop = System.getProperty("zj.coachOnnx")
        if (!prop.isNullOrEmpty() && JavaFile(prop).isFile) return JavaFile(prop)
        var dir: JavaFile? = JavaFile("").absoluteFile
        repeat(4) {
            val candidate = dir?.let { JavaFile(it, "onnx-models/v3-xl-coach-fp16w.onnx") }
            if (candidate != null && candidate.isFile) return candidate
            dir = dir?.parentFile
        }
        return null
    }

    /** Minimal synchronous policy runtime (mirrors OrtCpuInference's policy path). */
    private class DirectOrtRuntime(file: JavaFile) : NnInference {
        private val environment = OrtEnvironment.getEnvironment()
        private val session: OrtSession = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1)
            environment.createSession(file.absolutePath, options)
        }
        private val inputShape = longArrayOf(1, NnInference.CHANNELS.toLong(), NnInference.TILES.toLong())

        override fun infer(features: FloatArray): FloatArray? = try {
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(features), inputShape).use { input ->
                session.run(mapOf(NnInference.FEATURES to input), setOf(NnInference.LOGITS)).use { result ->
                    val tensor = result.get(NnInference.LOGITS).orElse(null) as? OnnxTensor
                    val buffer = tensor?.floatBuffer ?: return null
                    FloatArray(buffer.remaining()).also { buffer.get(it) }
                }
            }
        } catch (_: Exception) {
            null
        }

        override fun dispose() {
            session.close()
        }
    }
}
