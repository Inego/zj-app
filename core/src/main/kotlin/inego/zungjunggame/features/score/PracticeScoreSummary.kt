package inego.zungjunggame.features.score

/**
 * One required target pattern in a finished Pattern Practice exercise.
 *
 * [id] is the pattern's reference page id ([inego.zungjunggame.engine.PatternIds]);
 * [name] is its localized display name.
 */
data class PracticeTargetRow(
    val id: String,
    val name: String,
    val met: Boolean,
)

/**
 * Pattern Practice extension on [ScoreBreakdownContent]: exercise verdict,
 * attempt counters, target-pattern checklist, and any New Deal error.
 *
 * Null for every non-practice hand-end card.
 */
data class PracticeScoreSummary(
    val solved: Boolean,
    val verdictLabel: String,
    val countersLabel: String,
    val targets: List<PracticeTargetRow>,
    val generationError: String? = null,
) {
    /** Required pattern ids achieved by the player in this winning hand. */
    val metTargetIds: Set<String> = targets.asSequence().filter { it.met }.map { it.id }.toSet()

    /** Show a target-checklist block below Total whenever any target was missed. */
    val showTargetsSection: Boolean get() = targets.any { !it.met }
}
