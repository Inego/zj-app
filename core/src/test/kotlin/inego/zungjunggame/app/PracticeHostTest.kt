package inego.zungjunggame.app

import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engines.PlayingEngine
import inego.zungjunggame.practice.ActRevEvent
import inego.zungjunggame.practice.BidChoice
import inego.zungjunggame.practice.HappyPathState
import inego.zungjunggame.practice.PracticeGoals
import inego.zungjunggame.practice.PracticePathRecovery
import inego.zungjunggame.practice.PracticePathRecoveryProvider
import inego.zungjunggame.practice.PracticePathRecoveryRunner
import inego.zungjunggame.practice.PatternCatalog
import inego.zungjunggame.practice.PracticeDeal
import inego.zungjunggame.practice.PracticeDifficulty
import inego.zungjunggame.practice.PracticeExercise
import inego.zungjunggame.practice.PracticeExerciseSpec
import inego.zungjunggame.practice.PracticeLine
import inego.zungjunggame.practice.PracticeRequest
import inego.zungjunggame.practice.PracticeVerifier
import inego.zungjunggame.practice.ReactRevEvent
import inego.zungjunggame.practice.RevDraw
import inego.zungjunggame.practice.RevEvent
import inego.zungjunggame.practice.ReverseBackendProvider
import inego.zungjunggame.session.allowsFreePlayPersist
import inego.zungjunggame.session.allowsScoreTable
import inego.zungjunggame.render.hint.HintUi
import inego.zungjunggame.runtime.RouteIds
import inego.zungjunggame.runtime.RouteSpecs
import inego.zungjunggame.session.board.BotTiming
import inego.zungjunggame.session.board.LocalEventEmitter
import inego.zungjunggame.session.board.NonHumanPicker
import inego.zungjunggame.session.board.NonHumanTurnStepper
import inego.zungjunggame.session.hosts.TableHandApply
import inego.zungjunggame.session.online.PresentationSequencer
import inego.zungjunggame.session.table.TableViewState
import inego.zungjunggame.ui.stack.Route
import inego.zungjunggame.ui.stack.SessionKind
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Task 3.2 host lifecycle: paced stepping through the emitter,
 * reference-hint publishing, async cancel vs
 * completion, and practice's free-play save isolation. Exercises are
 * deterministic in-memory scripted traces (same builder as the Task 3.1
 * session tests), so the suite always runs.
 */
class PracticeHostTest {

    // ------------------------------------------------------------ fakes

    private class FakeRunner : ReverseBackendProvider.PracticeGenerationRunner {
        var cancelled = false
        var disposed = false
        private var callback: ((Result<PracticeExercise>) -> Unit)? = null

        override fun start(
            spec: PracticeExerciseSpec,
            seed: Long,
            onDone: (Result<PracticeExercise>) -> Unit,
        ) {
            cancelled = false
            callback = onDone
        }

        override fun cancel() {
            cancelled = true
        }

        override fun dispose() {
            disposed = true
            cancelled = true
        }

        /** Delivers [result] unless cancelled, mirroring the JVM runner's token drop. */
        fun complete(result: Result<PracticeExercise>) {
            if (!cancelled) callback?.invoke(result)
        }
    }

    private class FakeRoutes : PracticeRoutesPort {
        var openedSetup = false
        var closedSetup = false
        var shownBoard = false
        var hiddenBoard = false

        override fun openSetup() {
            openedSetup = true
        }

        override fun closeSetup() {
            closedSetup = true
        }

        override fun showBoard() {
            shownBoard = true
        }

        override fun hideBoard() {
            hiddenBoard = true
        }
    }

    /**
     * The host's engine for these tests: the exact deterministic policy
     * that generated the scripted games (Hu > lowest discard; Hu > Pass),
     * so a recovery rollout computed from the captured snapshot aligns
     * with the session fallback beats, as production's NN engine does.
     */
    private object ScriptedPolicyEngine : PlayingEngine {
        override fun name(): String = "scripted-policy"
        override fun rank(state: GameState, choices: ChoiceList): IntArray {
            val legal = choices.asList()
            val pick = when (state.decisionType) {
                DecisionType.ActOnHand ->
                    legal.firstOrNull { it.kind == ChoiceKind.Hu }
                        ?: legal.filter { it.kind == ChoiceKind.Discard }.minByOrNull { it.payload }
                        ?: legal.first()
                DecisionType.ReactToDiscard ->
                    legal.firstOrNull { it.kind == ChoiceKind.Hu }
                        ?: legal.firstOrNull { it.kind == ChoiceKind.Pass }
                        ?: legal.first()
            }
            return intArrayOf(legal.indexOf(pick))
        }
        override fun clone() = this
    }

    private class FakeRecoveryRunner : PracticePathRecoveryRunner {
        var started = 0
        var cancelCount = 0
        var snapshot: GameState? = null
        var goals: PracticeGoals? = null
        var playerSeat: Int = 0
        var engine: PlayingEngine? = null
        private var callback: ((List<RevEvent>?) -> Unit)? = null

        override fun start(
            snapshot: GameState,
            goals: PracticeGoals,
            playerSeat: Int,
            engine: PlayingEngine,
            onDone: (List<RevEvent>?) -> Unit,
        ) {
            started++
            this.snapshot = snapshot
            this.goals = goals
            this.playerSeat = playerSeat
            this.engine = engine
            callback = onDone
        }

        override fun cancel() {
            cancelCount++
            callback = null
        }

        fun complete(events: List<RevEvent>?) {
            val cb = callback
            callback = null
            cb?.invoke(events)
        }
    }

    private class Harness(
        val host: PracticeHost,
        val playHost: PracticePlayHost,
        val runner: FakeRunner,
        val recovery: FakeRecoveryRunner,
        val routes: FakeRoutes,
        val exercise: PracticeExercise,
        val restore: () -> Unit,
    )

    private fun newHarness(): Harness {
        lateinit var playHost: PracticePlayHost
        val emitter = LocalEventEmitter(
            sequencer = PresentationSequencer(),
            mySeat = { playHost.humanSeat },
            handNumber = { 1 },
        )
        val stepper = NonHumanTurnStepper(
            isHumanInteractiveTurn = { state ->
                TableViewState.fromGameState(state, playHost.humanSeat).isHumanInteractiveTurn
            },
            isAnimating = { false },
            picker = NonHumanPicker { state -> playHost.applyStepOne(state) },
            timing = BotTiming(dwellSample = { 0L }, thinkSample = { 0L }),
            isHumanSeat = { seat -> seat == playHost.humanSeat },
            fastBots = { true },
        )
        playHost = PracticePlayHost(emitter = emitter, stepper = stepper)
        val runner = FakeRunner()
        val recovery = FakeRecoveryRunner()
        val routes = FakeRoutes()
        val host = PracticeHost(
            playHost = playHost,
            engineProvider = { ScriptedPolicyEngine },
            routes = routes,
            seedProvider = { 42L },
        )
        val previousFactory = ReverseBackendProvider.runnerFactory
        val previousEnabled = ReverseBackendProvider.enabled
        val previousReason = ReverseBackendProvider.unavailableReason
        val previousRecoveryFactory = PracticePathRecoveryProvider.factory
        ReverseBackendProvider.enabled = true
        ReverseBackendProvider.unavailableReason = null
        ReverseBackendProvider.runnerFactory = { runner }
        PracticePathRecoveryProvider.factory = { recovery }
        val exercise = scriptedExercise()
        return Harness(host, playHost, runner, recovery, routes, exercise) {
            ReverseBackendProvider.runnerFactory = previousFactory
            ReverseBackendProvider.enabled = previousEnabled
            ReverseBackendProvider.unavailableReason = previousReason
            PracticePathRecoveryProvider.factory = previousRecoveryFactory
            host.dispose()
        }
    }

    private fun Harness.installGuided(): PracticeExerciseSpec {
        val spec = exercise.spec
        assertTrue(host.startGeneration(spec))
        assertTrue(host.generating)
        runner.complete(Result.success(exercise))
        host.tickGeneration()
        assertFalse(host.generating)
        assertNotNull(playHost.session)
        assertTrue(routes.shownBoard, "completion must land the board route")
        return spec
    }

    /** Step opponents (paced, board idle) until the player must act. */
    private fun PracticePlayHost.stepUntilAwaiting(maxTicks: Int = 200) {
        var ticks = 0
        while (!session!!.isAwaitingPlayerDecision() &&
            session!!.status == inego.zungjunggame.practice.ExerciseStatus.IN_PROGRESS &&
            ticks++ < maxTicks
        ) {
            tryPresent(boardIdle = true)
            tickStepping()
        }
        tryPresent(boardIdle = true)
    }

    // ------------------------------------------------------------ tests

    @Test
    fun pacedSteppingReachesPlayerTurn() {
        val harness = newHarness()
        try {
            harness.installGuided()
            val playHost = harness.playHost
            val session = playHost.session!!
            assertFalse(session.autoAdvance, "installed sessions are paced, not auto-advanced")
            assertEquals(TableHandApply.Reset, playHost.tableHandApply)
            assertTrue(playHost.tableHandApplyId >= 1)

            playHost.stepUntilAwaiting()
            assertTrue(
                session.isAwaitingPlayerDecision() ||
                    session.status != inego.zungjunggame.practice.ExerciseStatus.IN_PROGRESS,
                "stepping must reach a player decision (status=${session.status})",
            )
            if (session.isAwaitingPlayerDecision()) {
                val hint = session.referenceHint()
                assertNotNull(hint, "guided reference line must offer the player a choice")
                assertTrue(playHost.submitChoice(hint))
                assertEquals(1, session.playerMoves)
                assertTrue(playHost.hintState.isEmpty, "submit clears the published hint")
            }
        } finally {
            harness.restore()
        }
    }

    @Test
    fun referenceHintPublishesTableHintState() {
        val harness = newHarness()
        try {
            harness.installGuided()
            val playHost = harness.playHost
            playHost.stepUntilAwaiting()
            val session = playHost.session!!
            assertTrue(session.isAwaitingPlayerDecision(), "guided stepping must reach the player")
            val expected = session.referenceHint()
            assertNotNull(expected)
            assertTrue(playHost.publishHint())
            val ui = playHost.hintState.ui
            assertTrue(ui is HintUi.Active, "single reference hint publishes as Active, was $ui")
            assertEquals(listOf(expected), ui.highlightedChoices())
        } finally {
            harness.restore()
        }
    }

    @Test
    fun recoverySearchingThenKnownReactivatesHint() {
        val harness = newHarness()
        try {
            var recovered = false
            outer@ for (decision in 0..6) {
                for (altIndex in 0..2) {
                    harness.installGuided()
                    val playHost = harness.playHost
                    val session = playHost.session!!
                    repeat(decision) {
                        playHost.stepUntilAwaiting()
                        val hint = session.referenceHint() ?: continue@outer
                        assertTrue(playHost.submitChoice(hint))
                    }
                    playHost.stepUntilAwaiting()
                    if (!session.isAwaitingPlayerDecision()) continue
                    val hint = session.referenceHint() ?: continue
                    val alternatives = session.legalPlayerChoices()
                        .filter { it.kind == ChoiceKind.Discard && it != hint }
                    if (altIndex >= alternatives.size) continue
                    val startedBefore = harness.recovery.started
                    assertTrue(playHost.submitChoice(alternatives[altIndex]))
                    if (session.onReferenceLine) continue
                    assertEquals(startedBefore + 1, harness.recovery.started)
                    assertEquals(HappyPathState.Searching, session.happyPathState)
                    assertEquals(HappyPathState.Searching, harness.host.hudUiState()?.happyPath)
                    val events = PracticePathRecovery.recover(
                        harness.recovery.snapshot!!,
                        harness.recovery.goals!!,
                        harness.recovery.playerSeat,
                        harness.recovery.engine!!,
                    ) ?: continue
                    harness.recovery.complete(events)
                    // Parked results land only on tickRecovery, after beats.
                    assertEquals(HappyPathState.Searching, session.happyPathState)
                    playHost.stepUntilAwaiting()
                    harness.host.tickRecovery()
                    if (!session.onReferenceLine) continue
                    assertEquals(HappyPathState.Known, session.happyPathState)
                    assertEquals(HappyPathState.Known, harness.host.hudUiState()?.happyPath)
                    if (session.isAwaitingPlayerDecision()) {
                        assertTrue(harness.host.hintAvailable(), "recovered path must re-enable the hint")
                    }
                    recovered = true
                    break@outer
                }
            }
            assertTrue(recovered, "no divergence recovered within the search bounds")
        } finally {
            harness.restore()
        }
    }

    @Test
    fun recoveryMissGoesOffPathAndNextMoveOrLeaveCancels() {
        val harness = newHarness()
        try {
            harness.installGuided()
            val playHost = harness.playHost
            val session = playHost.session!!
            playHost.stepUntilAwaiting()
            assertTrue(session.isAwaitingPlayerDecision(), "guided stepping must reach the player")
            val hint = session.referenceHint()!!
            val alternative = session.legalPlayerChoices()
                .firstOrNull { it.kind == ChoiceKind.Discard && it != hint }
            assertNotNull(alternative, "first decision must offer an alternative discard")
            assertTrue(playHost.submitChoice(alternative))
            assertEquals(1, harness.recovery.started)
            assertEquals(HappyPathState.Searching, session.happyPathState)

            harness.recovery.complete(null)
            harness.host.tickRecovery()
            assertEquals(HappyPathState.OffPath, session.happyPathState)
            assertFalse(harness.host.hintAvailable())

            // A later off-line move supersedes and starts a fresh search.
            playHost.stepUntilAwaiting()
            assertTrue(session.isAwaitingPlayerDecision())
            val next = session.legalPlayerChoices().firstOrNull { it.kind == ChoiceKind.Discard }
            assertNotNull(next)
            val cancelsBefore = harness.recovery.cancelCount
            assertTrue(playHost.submitChoice(next))
            assertEquals(2, harness.recovery.started)
            assertTrue(harness.recovery.cancelCount > cancelsBefore, "the next move must cancel the old search")
            assertEquals(HappyPathState.Searching, session.happyPathState)

            harness.host.leave()
            assertEquals(null, playHost.session)
            assertTrue(harness.recovery.cancelCount > cancelsBefore + 1, "leave must cancel the running search")
        } finally {
            harness.restore()
        }
    }

    @Test
    fun generationCancelDropsCompletionAndRestartCompletes() {
        val harness = newHarness()
        try {
            val spec = harness.exercise.spec
            assertTrue(harness.host.startGeneration(spec))
            harness.host.cancelGeneration()
            assertTrue(harness.runner.cancelled)
            assertFalse(harness.host.generating)
            harness.runner.complete(Result.success(harness.exercise))
            harness.host.tickGeneration()
            assertEquals(null, harness.playHost.session, "cancelled completion must be dropped")

            assertTrue(harness.host.startGeneration(spec))
            harness.runner.complete(Result.failure(IllegalStateException("budget_exhausted: boom")))
            harness.host.tickGeneration()
            assertFalse(harness.host.generating)
            assertEquals("budget_exhausted: boom", harness.host.generationError)
            assertEquals(null, harness.playHost.session)

            assertTrue(harness.host.startGeneration(spec))
            harness.runner.complete(Result.success(harness.exercise))
            harness.host.tickGeneration()
            assertNotNull(harness.playHost.session)
            assertTrue(harness.routes.shownBoard)
        } finally {
            harness.restore()
        }
    }

    @Test
    fun practiceNeverPersistsFreePlaySave() {
        assertFalse(SessionKind.Practice.allowsFreePlayPersist())
        assertFalse(SessionKind.Practice.allowsScoreTable(liveHandActive = true))
        assertFalse(RouteSpecs.specFor(Route.Layer(RouteIds.PRACTICE_BOARD)).policy.persists)
        assertTrue(RouteSpecs.specFor(Route.Modal(RouteIds.PRACTICE_SETUP)).policy.persists)
        assertTrue(RouteSpecs.specFor(Route.Modal(RouteIds.PRACTICE_SETUP)).remembersState)
        assertFalse(RouteSpecs.specFor(Route.Overlay(RouteIds.PRACTICE_HUD)).policy.persists)
        assertEquals(
            SessionKind.Practice,
            RouteSpecs.specFor(Route.Layer(RouteIds.PRACTICE_BOARD)).contextKind,
        )
    }

    // ------------------------------------------------------------ scripted exercise

    private data class ScriptedGame(
        val verified: PracticeVerifier.VerifiedTrace,
        val winner: Int,
        val achievedIds: Set<String>,
    )

    private fun simulateScriptedGame(seed: Int): ScriptedGame? {
        val state = inego.zungjunggame.engine.GameState.generateRandom(
            Random(20261221L + seed), eastSeat = 0, allowChickenHands = true,
            wallMode = inego.zungjunggame.engine.WallMode.PERSONAL,
        )
        val wall = state.wall.copyOf()
        val events = mutableListOf<RevEvent>()
        val draws = mutableListOf<RevDraw>()
        val decisions = mutableMapOf<Int, Int>()
        val buf = inego.zungjunggame.engine.ChoiceList()
        var bids: MutableList<BidChoice?>? = null

        fun recordDraw(liveBefore: Int) {
            if (state.liveWallSize == liveBefore - 1) {
                draws += RevDraw(
                    seat = state.lastDrawnPlayer,
                    tile = state.lastDrawnTile,
                    kind = if (state.lastDrawWasKongSupplement) "supplement" else "ordinary",
                )
            }
        }

        var guard = 0
        while (!state.isTerminal() && guard++ < 4000) {
            val legalBuf = state.enumerateChoicesInto(buf)
            if (legalBuf.isEmpty()) break
            val legal = legalBuf.asList()
            val seat = state.currentPlayer
            val liveBefore = state.liveWallSize
            if (state.decisionType == inego.zungjunggame.engine.DecisionType.ActOnHand) {
                decisions[seat] = (decisions[seat] ?: 0) + 1
                val choice = legal.firstOrNull { it.kind == ChoiceKind.Hu }
                    ?: legal.filter { it.kind == ChoiceKind.Discard }.minByOrNull { it.payload }
                    ?: legal.first()
                state.applyChoice(choice)
                recordDraw(liveBefore)
                val origin = if (choice.kind == ChoiceKind.Discard) {
                    (state.publicHistory.events.lastOrNull()
                        as? inego.zungjunggame.engine.PublicHandHistory.Event.Discard)
                        ?.origin?.name?.lowercase() ?: "unknown"
                } else {
                    "unknown"
                }
                events += ActRevEvent(seat, choice.kind.name, choice.payload, origin)
            } else {
                val window = bids ?: MutableList<BidChoice?>(4) { null }.also { bids = it }
                val trivial = legal.size == 1 && legal[0].kind == ChoiceKind.Pass
                if (!trivial) decisions[seat] = (decisions[seat] ?: 0) + 1
                val choice = legal.firstOrNull { it.kind == ChoiceKind.Hu } ?: inego.zungjunggame.engine.Choice.pass()
                window[seat] = if (choice.kind == ChoiceKind.Pass) {
                    BidChoice("Pass", 0)
                } else {
                    BidChoice(choice.kind.name, choice.payload)
                }
                state.applyChoice(choice)
                recordDraw(liveBefore)
                if (state.isTerminal() ||
                    state.decisionType != inego.zungjunggame.engine.DecisionType.ReactToDiscard
                ) {
                    events += ReactRevEvent(window.toList())
                    bids = null
                }
            }
        }
        if (state.handScore <= 0) return null
        val winner = state.terminalWinnerSeat()
        if (winner !in 0..3) return null
        val achieved = Scoring.computeHandScoreDetails(state)
            .components.map { it.id }.toSet() intersect PatternCatalog.SUPPORTED
        if (achieved.isEmpty()) return null
        if ((decisions[winner] ?: 0) < 3) return null
        val deal = PracticeDeal("personal", 0, wall, true)
        val verified = try {
            PracticeVerifier.verify(PracticeRequest(), PracticeLine(deal, events, 0, events.size), draws)
        } catch (_: Exception) {
            return null
        }
        if (verified.finalState.terminalWinnerSeat() != winner) return null
        return ScriptedGame(verified, winner, achieved)
    }

    private fun scriptedExercise(): PracticeExercise {
        val game = (1..600).firstNotNullOfOrNull { simulateScriptedGame(it) }
            ?: error("no scripted game satisfied the host-test criteria in 600 seeds")
        val spec = PracticeExerciseSpec(
            requiredPatterns = game.achievedIds,
            difficulty = PracticeDifficulty.MEDIUM,
            playerSeat = game.winner,
            allowChickenHands = true,
        )
        return PracticeExercise(
            spec = spec,
            request = PracticeRequest(),
            trace = game.verified,
            achievedScore = Scoring.computeHandScoreDetails(game.verified.finalState),
        )
    }
}
