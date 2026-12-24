package inego.zungjunggame.app

import com.badlogic.gdx.utils.Disposable
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engines.PlayingEngine
import inego.zungjunggame.features.board.PracticeTopInfo
import inego.zungjunggame.features.practice.PracticeDifficultyChoice
import inego.zungjunggame.features.practice.PracticeGenerationUiState
import inego.zungjunggame.features.practice.PracticeSetupState
import inego.zungjunggame.features.practice.targetName
import inego.zungjunggame.features.score.PracticeScoreSummary
import inego.zungjunggame.features.score.PracticeTargetRow
import inego.zungjunggame.features.score.ScoreBreakdownContent
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.persist.PracticeSessionSnapshot
import inego.zungjunggame.platform.newRandom
import inego.zungjunggame.practice.ExerciseError
import inego.zungjunggame.practice.ExerciseStatus
import inego.zungjunggame.practice.GuidedWithFallback
import inego.zungjunggame.practice.HappyPathState
import inego.zungjunggame.practice.PatternCatalog
import inego.zungjunggame.practice.PracticeDifficulty
import inego.zungjunggame.practice.PracticeExercise
import inego.zungjunggame.practice.PracticeExerciseSession
import inego.zungjunggame.practice.PracticeExerciseSpec
import inego.zungjunggame.practice.PracticePathRecoveryProvider
import inego.zungjunggame.practice.PracticePathRecoveryRunner
import inego.zungjunggame.practice.RevEvent
import inego.zungjunggame.practice.ReverseBackendProvider
import inego.zungjunggame.render.handend.HandEndAction
import inego.zungjunggame.render.handend.HandEndChipSpec
import inego.zungjunggame.render.seats.NameTone
import inego.zungjunggame.render.seats.PlayerLabels
import inego.zungjunggame.session.hosts.FreePlayBreakdownPort
import inego.zungjunggame.state.StateSlot

/** Stack operations the practice host drives (setup modal, board, menu). */
internal interface PracticeRoutesPort {
    fun openSetup()
    fun closeSetup()
    fun dismissMenu() {}
    fun showBoard()
    fun hideBoard()
}

/**
 * Owns practice generation and the active exercise session (Task 3.2).
 *
 * Generation runs on the backend runner's worker thread; its callback
 * only parks the [Result], and [tickGeneration] — called from the frame
 * loop — installs the exercise on the [PracticePlayHost] and lands the
 * board route. The play host owns presentation (emitter/stepper/hints);
 * this host owns only the exercise lifecycle and the runners, including
 * happy-path recovery: a diverging player move starts an off-frame
 * rollout (see [onPlayerMoveApplied]) whose parked result
 * [tickRecovery] installs back into the session on the render thread.
 */
internal class PracticeHost(
    private val playHost: PracticePlayHost,
    private val engineProvider: () -> PlayingEngine,
    private val routes: PracticeRoutesPort,
    private val breakdown: FreePlayBreakdownPort = NoOpBreakdownPort,
    private val sessionSlot: StateSlot<PracticeSessionSnapshot>? = null,
    private val seedProvider: () -> Long = { newRandom().nextLong() },
) : Disposable {

    private object NoOpBreakdownPort : FreePlayBreakdownPort {
        override fun show() = Unit
        override fun hide() = Unit
    }

    private var runner: ReverseBackendProvider.PracticeGenerationRunner? = null

    private var recoveryRunner: PracticePathRecoveryRunner? = null

    /** Move count the in-flight (or parked) recovery search belongs to. */
    private var recoveryInFlightMoves: Int? = null

    @Volatile private var pendingRecovery: ParkedRecovery? = null

    private data class ParkedRecovery(val expectedMoves: Int, val events: List<RevEvent>?)

    init {
        playHost.onPlayerMoveApplied = { onPlayerMoveApplied() }
    }

    var generating: Boolean = false
        private set

    var generationError: String? = null
        private set

    @Volatile private var generationProgress: ReverseBackendProvider.PracticeGenerationProgress? = null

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
        generationProgress = null
        generating = true
        activeRunner.start(
            spec,
            seedProvider(),
            onProgress = { progress -> generationProgress = progress },
            onDone = { result -> pendingResult = result },
        )
        return true
    }

    fun cancelGeneration() {
        runner?.cancel()
        pendingResult = null
        generationProgress = null
        generating = false
        generationError = null
    }

    /** Apply a finished generation; call once per frame while the setup is up. */
    fun tickGeneration() {
        val result = pendingResult ?: return
        pendingResult = null
        generationProgress = null
        generating = false
        result.fold(
            onSuccess = { exercise -> installExercise(exercise) },
            onFailure = { error -> generationError = error.message ?: error.toString() },
        )
    }

    /**
     * A player move just landed. Any search for an earlier move count is
     * superseded; when the session is now off its reference line (and the
     * goal is intact), start a fresh rollout from a snapshot taken right
     * after this move. Both the first divergence and later off-line moves
     * re-trigger, so a later good move can re-acquire a happy path. With
     * no runner installed the session simply stays OffPath.
     */
    private fun onPlayerMoveApplied() {
        cancelRecovery()
        val session = playHost.session ?: return
        // The move superseded any pending search for the previous count;
        // beginRecoverySnapshot below re-marks the session Searching.
        session.clearRecoveryPending()
        val driver = session.driver as? GuidedWithFallback ?: return
        if (session.onReferenceLine || session.isGoalBroken ||
            session.status != ExerciseStatus.IN_PROGRESS
        ) {
            return
        }
        val factory = PracticePathRecoveryProvider.factory ?: return
        val snapshot = session.beginRecoverySnapshot() ?: return
        val activeRunner = recoveryRunner ?: factory().also { recoveryRunner = it }
        val expectedMoves = session.playerMoves
        recoveryInFlightMoves = expectedMoves
        pendingRecovery = null
        activeRunner.start(snapshot, session.goals, session.playerSeat, driver.fallback) { events ->
            pendingRecovery = ParkedRecovery(expectedMoves, events)
        }
    }

    /** Apply a finished recovery; call once per frame next to [tickGeneration]. */
    fun tickRecovery() {
        val parked = pendingRecovery ?: return
        pendingRecovery = null
        if (recoveryInFlightMoves != parked.expectedMoves) return
        recoveryInFlightMoves = null
        val session = playHost.session ?: return
        if (parked.events != null &&
            session.installRecoveredPath(parked.expectedMoves, parked.events)
        ) {
            return
        }
        session.clearRecoveryPending(parked.expectedMoves)
    }

    private fun cancelRecovery() {
        recoveryRunner?.cancel()
        recoveryInFlightMoves = null
        pendingRecovery = null
    }

    fun newDeal() {
        cancelRecovery()
        playHost.session?.clearRecoveryPending()
        val spec = currentSpec ?: return
        startGeneration(spec, currentFastBots)
    }

    fun leave() {
        cancelRecovery()
        cancelGeneration()
        generationError = null
        breakdown.hide()
        playHost.clearSession()
        sessionSlot?.clear()
    }

    /** Save the active exercise to `session.practice`, or clear it when none is up. */
    fun persist() {
        val slot = sessionSlot ?: return
        val session = playHost.session
        val spec = currentSpec
        if (session == null || spec == null) {
            slot.clear()
            return
        }
        slot.set(
            PracticeSessionSnapshot(
                game = session.state,
                deal = session.deal,
                goals = session.goals,
                difficultyMin = spec.difficulty.liveRange.first,
                difficultyMax = spec.difficulty.liveRange.last,
                playerSeat = session.playerSeat,
                fastBots = currentFastBots,
                referenceEvents = session.currentReferenceEvents,
                refIndex = session.referenceEventIndex,
                onLine = session.onReferenceLine,
                status = session.status,
                playerMoves = session.playerMoves,
                errorCount = session.errorCount,
                goalBroken = session.isGoalBroken,
                lastErrorKind = session.lastError?.kind,
                lastErrorMessage = session.lastError?.message,
            ),
        )
    }

    /**
     * Restore a previously persisted exercise on cold start. Returns false when
     * no snapshot is available so the caller can pop the practice board layer.
     */
    fun tryRestore(snapshot: PracticeSessionSnapshot?): Boolean {
        if (snapshot == null) return false
        cancelRecovery()
        currentSpec = PracticeExerciseSpec(
            goals = snapshot.goals,
            difficulty = PracticeDifficulty(snapshot.difficultyMin..snapshot.difficultyMax),
            playerSeat = snapshot.playerSeat,
            allowChickenHands = snapshot.deal.allowChickenHands,
        )
        currentFastBots = snapshot.fastBots
        val driver = GuidedWithFallback(snapshot.referenceEvents, engineProvider())
        val lastError = snapshot.lastErrorKind?.let { kind ->
            ExerciseError(kind, snapshot.lastErrorMessage.orEmpty(), null)
        }
        val session = PracticeExerciseSession.restore(
            deal = snapshot.deal,
            goals = snapshot.goals,
            playerSeat = snapshot.playerSeat,
            driver = driver,
            game = snapshot.game,
            referenceEvents = snapshot.referenceEvents,
            refIndex = snapshot.refIndex,
            onLine = snapshot.onLine,
            status = snapshot.status,
            playerMoves = snapshot.playerMoves,
            errorCount = snapshot.errorCount,
            goalBroken = snapshot.goalBroken,
            lastError = lastError,
            autoAdvance = false,
        )
        playHost.installSession(session, restored = true)
        syncHandEndBreakdown()
        return true
    }

    /** The setup card's generation status line for this frame. */
    fun generationUiState(): PracticeGenerationUiState = PracticeGenerationUiState(
        generating = generating,
        progress = if (generating) generationProgress else null,
        unavailableReason = ReverseBackendProvider.unavailableReason,
        error = generationError,
    )

    /** The setup card's opening draft: the current exercise's spec, if any. */
    fun setupFallback(): PracticeSetupState {
        val spec = currentSpec ?: return PracticeSetupState(fastBots = currentFastBots)
        return PracticeSetupState(
            goals = spec.goals,
            difficulty = difficultyChoice(spec.difficulty.liveRange),
            fastBots = currentFastBots,
            allowChickenHands = spec.allowChickenHands,
        )
    }

    /** True when guided play is still on the reference line and has a legal hint. */
    fun hintAvailable(): Boolean {
        val session = playHost.session ?: return false
        return session.onReferenceLine && session.referenceHint() != null
    }

    /** True while a happy-path recovery rollout is actively searching. */
    val isRecoverySearching: Boolean
        get() = playHost.session?.happyPathState == HappyPathState.Searching

    /** The top info row's right-side summary for this frame, or null when no exercise is up. */
    fun topInfo(): PracticeTopInfo? {
        val session = playHost.session ?: return null
        val targets = PatternCatalog.ALL
            .filter { it in session.goals.patterns }
            .joinToString(" · ") { id -> session.goals.targetName(id, short = true) }
        return PracticeTopInfo(
            targets = targets,
            happyPath = session.happyPathState,
            goalBroken = session.isGoalBroken,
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
        val creditWin = session.status == ExerciseStatus.SOLVED || session.status == ExerciseStatus.FAILED_WRONG_WIN
        val goals = session.goals
        val targets = PatternCatalog.ALL.filter { it in goals.patterns }.map { id ->
            PracticeTargetRow(
                id = id,
                name = goals.targetName(id),
                met = creditWin && goals.met(id, details),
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
        val firstRow = listOf(
            HandEndChipSpec(HandEndAction.PracticeChangePatterns, L10n.get("practice.change_patterns"), enabled = true),
            HandEndChipSpec(HandEndAction.PracticeNewDeal, newDealLabel, enabled = !generating),
        )
        val secondRow = listOf(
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

    private fun difficultyChoice(range: IntRange?): PracticeDifficultyChoice =
        PracticeDifficultyChoice.entries.firstOrNull { it.difficulty.liveRange == range }
            ?: PracticeDifficultyChoice.Medium

    override fun dispose() {
        playHost.onPlayerMoveApplied = {}
        cancelRecovery()
        recoveryRunner?.dispose()
        recoveryRunner = null
        cancelGeneration()
        runner?.dispose()
        runner = null
        playHost.clearSession()
    }

    private fun installExercise(exercise: PracticeExercise) {
        cancelRecovery()
        // Always guided-with-fallback: opponents follow the reference line
        // while the player stays on it and answer with the live engine the
        // moment play leaves it — no mode choice to make or remember.
        val driver = GuidedWithFallback(exercise.trace.events, engineProvider())
        val session = PracticeExerciseSession(exercise, driver, autoAdvance = false)
        playHost.installSession(session)
        breakdown.hide()
        routes.showBoard()
        persist()
    }
}
