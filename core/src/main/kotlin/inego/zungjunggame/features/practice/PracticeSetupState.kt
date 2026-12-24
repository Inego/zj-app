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

/** The top info row and the end-of-hand checklist describe the same minimum. */
internal fun PracticeGoals.targetName(id: String, short: Boolean = false): String = when {
    id == PatternIds.VALUE_HONOR_SETS -> L10n.format(id, minimumValueHonors) + if (minimumValueHonors < 4) "+" else ""
    short -> L10n.getOrNull("$id.short") ?: L10n.get(id)
    else -> L10n.get(id)
}

/**
 * The Pattern Practice setup card's own state: the combo being picked, the
 * difficulty band, whether opponents play at fast speed, whether patternless
 * (chicken) hands are allowed, and how far down the catalog the player had
 * scrolled. One state because they are one card's state. Opponents are always
 * guided-with-fallback, so there is no mode to remember.
 *
 * Text form: `v5:<patternId,patternId|'-'>:<difficulty>:<scroll>:<fastBots>:<minimumValueHonors>:<allowChickenHands>[:blockedKey]`.
 * Earlier `v4:` (no allowChickenHands, defaults false), `v3:` (required one
 * set when Value Honor was selected), `v2:` (with a mode segment), and `v1:`
 * (mode, no fastBots) decode with the missing fields defaulted.
 */
data class PracticeSetupState(
    val goals: PracticeGoals = PracticeGoals(),
    val difficulty: PracticeDifficultyChoice = PracticeDifficultyChoice.Medium,
    val scroll: Float = 0f,
    val fastBots: Boolean = false,
    val allowChickenHands: Boolean = false,
    val blocked: String? = null,
)

/** Text codec for [PracticeSetupState], stored as the practice setup route's UI state. */
object PracticeSetupCodec : RouteStateCodec<PracticeSetupState> {
    override val type = "practiceSetup"

    override fun encode(value: PracticeSetupState): String {
        val patterns = value.goals.patterns.takeIf { it.isNotEmpty() }?.joinToString(",") ?: "-"
        val feedback = value.blocked?.let { ":$it" }.orEmpty()
        return "v5:$patterns:${value.difficulty.name}:${value.scroll}:${value.fastBots}:${value.goals.minimumValueHonors}:${value.allowChickenHands}$feedback"
    }

    override fun decode(text: String): PracticeSetupState? {
        // v5: patterns:difficulty:scroll:fastBots:minimumValueHonors:allowChickenHands[:blocked]
        // v4: patterns:difficulty:scroll:fastBots:minimumValueHonors[:blocked]
        // v3: patterns:difficulty:scroll:fastBots[:blocked]
        // v2: patterns:difficulty:mode:scroll:fastBots (mode dropped)
        // v1: patterns:difficulty:mode:scroll (mode dropped, fastBots=false)
        val version = text.substringBefore(':')
        val parts = text.substringAfter(':').split(':')
        when (version) {
            "v5" -> if (parts.size !in 6..7) return null
            "v4" -> if (parts.size !in 5..6) return null
            "v3" -> if (parts.size !in 4..5) return null
            "v2" -> if (parts.size != 5) return null
            "v1" -> if (parts.size != 4) return null
            else -> return null
        }
        val patterns = parts[0].split(",").filterTo(linkedSetOf()) { it in PatternCatalog.SUPPORTED }
        val goals = if (version == "v4" || version == "v5") {
            val minimum = parts[4].toIntOrNull() ?: return null
            if (minimum !in 0..4 || (minimum > 0) != (PatternIds.VALUE_HONOR_SETS in patterns)) return null
            PracticeGoals(patterns, minimum)
        } else PracticeGoals(patterns)
        val scrollIndex = if (version == "v1" || version == "v2") 3 else 2
        val scroll = parts[scrollIndex].toFloatOrNull() ?: return null
        if (!scroll.isFinite() || scroll < 0f) return null
        val fastBots = if (version == "v1") false else parts[scrollIndex + 1].toBooleanStrictOrNull() ?: return null
        val allowChickenHands = if (version == "v5") {
            parts[5].toBooleanStrictOrNull() ?: return null
        } else {
            false
        }
        return PracticeSetupState(
            goals = goals,
            difficulty = PracticeDifficultyChoice.fromId(parts[1]),
            scroll = scroll,
            fastBots = fastBots,
            allowChickenHands = allowChickenHands,
            blocked = when (version) {
                "v5" -> parts.getOrNull(6)
                "v4" -> parts.getOrNull(5)
                "v3" -> parts.getOrNull(4)
                else -> null
            },
        )
    }
}
