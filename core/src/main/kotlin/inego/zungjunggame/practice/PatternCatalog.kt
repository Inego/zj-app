package inego.zungjunggame.practice

import inego.zungjunggame.engine.PatternIds

/**
 * Supported structural patterns for synthesized practice goals: every
 * Series 1-8 pattern id in [PatternIds] plus THIRTEEN_TERMINALS (10.1) and
 * SEVEN_PAIRS (10.2). Situational Series 9 ids, CHICKEN_HAND and the
 * fallback group ids are deliberately excluded — they are contextual or
 * scoring-internal, not constructive hand goals. (PatternIds carries 38
 * such ids; the Task 3.1 brief's "33" undercounts the tier variants.)
 */
object PatternCatalog {

    val ALL: List<String> = listOf(
        PatternIds.ALL_SEQUENCES,
        PatternIds.CONCEALED_HAND,
        PatternIds.NO_TERMINALS,
        PatternIds.MIXED_ONE_SUIT,
        PatternIds.PURE_ONE_SUIT,
        PatternIds.NINE_GATES,
        PatternIds.VALUE_HONOR_SETS,
        PatternIds.SMALL_THREE_DRAGONS,
        PatternIds.BIG_THREE_DRAGONS,
        PatternIds.SMALL_THREE_WINDS,
        PatternIds.BIG_THREE_WINDS,
        PatternIds.SMALL_FOUR_WINDS,
        PatternIds.BIG_FOUR_WINDS,
        PatternIds.ALL_HONORS,
        PatternIds.ALL_TRIPLETS,
        PatternIds.TWO_CONCEALED_TRIPLETS,
        PatternIds.THREE_CONCEALED_TRIPLETS,
        PatternIds.FOUR_CONCEALED_TRIPLETS,
        PatternIds.ONE_KONG,
        PatternIds.TWO_KONGS,
        PatternIds.THREE_KONGS,
        PatternIds.FOUR_KONGS,
        PatternIds.TWO_IDENTICAL_SEQUENCES,
        PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE,
        PatternIds.THREE_IDENTICAL_SEQUENCES,
        PatternIds.FOUR_IDENTICAL_SEQUENCES,
        PatternIds.THREE_SIMILAR_SEQUENCES,
        PatternIds.SMALL_THREE_SIMILAR_TRIPLETS,
        PatternIds.THREE_SIMILAR_TRIPLETS,
        PatternIds.NINE_TILE_STRAIGHT,
        PatternIds.THREE_CONSECUTIVE_TRIPLETS,
        PatternIds.FOUR_CONSECUTIVE_TRIPLETS,
        PatternIds.MIXED_LESSER_TERMINALS,
        PatternIds.PURE_LESSER_TERMINALS,
        PatternIds.MIXED_GREATER_TERMINALS,
        PatternIds.PURE_GREATER_TERMINALS,
        PatternIds.THIRTEEN_TERMINALS,
        PatternIds.SEVEN_PAIRS,
    )

    val SUPPORTED: Set<String> = ALL.toSet()

    fun toggle(current: PracticeGoals, id: String, count: Int = 1): PracticeGoals {
        if (id == PatternIds.VALUE_HONOR_SETS) {
            return if (current.minimumValueHonors == count) PracticeGoals(current.patterns - id)
            else PracticeGoals(current.patterns + id, count)
        }
        if (id in current.patterns) return current.copy(patterns = current.patterns - id)
        val peers = TIER_GROUPS.firstOrNull { id in it }.orEmpty()
        return current.copy(patterns = current.patterns - peers + id)
    }

    /** Mutually exclusive tier groups (at most one member per hand). */
    private val TIER_GROUPS: List<Set<String>> = listOf(
        setOf(PatternIds.MIXED_ONE_SUIT, PatternIds.PURE_ONE_SUIT),
        setOf(PatternIds.SMALL_THREE_DRAGONS, PatternIds.BIG_THREE_DRAGONS),
        setOf(
            PatternIds.SMALL_THREE_WINDS, PatternIds.BIG_THREE_WINDS,
            PatternIds.SMALL_FOUR_WINDS, PatternIds.BIG_FOUR_WINDS,
        ),
        setOf(
            PatternIds.TWO_CONCEALED_TRIPLETS, PatternIds.THREE_CONCEALED_TRIPLETS,
            PatternIds.FOUR_CONCEALED_TRIPLETS,
        ),
        setOf(PatternIds.ONE_KONG, PatternIds.TWO_KONGS, PatternIds.THREE_KONGS, PatternIds.FOUR_KONGS),
        setOf(
            PatternIds.TWO_IDENTICAL_SEQUENCES, PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE,
            PatternIds.THREE_IDENTICAL_SEQUENCES, PatternIds.FOUR_IDENTICAL_SEQUENCES,
        ),
        setOf(PatternIds.SMALL_THREE_SIMILAR_TRIPLETS, PatternIds.THREE_SIMILAR_TRIPLETS),
        setOf(PatternIds.THREE_CONSECUTIVE_TRIPLETS, PatternIds.FOUR_CONSECUTIVE_TRIPLETS),
        setOf(
            PatternIds.MIXED_LESSER_TERMINALS, PatternIds.PURE_LESSER_TERMINALS,
            PatternIds.MIXED_GREATER_TERMINALS, PatternIds.PURE_GREATER_TERMINALS,
        ),
    )

    fun validateCombo(patterns: Set<String>) = validateCombo(PracticeGoals(patterns))

    fun validateCombo(goals: PracticeGoals): ComboValidation {
        val patterns = goals.patterns
        if (patterns.isEmpty()) return ComboValidation.Invalid("empty pattern set")
        val unsupported = patterns - SUPPORTED
        if (unsupported.isNotEmpty()) {
            return ComboValidation.Invalid("unsupported pattern(s): ${unsupported.sorted().joinToString(",")}")
        }
        return if (PracticeCompatibility.supports(goals)) ComboValidation.Valid
        else ComboValidation.Invalid(CONFLICT)
    }

    internal const val CONFLICT = "No winning hand scores all selected patterns together."
}

sealed interface ComboValidation {
    data object Valid : ComboValidation
    data class Invalid(val reason: String) : ComboValidation
}
