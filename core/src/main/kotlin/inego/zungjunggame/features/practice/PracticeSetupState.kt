package inego.zungjunggame.features.practice

import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.practice.PatternCatalog
import inego.zungjunggame.practice.PracticeDifficulty
import inego.zungjunggame.practice.PracticeGoals
import inego.zungjunggame.ui.RouteStateCodec

/** The four difficulty bands the setup card offers, by live tiles remaining. */
enum class PracticeDifficultyChoice(val difficulty: PracticeDifficulty) {
    Easy(PracticeDifficulty.EASY),
    Medium(PracticeDifficulty.MEDIUM),
    Hard(PracticeDifficulty.HARD),
    Expert(PracticeDifficulty.EXPERT),
    ;

    fun label(withRange: Boolean): String {
        val text = L10n.get("practice.difficulty.${name.lowercase()}")
        val range = difficulty.liveRange
        return if (withRange) "$text · ${range.first}–${range.last}" else text
    }

    companion object {
        fun fromId(id: String?): PracticeDifficultyChoice =
            entries.firstOrNull { it.name == id } ?: Medium
    }
}

/**
 * The Pattern Practice setup card's own state: the combo being picked, the
 * difficulty band, whether opponents play at fast speed, and how far down
 * the catalog the player had scrolled. One state because they are one
 * card's state. Opponents are always guided-with-fallback, so there is no
 * mode to remember.
 *
 * Text form: `v4:<patternId,patternId|'-'>:<difficulty>:<scroll>:<fastBots>:<minimumValueHonors>[:blockedKey]`.
 * Drafts through v3 required one set when Value Honor was selected.
 * Earlier `v2:` (with a mode segment) and `v1:` (mode, no fastBots) decode
 * with the mode dropped.
 */
data class PracticeSetupState(
    val goals: PracticeGoals = PracticeGoals(),
    val difficulty: PracticeDifficultyChoice = PracticeDifficultyChoice.Medium,
    val scroll: Float = 0f,
    val fastBots: Boolean = false,
    val blocked: String? = null,
)

/** Text codec for [PracticeSetupState], stored as the practice setup route's UI state. */
object PracticeSetupCodec : RouteStateCodec<PracticeSetupState> {
    override val type = "practiceSetup"

    override fun encode(value: PracticeSetupState): String {
        val patterns = value.goals.patterns.takeIf { it.isNotEmpty() }?.joinToString(",") ?: "-"
        val feedback = value.blocked?.let { ":$it" }.orEmpty()
        return "v4:$patterns:${value.difficulty.name}:${value.scroll}:${value.fastBots}:${value.goals.minimumValueHonors}$feedback"
    }

    override fun decode(text: String): PracticeSetupState? {
        // v3: patterns:difficulty:scroll:fastBots
        // v2: patterns:difficulty:mode:scroll:fastBots (mode dropped)
        // v1: patterns:difficulty:mode:scroll (mode dropped, fastBots=false)
        val version = text.substringBefore(':')
        val parts = text.substringAfter(':').split(':')
        when (version) {
            "v4" -> if (parts.size !in 5..6) return null
            "v3" -> if (parts.size !in 4..5) return null
            "v2" -> if (parts.size != 5) return null
            "v1" -> if (parts.size != 4) return null
            else -> return null
        }
        val patterns = parts[0].split(",").filterTo(linkedSetOf()) { it in PatternCatalog.SUPPORTED }
        val goals = if (version == "v4") {
            val minimum = parts[4].toIntOrNull() ?: return null
            if (minimum !in 0..4 || (minimum > 0) != (PatternIds.VALUE_HONOR_SETS in patterns)) return null
            PracticeGoals(patterns, minimum)
        } else PracticeGoals(patterns)
        val scrollIndex = if (version == "v1" || version == "v2") 3 else 2
        val scroll = parts[scrollIndex].toFloatOrNull() ?: return null
        if (!scroll.isFinite() || scroll < 0f) return null
        val fastBots = if (version == "v1") false else parts[scrollIndex + 1].toBooleanStrictOrNull() ?: return null
        return PracticeSetupState(
            goals = goals,
            difficulty = PracticeDifficultyChoice.fromId(parts[1]),
            scroll = scroll,
            fastBots = fastBots,
            blocked = when (version) {
                "v4" -> parts.getOrNull(5)
                "v3" -> parts.getOrNull(4)
                else -> null
            },
        )
    }
}
