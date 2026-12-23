package inego.zungjunggame.app

import com.badlogic.gdx.utils.Disposable
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engines.PlayingEngine
import inego.zungjunggame.features.practice.PracticeDifficultyChoice
import inego.zungjunggame.features.practice.PracticeGenerationUiState
import inego.zungjunggame.features.practice.PracticeHudUiState
import inego.zungjunggame.features.practice.PracticeSetupState
import inego.zungjunggame.features.score.PracticeScoreSummary
import inego.zungjunggame.features.score.PracticeTargetRow
import inego.zungjunggame.features.score.ScoreBreakdownContent
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.platform.newRandom
import inego.zungjunggame.practice.ExerciseStatus
import inego.zungjunggame.practice.GuidedWithFallback
import inego.zungjunggame.practice.PatternCatalog
import inego.zungjunggame.practice.PracticeExercise
import inego.zungjunggame.practice.PracticeExerciseSession
import inego.zungjunggame.practice.PracticeExerciseSpec
import inego.zungjunggame.practice.ReverseBackendProvider
import inego.zungjunggame.render.handend.HandEndAction
import inego.zungjunggame.render.handend.HandEndChipSpec
import inego.zungjunggame.render.seats.NameTone
import inego.zungjunggame.render.seats.PlayerLabels
import inego.zungjunggame.session.hosts.FreePlayBreakdownPort

/** Stack operations the practice host drives (setup modal, board, HUD). */
internal interface PracticeRoutesPort {
    fun openSetup()
    fun closeSetup()
    fun showBoard()
    fun hideBoard()

    /** Take the in-game menu card down (a no-op when it is not up). */
    fun dismissGameMenu() {}
}

/**
 * Owns practice generation and the active exercise session (Task 3.2).
 *
 * Generation runs on the backend runner's worker thread; its callback
 * only parks the [Result], and [tickGeneration] — called from the frame
 * loop — installs the exercise on the [PracticePlayHost] and lands the
 * board route. The play host owns presentation (emitter/stepper/hints);
 * this host owns only the exercise lifecycle and the runner.
 */
internal class PracticeHost(
    private val playHost: PracticePlayHost,
    private val engineProvider: () -> PlayingEngine,
    private val routes: PracticeRoutesPort,
    private val breakdown: FreePlayBreakdownPort = NoOpBreakdownPort,
    private val seedProvider: () -> Long = { newRandom().nextLong() },
) : Disposable {

    private object NoOpBreakdownPort : FreePlayBreakdownPort {
        override fun show() = Unit
        override fun hide() = Unit
    }

    private var runner: ReverseBackendProvider.PracticeGenerationRunner? = null

    var generating: Boolean = false
        private set

    var generationError: String? = null
        private set

    var currentSpec: PracticeExerciseSpec? = null
        private set

    var currentFastBots: Boolean = false
        private set

    @Volatile private var pendingResult: Result<PracticeExercise>? = null

    /** Start generating [spec]; false when no runner is installed. */
    fun startGeneration(
        spec: PracticeExerciseSpec,
        fastBots: Boolean = currentFastBots,
    ): Boolean {
        val factory = ReverseBackendProvider.runnerFactory
        if (factory == null) {
            generationError = ReverseBackendProvider.unavailableReason
                ?: "Practice generation is not available on this platform yet."
            return false
        }
        runner?.cancel()
        val activeRunner = runner ?: factory().also { runner = it }
        currentSpec = spec
        currentFastBots = fastBots
        pendingResult = null
        generationError = null
        generating = true
        activeRunner.start(spec, seedProvider()) { result -> pendingResult = result }
        return true
    }

    fun cancelGeneration() {
        runner?.cancel()
        pendingResult = null
        generating = false
        generationError = null
    }

    /** Apply a finished generation; call once per frame while the setup is up. */
    fun tickGeneration() {
        val result = pendingResult ?: return
        pendingResult = null
        generating = false
        result.fold(
            onSuccess = { exercise -> installExercise(exercise) },
            onFailure = { error -> generationError = error.message ?: error.toString() },
        )
    }

    fun newDeal() {
        val spec = currentSpec ?: return
        startGeneration(spec, currentFastBots)
    }

    fun leave() {
        cancelGeneration()
        generationError = null
        breakdown.hide()
        playHost.clearSession()
    }

    /** The setup card's generation status line for this frame. */
    fun generationUiState(): PracticeGenerationUiState = PracticeGenerationUiState(
        generating = generating,
        unavailableReason = ReverseBackendProvider.unavailableReason,
        error = generationError,
    )

    /** The setup card's opening draft: the current exercise's spec, if any. */
    fun setupFallback(): PracticeSetupState {
        val spec = currentSpec ?: return PracticeSetupState(fastBots = currentFastBots)
        return PracticeSetupState(
            patterns = orderedPatterns(spec.requiredPatterns),
            difficulty = difficultyChoice(spec.difficulty.liveRange),
            fastBots = currentFastBots,
        )
    }

    /** True when guided play is still on the reference line and has a legal hint. */
    fun hintAvailable(): Boolean {
        val session = playHost.session ?: return false
        return session.onReferenceLine && session.referenceHint() != null
    }

    /** The HUD snapshot for this frame, or null when no exercise is up. */
    fun hudUiState(): PracticeHudUiState? {
        val session = playHost.session ?: return null
        val spec = currentSpec
        return PracticeHudUiState(
            patterns = orderedPatterns(session.requiredPatterns),
            difficulty = difficultyChoice(spec?.difficulty?.liveRange),
            moves = session.playerMoves,
            errors = session.errorCount,
            retries = session.retryCount,
            canUndo = session.canUndo,
            hintAvailable = hintAvailable(),
            lastErrorKind = session.lastError?.kind,
            status = session.status,
            generating = generating,
            generationError = generationError,
        )
    }

    /**
     * Hand-end content for the shared [inego.zungjunggame.features.score.ScoreBreakdownOverlay],
     * or null while the exercise is still in progress.
     */
    fun buildScoreBreakdown(): ScoreBreakdownContent? {
        val session = playHost.session ?: return null
        if (session.status == ExerciseStatus.IN_PROGRESS) return null
        val state = session.state
        val human = session.playerSeat
        val winnerSeat = if (state.handScore > 0) {
            state.terminalWinnerSeat().takeIf { it in 0 until NUM_PLAYERS }
        } else {
            null
        }
        val discarder = if (winnerSeat != null &&
            state.decisionType == DecisionType.ReactToDiscard &&
            state.lastDiscarder in 0 until NUM_PLAYERS
        ) {
            state.lastDiscarder
        } else {
            null
        }
        val winTitle = winnerSeat?.let { PlayerLabels.winTitle(it, human) }
        val winSource = winnerSeat?.let { PlayerLabels.winSourceTitle(discarder, human) }
        val headline = winTitle?.name ?: L10n.get("hand.draw")
        val headlineLabel = winTitle?.label.orEmpty()
        val headlineTone = winTitle?.tone ?: NameTone.Neutral
        val headlineDetail = winSource?.name.orEmpty()
        val headlineDetailLabel = winSource?.label.orEmpty()
        val headlineDetailTone = winSource?.tone ?: NameTone.Neutral
        val winSourceLabel = winnerSeat?.let { PlayerLabels.winSourceLabel(discarder, human) }

        val details = session.achievedScore ?: Scoring.computeHandScoreDetails(state)
        // Only check off required targets when the player actually won the hand;
        // an opponent win or goal-broken hand never credits the player's targets.
        val playerAchievedIds = if (session.status == ExerciseStatus.SOLVED ||
            session.status == ExerciseStatus.FAILED_WRONG_WIN
        ) {
            details.components.map { it.id }.toSet()
        } else {
            emptySet()
        }
        val targets = orderedPatterns(session.requiredPatterns).map { id ->
            PracticeTargetRow(
                id = id,
                name = practicePatternName(id),
                met = id in playerAchievedIds,
            )
        }
        val verdictKey = when (session.status) {
            ExerciseStatus.SOLVED -> "practice.result.solved"
            ExerciseStatus.FAILED_WRONG_WIN -> "practice.result.wrong_win"
            ExerciseStatus.FAILED_OPPONENT_WIN -> "practice.result.opponent_win"
            ExerciseStatus.FAILED_DRAW -> "practice.result.draw"
            ExerciseStatus.FAILED_GOAL_BROKEN -> "practice.result.goal_broken"
            ExerciseStatus.IN_PROGRESS -> "practice.title"
        }
        val newDealLabel = if (generating) {
            L10n.get("practice.generating")
        } else {
            L10n.get("practice.new_deal")
        }
        val firstRow = buildList {
            if (session.canUndo) {
                add(HandEndChipSpec(HandEndAction.PracticeUndo, L10n.get("practice.undo"), enabled = true))
            }
            add(HandEndChipSpec(HandEndAction.PracticeRestart, L10n.get("practice.restart"), enabled = true))
            add(HandEndChipSpec(HandEndAction.PracticeNewDeal, newDealLabel, enabled = !generating))
        }
        val secondRow = listOf(
            HandEndChipSpec(HandEndAction.PracticeChangePatterns, L10n.get("practice.change_patterns"), enabled = true),
            HandEndChipSpec(HandEndAction.PracticeExit, L10n.get("menu.exit_to_main_menu"), enabled = true),
        )
        return ScoreBreakdownContent(
            details = details,
            headline = headline,
            headlineLabel = headlineLabel,
            headlineTone = headlineTone,
            headlineDetail = headlineDetail,
            headlineDetailLabel = headlineDetailLabel,
            headlineDetailTone = headlineDetailTone,
            winSourceLabel = winSourceLabel,
            settlement = emptyList(),
            primaryAction = HandEndAction.PracticeNewDeal,
            primaryLabel = newDealLabel,
            primaryEnabled = !generating,
            showScoreTable = false,
            practice = PracticeScoreSummary(
                solved = session.status == ExerciseStatus.SOLVED,
                verdictLabel = L10n.get(verdictKey),
                countersLabel = L10n.format("practice.counters", session.playerMoves, session.errorCount, session.retryCount),
                targets = targets,
                generationError = generationError,
            ),
            customActionRows = listOf(firstRow, secondRow),
        )
    }

    /** Announce the shared score-breakdown route when a practice exercise resolves. */
    fun syncHandEndBreakdown() {
        if (buildScoreBreakdown() != null) {
            breakdown.show()
        } else {
            breakdown.hide()
        }
    }

    private fun practicePatternName(id: String): String =
        if (id == PatternIds.VALUE_HONOR_SETS) {
            L10n.getOrNull("reference.page.$id.title") ?: L10n.get(id)
        } else {
            L10n.get(id)
        }

    private fun orderedPatterns(patterns: Set<String>): List<String> =
        PatternCatalog.ALL.filter { it in patterns }

    private fun difficultyChoice(range: IntRange?): PracticeDifficultyChoice =
        PracticeDifficultyChoice.entries.firstOrNull { it.difficulty.liveRange == range }
            ?: PracticeDifficultyChoice.Medium

    override fun dispose() {
        cancelGeneration()
        runner?.dispose()
        runner = null
        playHost.clearSession()
    }

    private fun installExercise(exercise: PracticeExercise) {
        // Always guided-with-fallback: opponents follow the reference line
        // while the player stays on it and answer with the live engine the
        // moment play leaves it — no mode choice to make or remember.
        val driver = GuidedWithFallback(exercise.trace.events, engineProvider())
        val session = PracticeExerciseSession(
            deal = exercise.trace.deal,
            requiredPatterns = exercise.spec.requiredPatterns,
            playerSeat = exercise.spec.playerSeat,
            driver = driver,
            referenceEvents = driver.referenceEvents,
            autoAdvance = false,
        )
        playHost.installSession(session)
        breakdown.hide()
        routes.showBoard()
    }
}
