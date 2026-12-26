package inego.zungjunggame.engine

/**
 * Opponent strength for the bot seats of a local game.
 *
 * [STANDARD] is the canonical origin, fixed at 1200 Elo and never re-anchored:
 * every other level's rating is relative to it, measured with `:core:engineBattle`
 * (2v2, four rounds, Patternless Hand enabled).
 *
 * [id] is the persisted spelling: a stored preference or save names the level by
 * this string, so an enum constant may be renamed without losing the value.
 */
sealed class BotLevel(
    /** Stable codec id, not the enum name. */
    val id: String,
    /**
     * The rating this level shows beside its name, on the project scale anchored
     * at [STANDARD] = 1200, or null when the level names none. A bundled model's
     * strength lives in its catalog entry instead, so that a model without a
     * measured rating can still be offered — by name alone.
     */
    val rating: Int?,
    /**
     * The rating this level shows when Patternless Hand is disabled,
     * on the same project scale (anchored at [STANDARD] = 1123 with Patternless Hand disabled,
     * where `V3-XL Gen 210` is 1425 in both modes).
     */
    val noChickenRating: Int? = rating,
) {
    /** The rating to display for the given [allowChickenHands] rule. */
    fun rating(allowChickenHands: Boolean): Int? =
        if (allowChickenHands) rating else noChickenRating

    /**
     * Weakest beginner policy (~651 Elo chicken / ~599 no-chicken): one-pair tunnel
     * vision, honour/terminal hoarding, and shiny-button calling. Never passes a legal Hu.
     */
    data object NOVICE : BotLevel("novice", 651, 599)

    /**
     * Beginner policy (~991 Elo chicken / ~901 no-chicken): myopic greedy
     * meld reading with eager calling. Never passes a legal Hu.
     */
    data object BEGINNER : BotLevel("beginner", 991, 901)

    /**
     * Intermediate policy (~1116 Elo chicken / ~1088 no-chicken): exact shanten and
     * disciplined calling with basic suit leaning, without ukeire counting or
     * ZJ honour/pattern valuation.
     */
    data object INTERMEDIATE : BotLevel("intermediate", 1116, 1088)

    /** The full default policy: the canonical 1200-Elo origin (1123 no-chicken). */
    data object STANDARD : BotLevel("standard", 1200, 1123)

    data object ADVANCED : BotLevel("advanced", 1260, 1237)

    /**
     * Strongest heuristic policy: the Ev expected-value engine ([inego.zungjunggame.engines.EvEngine])
     * in its linear, match-unaware form (~1335 Elo chicken / ~1328 no-chicken).
     * Deterministic, with no RNG.
     */
    data object STRONG : BotLevel("strong", 1335, 1328)

    /** A bundled policy; its rating is the catalog entry's, not this level's. */
    data class Neural(val model: LocalModelId) : BotLevel(model.selectionId, null)

    companion object {
        /** What an install that never chose a level plays, and what an unknown id falls back to. */
        val DEFAULT: BotLevel = BEGINNER

        /** The level [id] names, or [DEFAULT] when this build does not know it. */
        fun fromId(id: String?): BotLevel = when (id) {
            NOVICE.id -> NOVICE
            BEGINNER.id -> BEGINNER
            INTERMEDIATE.id -> INTERMEDIATE
            STANDARD.id -> STANDARD
            ADVANCED.id -> ADVANCED
            STRONG.id -> STRONG
            else -> LocalModelId.decode(id)?.let(::Neural) ?: DEFAULT
        }
    }
}

/**
 * Hint assistance mode for a local game.
 *
 * [id] is the persisted spelling: a stored preference or save names the mode by
 * this string, so an enum constant may be renamed without losing the value.
 */
sealed class HintMode(
    /** Stable codec id, not the enum name. */
    val id: String,
) {
    /** Hints disabled: no HINT button, H key is inert. */
    data object NONE : HintMode("none")

    data object NOVICE : HintMode("novice")

    data object BEGINNER : HintMode("beginner")

    data object INTERMEDIATE : HintMode("intermediate")

    /** Standard bot advice (`DefaultEngine.rank` + desktop UCB flat MC). */
    data object STANDARD_BOT : HintMode("standard")

    data object ADVANCED : HintMode(BotLevel.ADVANCED.id)

    /**
     * Strong bot advice: the linear, match-unaware Ev policy
     * ([inego.zungjunggame.engines.EvEngine]) ranks the choices. Deterministic;
     * no MC refinement.
     */
    data object STRONG : HintMode("strong")

    /**
     * Omniscient "God guidance" search: perfect-information SP-MCTS + pattern
     * seekers against the table's deterministic bots, continuously improving
     * per-option best scores and pattern breakdowns at 1 Hz.
     */
    data object OMNISCIENT : HintMode("omniscient")

    data class Neural(val model: LocalModelId) : HintMode(model.selectionId)

    companion object {
        /**
         * What an install that never chose a hint mode plays, and what an unknown id
         * falls back to: the current bundled NN policy. Its persisted id stays
         * [LocalModelId.BUNDLED], so the default follows future model upgrades.
         */
        val DEFAULT: HintMode = Neural(LocalModelId.BUNDLED)

        /** The mode [id] names, or [DEFAULT] when this build does not know it. */
        fun fromId(id: String?): HintMode = when (id) {
            NONE.id -> NONE
            NOVICE.id -> NOVICE
            BEGINNER.id -> BEGINNER
            INTERMEDIATE.id -> INTERMEDIATE
            STANDARD_BOT.id -> STANDARD_BOT
            ADVANCED.id -> ADVANCED
            STRONG.id -> STRONG
            OMNISCIENT.id -> OMNISCIENT
            else -> LocalModelId.decode(id)?.let(::Neural) ?: DEFAULT
        }
    }
}

/**
 * Everything New Game setup decides for one local game.
 *
 * [rules] is the Zung Jung game configuration. [botLevel], [hintMode], and
 * [fastBots] are properties of the local table, not of the rules, so they stay
 * out of [GameConfig]: that type is also the online hub's matchmaking draft,
 * where local bot/hint settings would be meaningless.
 */
data class LocalGameConfig(
    val rules: GameConfig = DEFAULT_RULES,
    val botLevel: BotLevel = BotLevel.DEFAULT,
    val hintMode: HintMode = HintMode.DEFAULT,
    val fastBots: Boolean = false,
) {
    companion object {
        /** Default rules for a new install's local New Game setup: 4 rounds (16 hands), patternless hands allowed. */
        val DEFAULT_RULES: GameConfig = GameConfig(
            rounds = GameConfig.DEFAULT_ROUNDS,
            allowChickenHands = true,
        )
    }
}

/**
 * The bundled models this config's bot and hint choices need, without
 * duplicates. A non-neural choice contributes nothing.
 */
val LocalGameConfig.neuralModels: List<LocalModelId>
    get() = buildList {
        (botLevel as? BotLevel.Neural)?.let { add(it.model) }
        (hintMode as? HintMode.Neural)?.let { add(it.model) }
    }.distinct()
