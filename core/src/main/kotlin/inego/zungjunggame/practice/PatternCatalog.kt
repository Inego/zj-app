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

    /**
     * Base points per pattern, mirroring `ScoringDetail` (the value served
     * for [VALUE_HONOR_SETS] is per set). Display data for pickers; scoring
     * itself always comes from the scoring engine.
     */
    val BASE_POINTS: Map<String, Int> = mapOf(
        PatternIds.ALL_SEQUENCES to 5,
        PatternIds.CONCEALED_HAND to 5,
        PatternIds.NO_TERMINALS to 5,
        PatternIds.MIXED_ONE_SUIT to 40,
        PatternIds.PURE_ONE_SUIT to 80,
        PatternIds.NINE_GATES to 480,
        PatternIds.VALUE_HONOR_SETS to 10,
        PatternIds.SMALL_THREE_DRAGONS to 40,
        PatternIds.BIG_THREE_DRAGONS to 130,
        PatternIds.SMALL_THREE_WINDS to 30,
        PatternIds.BIG_THREE_WINDS to 120,
        PatternIds.SMALL_FOUR_WINDS to 320,
        PatternIds.BIG_FOUR_WINDS to 400,
        PatternIds.ALL_HONORS to 320,
        PatternIds.ALL_TRIPLETS to 30,
        PatternIds.TWO_CONCEALED_TRIPLETS to 5,
        PatternIds.THREE_CONCEALED_TRIPLETS to 30,
        PatternIds.FOUR_CONCEALED_TRIPLETS to 125,
        PatternIds.ONE_KONG to 5,
        PatternIds.TWO_KONGS to 20,
        PatternIds.THREE_KONGS to 120,
        PatternIds.FOUR_KONGS to 480,
        PatternIds.TWO_IDENTICAL_SEQUENCES to 10,
        PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE to 60,
        PatternIds.THREE_IDENTICAL_SEQUENCES to 120,
        PatternIds.FOUR_IDENTICAL_SEQUENCES to 480,
        PatternIds.THREE_SIMILAR_SEQUENCES to 35,
        PatternIds.SMALL_THREE_SIMILAR_TRIPLETS to 30,
        PatternIds.THREE_SIMILAR_TRIPLETS to 120,
        PatternIds.NINE_TILE_STRAIGHT to 40,
        PatternIds.THREE_CONSECUTIVE_TRIPLETS to 100,
        PatternIds.FOUR_CONSECUTIVE_TRIPLETS to 200,
        PatternIds.MIXED_LESSER_TERMINALS to 40,
        PatternIds.PURE_LESSER_TERMINALS to 50,
        PatternIds.MIXED_GREATER_TERMINALS to 100,
        PatternIds.PURE_GREATER_TERMINALS to 400,
        PatternIds.THIRTEEN_TERMINALS to 160,
        PatternIds.SEVEN_PAIRS to 30,
    )

    /** Patterns at/above the listed-limit threshold: when present they are
     *  the only scoring component (ScoringDetail ScoreBuildState), so they
     *  cannot be combined with any other goal. */
    val LISTED_LIMIT: Set<String> = setOf(
        PatternIds.NINE_GATES,
        PatternIds.BIG_FOUR_WINDS,
        PatternIds.ALL_HONORS,
        PatternIds.FOUR_CONCEALED_TRIPLETS,
        PatternIds.FOUR_KONGS,
        PatternIds.FOUR_IDENTICAL_SEQUENCES,
        PatternIds.PURE_GREATER_TERMINALS,
        PatternIds.THIRTEEN_TERMINALS,
    )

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

    fun validateCombo(patterns: Set<String>): ComboValidation {
        if (patterns.isEmpty()) return ComboValidation.Invalid("empty pattern set")
        val unsupported = patterns - SUPPORTED
        if (unsupported.isNotEmpty()) {
            return ComboValidation.Invalid("unsupported pattern(s): ${unsupported.sorted().joinToString(",")}")
        }
        if (patterns.size > 1) {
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

        // A concealed hand keeps every triplet concealed, so a concealed-
        // triplet tier below four contradicts ALL_TRIPLETS.
        if (has(PatternIds.CONCEALED_HAND) && has(PatternIds.ALL_TRIPLETS) &&
            (has(PatternIds.TWO_CONCEALED_TRIPLETS) || has(PatternIds.THREE_CONCEALED_TRIPLETS))
        ) {
            return ComboValidation.Invalid(
                "CONCEALED_HAND + ALL_TRIPLETS implies FOUR_CONCEALED_TRIPLETS, contradicting the requested tier",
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
        val tripletSlots = tripletSlotRequirement(patterns)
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
        return slots
    }

    /** Minimum triplet-type sets (kongs count as triplet sets here). */
    private fun tripletSlotRequirement(patterns: Set<String>): Int {
        var suited = 0
        if (PatternIds.THREE_SIMILAR_TRIPLETS in patterns) suited = maxOf(suited, 3)
        if (PatternIds.THREE_CONSECUTIVE_TRIPLETS in patterns) suited = maxOf(suited, 3)
        if (PatternIds.FOUR_CONSECUTIVE_TRIPLETS in patterns) suited = maxOf(suited, 4)
        if (PatternIds.SMALL_THREE_SIMILAR_TRIPLETS in patterns) suited = maxOf(suited, 2)
        if (PatternIds.TWO_CONCEALED_TRIPLETS in patterns) suited = maxOf(suited, 2)
        if (PatternIds.THREE_CONCEALED_TRIPLETS in patterns) suited = maxOf(suited, 3)
        if (PatternIds.FOUR_CONCEALED_TRIPLETS in patterns) suited = maxOf(suited, 4)
        if (PatternIds.MIXED_GREATER_TERMINALS in patterns || PatternIds.PURE_GREATER_TERMINALS in patterns) {
            suited = maxOf(suited, 4)
        }
        if (PatternIds.ALL_HONORS in patterns) suited = maxOf(suited, 0) // counted as honor slots below
        var dragons = 0
        if (PatternIds.BIG_THREE_DRAGONS in patterns) dragons = 3
        if (PatternIds.SMALL_THREE_DRAGONS in patterns) dragons = maxOf(dragons, 2)
        var winds = 0
        if (PatternIds.BIG_FOUR_WINDS in patterns) winds = 4
        if (PatternIds.SMALL_FOUR_WINDS in patterns) winds = maxOf(winds, 3)
        if (PatternIds.BIG_THREE_WINDS in patterns) winds = maxOf(winds, 3)
        if (PatternIds.SMALL_THREE_WINDS in patterns) winds = maxOf(winds, 2)
        var honors = 0
        if (PatternIds.ALL_HONORS in patterns) honors = 4
        var total = suited + dragons + winds + honors
        if (PatternIds.ALL_TRIPLETS in patterns) total = maxOf(total, 4)
        return total
    }
}

sealed interface ComboValidation {
    data object Valid : ComboValidation
    data class Invalid(val reason: String) : ComboValidation
}
