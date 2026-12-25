package inego.zungjunggame.practice

import inego.zungjunggame.engine.HandScoreDetails
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.PatternValues

/** Required scoring components. Only Value Honor is cumulative within one pattern. */
data class PracticeGoals(
    val patterns: Set<String> = emptySet(),
    val minimumValueHonors: Int = if (PatternIds.VALUE_HONOR_SETS in patterns) 1 else 0,
) {
    init {
        require(if (PatternIds.VALUE_HONOR_SETS in patterns) minimumValueHonors in 1..4 else minimumValueHonors == 0)
    }

    fun count(id: String): Int = when {
        id == PatternIds.VALUE_HONOR_SETS -> minimumValueHonors
        id in patterns -> 1
        else -> 0
    }

    fun pointsFor(id: String): Int = PatternValues.BASE_POINTS.getValue(id) * count(id)

    val targetPoints: Int get() = patterns.sumOf(::pointsFor)

    // Use scored components, so listed limits and the scorer's chosen arrangement
    // apply equally to generated hands, actual wins and the results checklist.
    fun met(id: String, score: HandScoreDetails): Boolean {
        if (id !in patterns) return false
        val component = score.components.firstOrNull { it.id == id } ?: return false
        return id != PatternIds.VALUE_HONOR_SETS ||
            component.points >= minimumValueHonors * PatternValues.VALUE_HONOR_POINTS
    }

    fun satisfiedBy(score: HandScoreDetails) = patterns.all { met(it, score) }
}
