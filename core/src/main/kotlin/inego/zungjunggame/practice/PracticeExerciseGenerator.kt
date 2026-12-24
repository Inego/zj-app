package inego.zungjunggame.practice

import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.HandScoreDetails
import inego.zungjunggame.engine.ReactionContext
import inego.zungjunggame.engine.Scoring
import kotlin.random.Random
import kotlin.time.TimeSource

/**
 * Difficulty tier as a `live_remaining` band at the target win: fewer tiles
 * remaining means a longer path from the opening deal, i.e. harder.
 */
class PracticeDifficulty(val liveRange: IntRange) {
    constructor(min: Int, max: Int) : this(min..max)

    companion object {
        val EASY = PracticeDifficulty(46..58)
        val MEDIUM = PracticeDifficulty(32..45)
        val HARD = PracticeDifficulty(18..31)
        val EXPERT = PracticeDifficulty(6..17)

        fun custom(range: IntRange): PracticeDifficulty = PracticeDifficulty(range)
    }
}

data class PracticeExerciseSpec(
    val goals: PracticeGoals,
    val difficulty: PracticeDifficulty,
    val playerSeat: Int = 0,
    val allowChickenHands: Boolean = false,
) {
    constructor(
        requiredPatterns: Set<String>, difficulty: PracticeDifficulty,
        playerSeat: Int = 0, allowChickenHands: Boolean = false,
    ) : this(PracticeGoals(requiredPatterns), difficulty, playerSeat, allowChickenHands)

    val requiredPatterns: Set<String> get() = goals.patterns
}

data class PracticeExercise(
    val spec: PracticeExerciseSpec,
    val request: PracticeRequest,
    val trace: PracticeVerifier.VerifiedTrace,
    val achievedScore: HandScoreDetails,
)

data class PracticeExerciseResult(
    val status: String,
    val exercise: PracticeExercise?,
    val targetTries: Int,
    val totalReverseAttempts: Int,
    val elapsedMs: Long,
    val rejections: Map<String, Int>,
)

/**
 * Full exercise generation (Task 3.1): synthesize a concrete pattern goal
 * with [PatternTargetSynthesizer], realize it with [ReverseGenerator], then
 * post-verify the scored patterns on the real terminal state — Stage 2's
 * chosen winning tile/draw can legitimately alter the scored pattern set
 * (concealed-triplet counts, incidental overrides), so a mismatch rejects
 * the candidate and a fresh target is tried.
 */
object PracticeExerciseGenerator {

    fun generate(
        backend: ReverseInferenceBackend,
        spec: PracticeExerciseSpec,
        seed: Long,
        maxTargetTries: Int = 8,
        maxReverseAttempts: Int = 40,
    ): PracticeExerciseResult {
        val started = TimeSource.Monotonic.markNow()
        val rejections = LinkedHashMap<String, Int>()
        fun reject(reason: String) {
            rejections[reason] = (rejections[reason] ?: 0) + 1
        }

        when (val validation = PatternCatalog.validateCombo(spec.goals)) {
            is ComboValidation.Invalid -> {
                reject("invalid_combo: ${validation.reason}")
                return PracticeExerciseResult(
                    status = "invalid_combo",
                    exercise = null,
                    targetTries = 0,
                    totalReverseAttempts = 0,
                    elapsedMs = (TimeSource.Monotonic.markNow() - started).inWholeMilliseconds,
                    rejections = rejections,
                )
            }
            ComboValidation.Valid -> Unit
        }

        val rng = Random(seed)
        var totalAttempts = 0
        for (tryIndex in 1..maxTargetTries) {
            val target = try {
                PatternTargetSynthesizer.synthesize(
                    goals = spec.goals,
                    difficulty = spec.difficulty,
                    playerSeat = spec.playerSeat,
                    dealer = spec.playerSeat,
                    allowChickenHands = spec.allowChickenHands,
                    rng = Random(rng.nextLong()),
                )
            } catch (error: PatternSynthesisException) {
                reject("synthesize: ${error.message?.substringBefore(":")?.trim()}")
                continue
            }
            val generated = ReverseGenerator.generate(
                backend = backend,
                request = target.request,
                seed = rng.nextLong(),
                maxAttempts = maxReverseAttempts,
                allowChickenDefault = spec.allowChickenHands,
            )
            totalAttempts += generated.attemptsUsed
            for ((reason, count) in generated.rejections) {
                rejections[reason] = (rejections[reason] ?: 0) + count
            }
            if (generated.status != "verified" || generated.traces.isEmpty()) {
                reject("reverse_budget_exhausted")
                continue
            }
            val trace = generated.traces.first()
            val cut = trace.cutState
            if (cut.isTerminal() && cut.terminalWinnerSeat() != spec.playerSeat) {
                reject("post_verify: winner mismatch")
                continue
            }
            // Non-terminal cuts must be immediately winnable: the player
            // seat needs a legal Hu at the cut (after_draw /
            // after_supplement on hand, after_discard via its reaction).
            if (!cut.isTerminal() && !hasLegalHuAtCut(cut, spec.playerSeat)) {
                reject("post_verify: no legal Hu at cut")
                continue
            }
            // Generated traces end at the cut boundary (after_draw /
            // after_discard), before the Hu declaration itself, so the cut
            // hand is scored as a completed shape (terminal cuts use the
            // state-based terminal scorer).
            val achieved = scoreCutHand(cut, spec.playerSeat)
            if (!spec.goals.satisfiedBy(achieved)) {
                reject("post_verify: achieved patterns differ")
                continue
            }
            return PracticeExerciseResult(
                status = "verified",
                exercise = PracticeExercise(spec, target.request, trace, achieved),
                targetTries = tryIndex,
                totalReverseAttempts = totalAttempts,
                elapsedMs = (TimeSource.Monotonic.markNow() - started).inWholeMilliseconds,
                rejections = rejections,
            )
        }
        return PracticeExerciseResult(
            status = "budget_exhausted",
            exercise = null,
            targetTries = maxTargetTries,
            totalReverseAttempts = totalAttempts,
            elapsedMs = (TimeSource.Monotonic.markNow() - started).inWholeMilliseconds,
            rejections = rejections,
        )
    }

    private fun hasLegalHuAtCut(cut: GameState, playerSeat: Int): Boolean {
        val legal: ChoiceList = when (cut.decisionType) {
            DecisionType.ActOnHand -> cut.enumerateHandActions(playerSeat)
            DecisionType.ReactToDiscard -> {
                val context = ReactionContext.fromState(cut) ?: return false
                cut.enumerateReactions(context, playerSeat)
            }
        }
        return legal.asList().any { it.kind == ChoiceKind.Hu }
    }

    private fun scoreCutHand(cut: GameState, playerSeat: Int): HandScoreDetails {
        if (cut.isTerminal()) return Scoring.computeHandScoreDetails(cut)
        val ps = cut.players[playerSeat].copy()
        var claimedDiscard = -1
        var winningTile = -1
        if (cut.decisionType == DecisionType.ReactToDiscard && cut.lastDiscarded >= 0) {
            winningTile = cut.lastDiscarded
            ps.concealed[winningTile]++
            claimedDiscard = winningTile
        } else if (cut.lastDrawnPlayer == playerSeat && cut.lastDrawnTile >= 0) {
            winningTile = cut.lastDrawnTile
        }
        return Scoring.computeHandScoreDetails(
            ps, playerSeat, cut.eastSeat,
            allowChickenHands = cut.allowChickenHands,
            claimedDiscard = claimedDiscard,
            winningTile = winningTile,
        )
    }
}
