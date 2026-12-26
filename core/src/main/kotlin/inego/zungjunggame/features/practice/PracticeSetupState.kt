package inego.zungjunggame.features.practice

import inego.zungjunggame.engine.PatternIds as P
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.practice.PatternCatalog
import inego.zungjunggame.practice.PracticeDifficulty
import inego.zungjunggame.practice.PracticeGoals
import inego.zungjunggame.render.ui.HandsTableText
import inego.zungjunggame.ui.RouteStateCodec

/** The four difficulty bands the setup card offers, by live tiles remaining. */
enum class PracticeDifficultyChoice(val difficulty: PracticeDifficulty) {
    Easy(PracticeDifficulty.EASY),
    Medium(PracticeDifficulty.MEDIUM),
    Hard(PracticeDifficulty.HARD),
    Expert(PracticeDifficulty.EXPERT),
    ;

    fun label(): String = L10n.get("practice.difficulty.${name.lowercase()}")

    companion object {
        fun fromId(id: String?): PracticeDifficultyChoice =
            entries.firstOrNull { it.name == id } ?: Medium
    }
}

internal fun PracticeGoals.targetName(id: String, short: Boolean = false): String =
    if (short) HandsTableText.shortPatternName(id, minimumValueHonors)
    else HandsTableText.patternName(id, minimumValueHonors)

data class ComboList(val name: String, val combos: List<PracticeGoals>)

enum class PracticePage { Home, View, Edit, Pick, Rename }

private val bigHands = listOf(
    setOf(P.ALL_SEQUENCES, P.THREE_SIMILAR_SEQUENCES),
    setOf(P.MIXED_ONE_SUIT, P.VALUE_HONOR_SETS),
    setOf(P.ALL_SEQUENCES, P.NINE_TILE_STRAIGHT),
    setOf(P.MIXED_ONE_SUIT),
    setOf(P.ALL_SEQUENCES, P.NO_TERMINALS, P.THREE_SIMILAR_SEQUENCES),
    setOf(P.ALL_SEQUENCES, P.CONCEALED_HAND, P.THREE_SIMILAR_SEQUENCES),
).map { PracticeGoals(it) }

// The 5–15 point finishes in the top 50 by total points at https://www.zungjung.org/selfplay/
private val smallHands = listOf(
    setOf(P.VALUE_HONOR_SETS),
    setOf(P.ALL_SEQUENCES, P.CONCEALED_HAND),
    setOf(P.ALL_SEQUENCES),
    setOf(P.ALL_SEQUENCES, P.TWO_IDENTICAL_SEQUENCES),
    setOf(P.ALL_SEQUENCES, P.NO_TERMINALS),
    setOf(P.ALL_SEQUENCES, P.CONCEALED_HAND, P.NO_TERMINALS),
    setOf(P.VALUE_HONOR_SETS, P.ONE_KONG),
    setOf(P.CONCEALED_HAND),
    setOf(P.NO_TERMINALS),
    setOf(P.TWO_IDENTICAL_SEQUENCES),
    setOf(P.CONCEALED_HAND, P.NO_TERMINALS),
    setOf(P.CONCEALED_HAND, P.VALUE_HONOR_SETS),
    setOf(P.ONE_KONG),
    setOf(P.NO_TERMINALS, P.TWO_IDENTICAL_SEQUENCES),
    setOf(P.CONCEALED_HAND, P.TWO_CONCEALED_TRIPLETS),
).map { PracticeGoals(it) }

// Negative IDs persist alongside nonnegative custom list indices.
internal enum class PracticePreset(val id: Int, val key: String, val combos: List<PracticeGoals>) {
    BigHands(-1, "bigHands", bigHands),
    SmallHands(-2, "smallHands", smallHands);

    companion object {
        val defaultPreset = BigHands
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: defaultPreset
    }
}

data class PracticeSetupState(
    val goals: PracticeGoals = PracticeGoals(),
    val difficulty: PracticeDifficultyChoice = PracticeDifficultyChoice.Medium,
    val scroll: Float = 0f,
    val fastBots: Boolean = false,
    val allowChickenHands: Boolean = false,
    val blocked: String? = null,
    val mixed: Boolean = false,
    val lists: List<ComboList> = emptyList(),
    val selected: Int = PracticePreset.defaultPreset.id,
    val page: PracticePage = PracticePage.Home,
    val editing: Int = -1,
    val working: ComboList = ComboList("", emptyList()),
    val row: Int = -1,
    val pick: PracticeGoals = PracticeGoals(),
    val nameDraft: String = "",
) {
    internal val viewedPreset get() = PracticePreset.fromId(editing)
    private val selectedPreset get() = if (selected in lists.indices) null else PracticePreset.fromId(selected)
    internal val selectedId get() = selectedPreset?.id ?: selected
    val targets get() = if (mixed) selectedPreset?.combos ?: lists[selected].combos else listOf(goals)
    val picker get() = page == PracticePage.Pick
    val active get() = if (page == PracticePage.Pick) pick else goals

    fun go(to: PracticePage) = copy(page = to, scroll = 0f, blocked = null)
    internal fun leaveList() = go(PracticePage.Home).copy(working = ComboList("", emptyList()), editing = -1)

    internal fun applyRename(text: String): PracticeSetupState? {
        val name = text.trim().ifEmpty { return null }
        return go(PracticePage.Edit).copy(working = working.copy(name = name), nameDraft = name)
    }

    fun back() = when (page) {
        PracticePage.Home -> null
        PracticePage.Rename, PracticePage.Pick -> go(PracticePage.Edit)
        PracticePage.View, PracticePage.Edit -> leaveList()
    }
}

/** Text codec for [PracticeSetupState], stored as the practice setup route's UI state. */
object PracticeSetupCodec : RouteStateCodec<PracticeSetupState> {
    override val type = "practiceSetup"

    override fun encode(value: PracticeSetupState): String {
        val patterns = value.goals.patterns.takeIf { it.isNotEmpty() }?.joinToString(",") ?: "-"
        val feedback = value.blocked?.let { ":$it" }.orEmpty()
        val base = "v5:$patterns:${value.difficulty.name}:${value.scroll}:${value.fastBots}:${value.goals.minimumValueHonors}:${value.allowChickenHands}$feedback"
        return with(value) {
            listOf("v6", base, mixed, selected, page, editing, pack(working), row,
                packGoals(pick), escape(nameDraft), lists.joinToString(";") { pack(it) }).joinToString("|")
        }
    }

    private fun escape(name: String) = name.map { it.code }.joinToString(".")
    private fun unescape(text: String) = if (text.isEmpty()) "" else text.split('.').map { it.toInt().toChar() }.joinToString("")
    private fun packGoals(g: PracticeGoals) = g.minimumValueHonors.toString() + "," + g.patterns.joinToString(",")
    private fun unpackGoals(text: String): PracticeGoals {
        val ids = text.substringAfter(',').split(',').filter { it.isNotEmpty() }.toSet()
        require(PatternCatalog.SUPPORTED.containsAll(ids))
        return PracticeGoals(ids, text.substringBefore(',').toInt())
    }
    private fun pack(list: ComboList) = (listOf(escape(list.name)) + list.combos.map(::packGoals)).joinToString("/")
    private fun unpack(text: String) = text.split('/').let { ComboList(unescape(it.first()), it.drop(1).map(::unpackGoals)) }

    override fun decode(text: String): PracticeSetupState? {
        if (text.startsWith("v6|")) return runCatching {
            val f = text.split('|')
            require(f.size == 11 && f[1].startsWith("v5:"))
            val lists = if (f[10].isEmpty()) emptyList() else f[10].split(';').map(::unpack)
            require(lists.all { it.combos.isNotEmpty() })
            decode(f[1])?.copy(mixed = f[2].toBooleanStrict(), selected = f[3].toInt(),
                page = if (f[4] == "AddTo") PracticePage.Home else PracticePage.valueOf(f[4]),
                editing = f[5].toInt(), working = unpack(f[6]),
                row = f[7].toInt(), pick = unpackGoals(f[8]), nameDraft = unescape(f[9]), lists = lists)
        }.getOrNull()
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
            if (minimum !in 0..4 || (minimum > 0) != (P.VALUE_HONOR_SETS in patterns)) return null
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
