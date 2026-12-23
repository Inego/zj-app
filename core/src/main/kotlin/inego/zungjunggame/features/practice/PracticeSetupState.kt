package inego.zungjunggame.features.practice

import inego.zungjunggame.practice.PatternCatalog
import inego.zungjunggame.practice.PracticeDifficulty
import inego.zungjunggame.ui.RouteStateCodec

/** The four difficulty bands the setup card offers, by live tiles remaining. */
enum class PracticeDifficultyChoice(val difficulty: PracticeDifficulty) {
    Easy(PracticeDifficulty.EASY),
    Medium(PracticeDifficulty.MEDIUM),
    Hard(PracticeDifficulty.HARD),
    Expert(PracticeDifficulty.EXPERT),
    ;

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
 * Text form: `v3:<patternId,patternId|'-'>:<difficulty>:<scroll>:<fastBots>`.
 * Earlier `v2:` (with a mode segment) and `v1:` (mode, no fastBots) decode
 * with the mode dropped.
 */
data class PracticeSetupState(
    val patterns: List<String> = emptyList(),
    val difficulty: PracticeDifficultyChoice = PracticeDifficultyChoice.Medium,
    val scroll: Float = 0f,
    val fastBots: Boolean = false,
)

/** Text codec for [PracticeSetupState], stored as the practice setup route's UI state. */
object PracticeSetupCodec : RouteStateCodec<PracticeSetupState> {
    override val type = "practiceSetup"

    override fun encode(value: PracticeSetupState): String {
        val patterns = value.patterns.takeIf { it.isNotEmpty() }?.joinToString(",") ?: "-"
        return "v3:$patterns:${value.difficulty.name}:${value.scroll}:${value.fastBots}"
    }

    override fun decode(text: String): PracticeSetupState? {
        // v3: patterns:difficulty:scroll:fastBots
        // v2: patterns:difficulty:mode:scroll:fastBots (mode dropped)
        // v1: patterns:difficulty:mode:scroll (mode dropped, fastBots=false)
        val parts = when {
            text.startsWith("v3:") -> text.removePrefix("v3:").split(":").also {
                if (it.size != 4) return null
            }
            text.startsWith("v2:") -> text.removePrefix("v2:").split(":").also {
                if (it.size != 5) return null
            }
            text.startsWith("v1:") -> text.removePrefix("v1:").split(":").also {
                if (it.size != 4) return null
            }
            else -> return null
        }
        val patterns = if (parts[0] == "-") {
            emptyList()
        } else {
            parts[0].split(",").filter { it in PatternCatalog.SUPPORTED }
        }
        val scrollIndex = if (text.startsWith("v3:")) 2 else 3
        val scroll = parts[scrollIndex].toFloatOrNull() ?: return null
        if (!scroll.isFinite() || scroll < 0f) return null
        val fastBots = when {
            text.startsWith("v3:") -> parts[3].toBooleanStrictOrNull() ?: return null
            text.startsWith("v2:") -> parts[4].toBooleanStrictOrNull() ?: return null
            else -> false
        }
        return PracticeSetupState(
            patterns = patterns,
            difficulty = PracticeDifficultyChoice.fromId(parts[1]),
            scroll = scroll,
            fastBots = fastBots,
        )
    }
}
