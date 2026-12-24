package inego.zungjunggame.practice

import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.PatternValues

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

    /** Patterns at/above the listed-limit threshold: when present they are
     *  the only scoring component (ScoringDetail ScoreBuildState), so they
     *  cannot be combined with any other goal. */
    val LISTED_LIMIT = PatternValues.BASE_POINTS.filterValues { it >= 320 }.keys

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

    private val DRAGON_PATTERNS = setOf(
        PatternIds.SMALL_THREE_DRAGONS, PatternIds.BIG_THREE_DRAGONS,
    )
    private val WIND_PATTERNS = setOf(
        PatternIds.SMALL_THREE_WINDS, PatternIds.BIG_THREE_WINDS,
        PatternIds.SMALL_FOUR_WINDS, PatternIds.BIG_FOUR_WINDS,
    )
    /** Patterns whose sets are all triplets/kongs (no chows). */
    private val TRIPLET_SET_PATTERNS = setOf(
        PatternIds.ALL_TRIPLETS,
        PatternIds.TWO_CONCEALED_TRIPLETS, PatternIds.THREE_CONCEALED_TRIPLETS,
        PatternIds.FOUR_CONCEALED_TRIPLETS,
        PatternIds.ONE_KONG, PatternIds.TWO_KONGS, PatternIds.THREE_KONGS, PatternIds.FOUR_KONGS,
        PatternIds.SMALL_THREE_SIMILAR_TRIPLETS, PatternIds.THREE_SIMILAR_TRIPLETS,
        PatternIds.THREE_CONSECUTIVE_TRIPLETS, PatternIds.FOUR_CONSECUTIVE_TRIPLETS,
    ) + DRAGON_PATTERNS + WIND_PATTERNS + setOf(
        PatternIds.ALL_HONORS, PatternIds.VALUE_HONOR_SETS,
    )
    /** Patterns whose sets include chows of a fixed skeleton. */
    private val CHOW_SET_PATTERNS = setOf(
        PatternIds.TWO_IDENTICAL_SEQUENCES, PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE,
        PatternIds.THREE_IDENTICAL_SEQUENCES, PatternIds.FOUR_IDENTICAL_SEQUENCES,
        PatternIds.THREE_SIMILAR_SEQUENCES, PatternIds.NINE_TILE_STRAIGHT,
    )

    fun validateCombo(patterns: Set<String>) = validateCombo(PracticeGoals(patterns))

    fun validateCombo(goals: PracticeGoals): ComboValidation {
        val patterns = goals.patterns
        if (patterns.isEmpty()) return ComboValidation.Invalid("empty pattern set")
        val unsupported = patterns - SUPPORTED
        if (unsupported.isNotEmpty()) {
            return ComboValidation.Invalid("unsupported pattern(s): ${unsupported.sorted().joinToString(",")}")
        }
        if (patterns.size > 1) {
            if (PatternIds.THIRTEEN_TERMINALS in patterns) {
                return ComboValidation.Invalid("Thirteen Terminals cannot score other structural patterns")
            }
            val listed = patterns intersect LISTED_LIMIT
            if (listed.isNotEmpty()) {
                return ComboValidation.Invalid(
                    "listed-limit pattern(s) ${listed.sorted().joinToString(",")} cannot combine with other patterns",
                )
            }
        }
        for (group in TIER_GROUPS) {
            val present = patterns intersect group
            if (present.size > 1) {
                return ComboValidation.Invalid(
                    "mutually exclusive tiers combined: ${present.sorted().joinToString(",")}",
                )
            }
        }
        fun has(id: String) = id in patterns
        fun anyOf(ids: Set<String>) = patterns.any { it in ids }

        if (goals.minimumValueHonors > 0) {
            if (has(PatternIds.PURE_LESSER_TERMINALS)) {
                return ComboValidation.Invalid("Pure Lesser Terminals cannot contain Value Honors")
            }
            if (has(PatternIds.SMALL_THREE_DRAGONS) && goals.minimumValueHonors == 4) {
                return ComboValidation.Invalid("Small Three Dragons needs a dragon pair")
            }
        }

        // SEVEN_PAIRS / THIRTEEN_TERMINALS shape constraints. Irregular hands
        // have no sets, so any set-shaped goal is impossible; CONCEALED_HAND
        // is never emitted on the seven-pairs scoring path either.
        if (has(PatternIds.SEVEN_PAIRS)) {
            val setShaped = mutableListOf<String>()
            if (has(PatternIds.CONCEALED_HAND)) setShaped += PatternIds.CONCEALED_HAND
            if (has(PatternIds.ALL_SEQUENCES) || has(PatternIds.ALL_TRIPLETS)) setShaped += "all-set patterns"
            if (anyOf(TRIPLET_SET_PATTERNS)) setShaped += "triplet/kong patterns"
            if (anyOf(CHOW_SET_PATTERNS)) setShaped += "sequence patterns"
            if (has(PatternIds.MIXED_LESSER_TERMINALS) || has(PatternIds.PURE_LESSER_TERMINALS)) {
                setShaped += "lesser terminals"
            }
            if (setShaped.isNotEmpty()) {
                return ComboValidation.Invalid(
                    "SEVEN_PAIRS cannot combine with ${setShaped.joinToString(",")}",
                )
            }
        }

        // All-sequences vs all-triplets family.
        if (has(PatternIds.ALL_SEQUENCES) && has(PatternIds.ALL_TRIPLETS)) {
            return ComboValidation.Invalid("ALL_SEQUENCES and ALL_TRIPLETS are mutually exclusive")
        }
        if (has(PatternIds.ALL_SEQUENCES)) {
            val tripletGoals = patterns intersect (TRIPLET_SET_PATTERNS - PatternIds.ALL_SEQUENCES)
            if (tripletGoals.isNotEmpty()) {
                return ComboValidation.Invalid(
                    "ALL_SEQUENCES cannot combine with triplet/kong pattern(s) ${tripletGoals.sorted().joinToString(",")}",
                )
            }
            if (has(PatternIds.MIXED_GREATER_TERMINALS) || has(PatternIds.PURE_GREATER_TERMINALS)) {
                return ComboValidation.Invalid("ALL_SEQUENCES cannot combine with greater terminals (pung-only)")
            }
        }
        if (has(PatternIds.ALL_TRIPLETS)) {
            val chowGoals = patterns intersect CHOW_SET_PATTERNS
            if (chowGoals.isNotEmpty()) {
                return ComboValidation.Invalid(
                    "ALL_TRIPLETS cannot combine with sequence pattern(s) ${chowGoals.sorted().joinToString(",")}",
                )
            }
            if (has(PatternIds.MIXED_LESSER_TERMINALS) || has(PatternIds.PURE_LESSER_TERMINALS)) {
                return ComboValidation.Invalid(
                    "ALL_TRIPLETS cannot combine with lesser terminals (needs a 123/789 chow, else it scores greater)",
                )
            }
        }

        // NO_TERMINALS forbids terminals and honors alike (either clears the fact).
        if (has(PatternIds.NO_TERMINALS)) {
            val conflicts = mutableListOf<String>()
            if (anyOf(setOf(
                    PatternIds.MIXED_LESSER_TERMINALS, PatternIds.PURE_LESSER_TERMINALS,
                    PatternIds.MIXED_GREATER_TERMINALS, PatternIds.PURE_GREATER_TERMINALS,
                ))
            ) conflicts += "terminals patterns"
            if (anyOf(DRAGON_PATTERNS + WIND_PATTERNS) || has(PatternIds.ALL_HONORS) ||
                has(PatternIds.VALUE_HONOR_SETS) || has(PatternIds.MIXED_ONE_SUIT)
            ) conflicts += "honor patterns"
            if (has(PatternIds.NINE_TILE_STRAIGHT)) conflicts += "NINE_TILE_STRAIGHT (123/789 contain terminals)"
            if (conflicts.isNotEmpty()) {
                return ComboValidation.Invalid("NO_TERMINALS cannot combine with ${conflicts.joinToString(",")}")
            }
        }

        // Pure one suit forbids honors and multi-suit skeletons.
        if (has(PatternIds.PURE_ONE_SUIT)) {
            if (anyOf(DRAGON_PATTERNS + WIND_PATTERNS) || has(PatternIds.ALL_HONORS) ||
                has(PatternIds.VALUE_HONOR_SETS)
            ) {
                return ComboValidation.Invalid("PURE_ONE_SUIT cannot combine with honor patterns")
            }
            if (has(PatternIds.THREE_SIMILAR_SEQUENCES)) {
                return ComboValidation.Invalid("PURE_ONE_SUIT cannot combine with THREE_SIMILAR_SEQUENCES (three suits)")
            }
            if (anyOf(setOf(PatternIds.SMALL_THREE_SIMILAR_TRIPLETS, PatternIds.THREE_SIMILAR_TRIPLETS))) {
                return ComboValidation.Invalid("PURE_ONE_SUIT cannot combine with similar-triplet patterns (three suits)")
            }
        }
        if (has(PatternIds.MIXED_ONE_SUIT) && has(PatternIds.THREE_SIMILAR_SEQUENCES)) {
            return ComboValidation.Invalid("MIXED_ONE_SUIT cannot combine with THREE_SIMILAR_SEQUENCES (three suits)")
        }
        if (has(PatternIds.MIXED_ONE_SUIT) &&
            anyOf(setOf(PatternIds.SMALL_THREE_SIMILAR_TRIPLETS, PatternIds.THREE_SIMILAR_TRIPLETS))
        ) {
            return ComboValidation.Invalid("MIXED_ONE_SUIT cannot combine with similar-triplet patterns (three suits)")
        }

        // Three concealed identical chows (each rank held three times)
        // re-decompose as three consecutive concealed triplets scoring
        // higher than THREE_IDENTICAL_SEQUENCES, so Scoring drops 5.1.3;
        // the open-meld construction is unavailable under CONCEALED_HAND.
        if (has(PatternIds.CONCEALED_HAND) && has(PatternIds.THREE_IDENTICAL_SEQUENCES)) {
            return ComboValidation.Invalid(
                "CONCEALED_HAND + THREE_IDENTICAL_SEQUENCES re-decomposes as consecutive concealed triplets",
            )
        }

        // Higher identical-sequence tiers cannot overlap similar/straight
        // skeletons (only TWO_IDENTICAL can, by duplicating one chow).
        if ((has(PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE) || has(PatternIds.THREE_IDENTICAL_SEQUENCES)) &&
            (has(PatternIds.THREE_SIMILAR_SEQUENCES) || has(PatternIds.NINE_TILE_STRAIGHT))
        ) {
            return ComboValidation.Invalid(
                "identical-sequence tier cannot combine with THREE_SIMILAR_SEQUENCES/NINE_TILE_STRAIGHT in four sets",
            )
        }

        // Set-slot budget: mandatory chow skeletons and triplet skeletons
        // must fit in four sets. ALL_SEQUENCES/ALL_TRIPLETS are global type
        // constraints, not extra sets, so they are not counted here.
        val chowSlots = chowSlotRequirement(patterns)
        val tripletSlots = tripletSlotRequirement(goals)
        // Regular practice hands are constructed as self-draws. In a concealed
        // hand every required triplet (including a Value Honor) is concealed.
        if (has(PatternIds.CONCEALED_HAND) &&
            (has(PatternIds.TWO_CONCEALED_TRIPLETS) && tripletSlots > 2 ||
                has(PatternIds.THREE_CONCEALED_TRIPLETS) && tripletSlots > 3)
        ) {
            return ComboValidation.Invalid("The hand would require at least $tripletSlots concealed triplets")
        }
        if (chowSlots + tripletSlots > 4) {
            return ComboValidation.Invalid(
                "pattern skeletons need $chowSlots chow sets and $tripletSlots triplet sets (only 4 sets exist)",
            )
        }

        // Pair-tile category conflicts: at most one pattern may fix the pair's category.
        val pairCategories = mutableSetOf<String>()
        if (has(PatternIds.SMALL_THREE_DRAGONS)) pairCategories += "dragon pair"
        if (has(PatternIds.SMALL_THREE_WINDS) || has(PatternIds.SMALL_FOUR_WINDS)) pairCategories += "wind pair"
        if (has(PatternIds.SMALL_THREE_SIMILAR_TRIPLETS)) pairCategories += "similar-triplet pair"
        if (pairCategories.size > 1) {
            return ComboValidation.Invalid(
                "conflicting pair requirements: ${pairCategories.joinToString(",")}",
            )
        }
        if (honorSlots(goals) == 4 && (has(PatternIds.SMALL_THREE_WINDS) || has(PatternIds.SMALL_THREE_DRAGONS))) {
            return ComboValidation.Invalid("Four honor sets and an honor pair score only All Honors")
        }
        return ComboValidation.Valid
    }

    /** Minimum chow sets the combo's skeletons occupy (overlaps credited). */
    private fun chowSlotRequirement(patterns: Set<String>): Int {
        var slots = 0
        if (PatternIds.FOUR_IDENTICAL_SEQUENCES in patterns) slots = maxOf(slots, 4)
        if (PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE in patterns) slots = maxOf(slots, 4)
        if (PatternIds.THREE_IDENTICAL_SEQUENCES in patterns) slots = maxOf(slots, 3)
        if (PatternIds.THREE_SIMILAR_SEQUENCES in patterns) slots = maxOf(slots, 3)
        if (PatternIds.NINE_TILE_STRAIGHT in patterns) slots = maxOf(slots, 3)
        if (PatternIds.TWO_IDENTICAL_SEQUENCES in patterns) {
            // Two identical chows: standalone 2 sets, but duplicating one
            // chow of a similar/straight skeleton costs one extra set.
            val base = if (PatternIds.THREE_SIMILAR_SEQUENCES in patterns ||
                PatternIds.NINE_TILE_STRAIGHT in patterns
            ) 4 else 2
            slots = maxOf(slots, base)
        }
        if (PatternIds.ALL_SEQUENCES in patterns) slots = maxOf(slots, 4)
        if (PatternIds.MIXED_LESSER_TERMINALS in patterns || PatternIds.PURE_LESSER_TERMINALS in patterns) {
            slots = maxOf(slots, 1)
        }
        return slots
    }

    /** Minimum triplet-type sets (kongs count as triplet sets here). */
    private fun tripletSlotRequirement(goals: PracticeGoals): Int {
        val patterns = goals.patterns
        var suited = 0
        if (PatternIds.THREE_SIMILAR_TRIPLETS in patterns) suited = maxOf(suited, 3)
        if (PatternIds.THREE_CONSECUTIVE_TRIPLETS in patterns) suited = maxOf(suited, 3)
        if (PatternIds.FOUR_CONSECUTIVE_TRIPLETS in patterns) suited = maxOf(suited, 4)
        if (PatternIds.SMALL_THREE_SIMILAR_TRIPLETS in patterns) suited = maxOf(suited, 2)
        // A kong or concealed triplet can itself be one of the required honor sets.
        var total = suited + honorSlots(goals)
        if (PatternIds.ONE_KONG in patterns) total = maxOf(total, 1)
        if (PatternIds.TWO_CONCEALED_TRIPLETS in patterns || PatternIds.TWO_KONGS in patterns) total = maxOf(total, 2)
        if (PatternIds.THREE_CONCEALED_TRIPLETS in patterns || PatternIds.THREE_KONGS in patterns) total = maxOf(total, 3)
        if (PatternIds.FOUR_CONCEALED_TRIPLETS in patterns || PatternIds.ALL_TRIPLETS in patterns) total = maxOf(total, 4)
        if (PatternIds.MIXED_GREATER_TERMINALS in patterns || PatternIds.PURE_GREATER_TERMINALS in patterns) {
            total = maxOf(total, 4)
        }
        return total
    }

    /** All required dragons and at most one required wind can also earn Value Honor. */
    private fun honorSlots(goals: PracticeGoals): Int {
        val patterns = goals.patterns
        if (PatternIds.ALL_HONORS in patterns) return 4
        var dragons = 0
        if (PatternIds.BIG_THREE_DRAGONS in patterns) dragons = 3
        if (PatternIds.SMALL_THREE_DRAGONS in patterns) dragons = maxOf(dragons, 2)
        var winds = 0
        if (PatternIds.BIG_FOUR_WINDS in patterns) winds = 4
        if (PatternIds.SMALL_FOUR_WINDS in patterns) winds = maxOf(winds, 3)
        if (PatternIds.BIG_THREE_WINDS in patterns) winds = maxOf(winds, 3)
        if (PatternIds.SMALL_THREE_WINDS in patterns) winds = maxOf(winds, 2)
        val overlap = dragons + minOf(1, winds)
        return dragons + winds + (goals.minimumValueHonors - overlap).coerceAtLeast(0)
    }
}

sealed interface ComboValidation {
    data object Valid : ComboValidation
    data class Invalid(val reason: String) : ComboValidation
}
