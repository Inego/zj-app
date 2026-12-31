package inego.zungjunggame.tutorial

import inego.zungjunggame.tutorial.samples.ClaimScenarios
import inego.zungjunggame.tutorial.samples.HandsScenarios
import inego.zungjunggame.tutorial.samples.KongScenarios
import inego.zungjunggame.tutorial.samples.MoveOrderScenarios
import inego.zungjunggame.tutorial.samples.OrientationScenarios
import inego.zungjunggame.tutorial.slide.CopyBand
import inego.zungjunggame.tutorial.slide.SlideScene

/**
 * Ordered FTUE campaign spine + linear nav tree.
 *
 * Chapters: tiles / wall (`OrientationScenarios`), move order
 * (`MoveOrderScenarios`), claiming (`ClaimScenarios`), kongs
 * (`KongScenarios`), then hands and scoring (`HandsScenarios`).
 */
object TutorialCatalog {

    data class Chapter(
        val id: String,
        val titleKey: String,
    )

    /** Chapter headers in display order. */
    val chapters: List<Chapter> = listOf(
        Chapter(LessonDef.CHAPTER_ORIENT, "tutorial.chapter.orient"),
        Chapter(LessonDef.CHAPTER_MOVES, "tutorial.chapter.moves"),
        Chapter(LessonDef.CHAPTER_CLAIMS, "tutorial.chapter.claims"),
        Chapter(LessonDef.CHAPTER_KONGS, "tutorial.chapter.kongs"),
        Chapter(LessonDef.CHAPTER_HANDS, "tutorial.chapter.hands"),
    )

    private class BuiltCampaign(
        val lessons: List<LessonDef>,
        val boardScenes: List<SlideScene>,
    )

    private val built: BuiltCampaign = buildCampaign()

    /** Full campaign in play order. */
    val campaign: List<LessonDef> = built.lessons

    /**
     * Copy band shared by every board-overlay coach in the campaign, or null
     * when no lesson draws the live table.
     *
     * The live table is one open subject for the whole tutorial, not for one
     * lesson: Next can step from the last board beat of a lesson straight into
     * the first board beat of the next, and the table must not resize on the
     * way. A band measured over one lesson's run made the board's pane — and so
     * its height — change at every lesson boundary, which also snapped the
     * table's tiles mid-animation. Measuring every board-overlay coach once
     * gives them all the same band, and therefore the same board.
     *
     * The scenes come from the scenarios [campaign] already constructs, so the
     * band costs no extra lesson construction.
     */
    val boardCopyBand: CopyBand? =
        built.boardScenes.takeIf { it.isNotEmpty() }?.let { CopyBand(it) }

    private fun buildCampaign(): BuiltCampaign {
        val lessons = ArrayList<LessonDef>()
        val boardScenes = ArrayList<SlideScene>()

        fun add(
            scenario: () -> ScenarioDef,
            chapterId: String,
        ) {
            val s = scenario()
            for (step in s.steps) {
                if (step is TutorialStep.Coach && step.showsBoard) {
                    boardScenes += TutorialSlideNav.coachScene(s, step)
                }
            }
            lessons += LessonDef(
                id = s.id,
                titleKey = s.titleKey,
                chapterId = chapterId,
                scenario = scenario,
            )
        }

        fun addOrient(scenario: () -> ScenarioDef) =
            add(scenario, LessonDef.CHAPTER_ORIENT)

        fun addMoves(scenario: () -> ScenarioDef) =
            add(scenario, LessonDef.CHAPTER_MOVES)

        fun addClaims(scenario: () -> ScenarioDef) =
            add(scenario, LessonDef.CHAPTER_CLAIMS)

        fun addKongs(scenario: () -> ScenarioDef) =
            add(scenario, LessonDef.CHAPTER_KONGS)

        fun addHands(scenario: () -> ScenarioDef) =
            add(scenario, LessonDef.CHAPTER_HANDS)

        addOrient(OrientationScenarios::tiles)
        addOrient(OrientationScenarios::numbers)
        addOrient(OrientationScenarios::honors)
        addOrient(OrientationScenarios::wallDead)

        addMoves(MoveOrderScenarios::eastPlayer)
        addMoves(MoveOrderScenarios::discarding)
        addMoves(MoveOrderScenarios::counterclockwise)

        addClaims(ClaimScenarios::pung)
        addClaims(ClaimScenarios::lastDiscard)
        addClaims(ClaimScenarios::chow)
        addClaims(ClaimScenarios::hu)
        addClaims(ClaimScenarios::priority)

        addKongs(KongScenarios::meldedKong)
        addKongs(KongScenarios::concealedKong)
        addKongs(KongScenarios::promotedKong)

        addHands(HandsScenarios::winningHand)
        addHands(HandsScenarios::chickenHand)
        addHands(HandsScenarios::concealedHand)
        addHands(HandsScenarios::allSequences)
        addHands(HandsScenarios::noTerminals)
        addHands(HandsScenarios::kongs)
        addHands(HandsScenarios::valueHonor)
        addHands(HandsScenarios::allTriplets)
        addHands(HandsScenarios::nineTileStraight)
        addHands(HandsScenarios::sevenPairs)
        addHands(HandsScenarios::twoIdenticalSequences)
        addHands(HandsScenarios::twoConcealedTriplets)
        addHands(HandsScenarios::threeSimilarTriplets)
        addHands(HandsScenarios::oneSuit)
        addHands(HandsScenarios::morePatterns)

        return BuiltCampaign(lessons, boardScenes)
    }

    fun lesson(id: String): LessonDef? = campaign.firstOrNull { it.id == id }

    fun indexOf(id: String): Int = campaign.indexOfFirst { it.id == id }

    fun nextAfter(id: String): LessonDef? {
        val i = indexOf(id)
        if (i < 0) return null
        return campaign.getOrNull(i + 1)
    }

    /** Previous campaign lesson, or null when [id] is first / unknown. */
    fun previousBefore(id: String): LessonDef? {
        val i = indexOf(id)
        if (i <= 0) return null
        return campaign.getOrNull(i - 1)
    }

    fun first(): LessonDef = campaign.first()

    /**
     * Linear nav rows for the lesson browser: chapter headers + lessons in
     * campaign order (no synthetic Resume/Continue row).
     */
    fun navEntries(): List<TutorialNavEntry> = buildList {
        val byChapter = campaign.groupBy { it.chapterId }
        for ((id1, titleKey1) in chapters) {
            val lessons = byChapter[id1].orEmpty()
            if (lessons.isEmpty()) continue
            add(
                TutorialNavEntry.ChapterHeader(
                    chapterId = id1,
                    titleKey = titleKey1,
                ),
            )
            for ((id, titleKey) in lessons) {
                add(
                    TutorialNavEntry.Lesson(
                        lessonId = id,
                        titleKey = titleKey,
                    ),
                )
            }
        }
        // Any lesson whose chapterId is not in [chapters] still appears (fallback).
        val known = chapters.map { it.id }.toSet()
        val orphan = campaign.filter { it.chapterId !in known }
        if (orphan.isNotEmpty()) {
            add(
                TutorialNavEntry.ChapterHeader(
                    chapterId = "_other",
                    titleKey = "tutorial.chapter.other",
                ),
            )
            for ((id, titleKey) in orphan) {
                add(
                    TutorialNavEntry.Lesson(
                        lessonId = id,
                        titleKey = titleKey,
                    ),
                )
            }
        }
    }
}

/** One row in the linear tutorial navigation tree. */
sealed class TutorialNavEntry {
    abstract val rowId: String

    data class ChapterHeader(
        val chapterId: String,
        val titleKey: String,
    ) : TutorialNavEntry() {
        override val rowId: String get() = "ch:$chapterId"
    }

    data class Lesson(
        val lessonId: String,
        val titleKey: String,
    ) : TutorialNavEntry() {
        override val rowId: String get() = lessonId
    }
}
