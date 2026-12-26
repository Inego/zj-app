package inego.zungjunggame.practice

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.HandScoreDetails
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engine.SeatWinds
import inego.zungjunggame.engine.WallMode
import inego.zungjunggame.engines.PlayingEngine

enum class ExerciseStatus {
    IN_PROGRESS, SOLVED, FAILED_GOAL_BROKEN, FAILED_WRONG_WIN, FAILED_OPPONENT_WIN, FAILED_DRAW,
}

enum class TargetReveal { Hidden, Pending, Revealed }

enum class ExerciseErrorKind {
    GOAL_INVARIANT_BROKEN, MISSED_TARGET_WIN, WRONG_WIN, OPPONENT_WIN, DRAW,
}

/**
 * Whether a known winning line ("happy path") is currently active.
 * [Known]: the reference line is being followed, so HINT is available.
 * [Searching]: the player diverged and a forward recovery rollout is in
 * flight for the current move count. [OffPath]: diverged with no recovery
 * running — no winning line found (yet), the goal is broken, or recovery is
 * unavailable on this platform. Off-path is not an error: the hand may
 * still be winnable, and a later move can re-acquire a path.
 */
enum class HappyPathState {
    Known, Searching, OffPath,
}

/** One choice applied while a recovery search was pending (prefix alignment). */
internal data class AppliedStep(val seat: Int, val decisionType: DecisionType, val choice: Choice)

data class ExerciseError(
    val kind: ExerciseErrorKind,
    val message: String,
    val choice: Choice?,
)

data class MoveOutcome(
    val status: ExerciseStatus,
    val error: ExerciseError?,
    val applied: Boolean,
)

sealed interface PracticeOpponentDriver

/** Replays reference opponent choices while on-line and legal, falling back
 *  to [fallback] seamlessly once the player (or the line) diverges. */
class GuidedWithFallback(
    val referenceEvents: List<RevEvent>,
    val fallback: PlayingEngine,
) : PracticeOpponentDriver

/** All opponents driven live by [engine] from move one. */
class LiveOpponents(val engine: PlayingEngine) : PracticeOpponentDriver

/**
 * Pure domain session for playing one generated exercise forward-only.
 * Starts from the trace deal's opening state; the player acts at their
 * decision points while opponents are stepped by the configured
 * [PracticeOpponentDriver]. There is no undo or restart: a deal is played
 * once, and a fresh wall/seed via New Deal is the only way to start over.
 */
class PracticeExerciseSession(
    val deal: PracticeDeal,
    val goals: PracticeGoals,
    val playerSeat: Int,
    val driver: PracticeOpponentDriver,
    referenceEvents: List<RevEvent> = emptyList(),
    autoAdvance: Boolean = true,
) {
    constructor(
        deal: PracticeDeal, requiredPatterns: Set<String>, playerSeat: Int, driver: PracticeOpponentDriver,
        referenceEvents: List<RevEvent> = emptyList(), autoAdvance: Boolean = true,
    ) : this(deal, PracticeGoals(requiredPatterns), playerSeat, driver, referenceEvents, autoAdvance)

    /**
     * When true (default, Task 3.1 behavior), opponents are stepped
     * synchronously inside [submitPlayerChoice]/construction. When false,
     * the host drives opponents one at a time via [stepOneNonHuman] so it
     * can pace animations (see PracticePlayHost).
     */
    var autoAdvance: Boolean = autoAdvance
        private set
    constructor(exercise: PracticeExercise, driver: PracticeOpponentDriver, autoAdvance: Boolean = true) : this(
        deal = exercise.trace.deal,
        goals = exercise.spec.goals,
        playerSeat = exercise.spec.playerSeat,
        driver = driver,
        referenceEvents = (driver as? GuidedWithFallback)?.referenceEvents ?: exercise.trace.events,
        autoAdvance = autoAdvance,
    )

    // Replaced wholesale when a recovered happy path is installed; the
    // GuidedWithFallback driver's own list stays the original opening trace.
    private var referenceEvents: List<RevEvent> =
        referenceEvents.ifEmpty { (driver as? GuidedWithFallback)?.referenceEvents ?: emptyList() }

    var state: GameState = GameState.fromWallOrder(
        deal.wall, deal.dealer, deal.allowChickenHands, WallMode.PERSONAL,
    )
        private set
    var status: ExerciseStatus = ExerciseStatus.IN_PROGRESS
        private set
    var errorCount: Int = 0
        private set
    var playerMoves: Int = 0
        private set
    var lastError: ExerciseError? = null
        private set
    var achievedScore: HandScoreDetails? = null
        private set

    private var proof: PracticeGoalSearch? = null
    internal val checkingFeasibility get() = proof != null

    /** The first tap asks inline. The second reveals the target for this deal only. */
    var targetReveal = TargetReveal.Hidden
        private set

    fun tapTarget() {
        if (status != ExerciseStatus.IN_PROGRESS || goalBroken) return
        targetReveal = when (targetReveal) {
            TargetReveal.Hidden -> TargetReveal.Pending
            TargetReveal.Pending, TargetReveal.Revealed -> TargetReveal.Revealed
        }
    }

    private var goalBroken = false
    private var terminalCounted = false

    private var refIndex = 0
    private var refReactBids: List<BidChoice?>? = null
    private var onLine = true

    // Recovery journal: while a rollout started at [recoveryPendingMoves] is
    // in flight, every applied choice is recorded so the recovered events
    // can be prefix-aligned against the beats that already landed.
    private var recoveryPendingMoves: Int? = null
    private val appliedSinceSnapshot = mutableListOf<AppliedStep>()

    private val choiceBuffer = ChoiceList()

    /** True while applied choices still match the reference line. */
    val onReferenceLine: Boolean get() = onLine

    /** True only after ruling out every structural completion. */
    val isGoalBroken: Boolean get() = goalBroken

    /** Whether a known winning line is active; see [HappyPathState]. */
    val happyPathState: HappyPathState
        get() = when {
            onLine -> HappyPathState.Known
            recoveryPendingMoves != null -> HappyPathState.Searching
            else -> HappyPathState.OffPath
        }

    /** Index of the next unconsumed reference event (diagnostics/tests/persistence). */
    val referenceEventIndex: Int get() = refIndex

    /** Active reference line (opening trace, or the latest recovered path). */
    val currentReferenceEvents: List<RevEvent> get() = referenceEvents

    fun debugNextReference(): String = referenceEvents.getOrNull(refIndex)?.toString() ?: "exhausted"

    private val pending = inego.zungjunggame.engines.nn.PendingNeuralChoice()

    init {
        refreshFeasibility()
        if (autoAdvance) advanceToPlayerTurn()
    }

    // ------------------------------------------------------------ decisions

    private fun isPlayerDecision(choices: ChoiceList): Boolean =
        state.currentPlayer == playerSeat && !state.isTrivialPassOnlyReaction(choices)

    fun legalPlayerChoices(): List<Choice> {
        if (state.isTerminal()) return emptyList()
        val buf = state.enumerateChoicesInto(choiceBuffer)
        return if (state.currentPlayer == playerSeat) buf.asList() else emptyList()
    }

    /** Reference player choice when still on-line and legal, else null. */
    fun referenceHint(): Choice? {
        if (state.isTerminal() || !onLine) return null
        val buf = state.enumerateChoicesInto(choiceBuffer)
        if (!isPlayerDecision(buf)) return null
        val legal = buf.asList()
        // A reverse-generated line can reach the requested win before its cut.
        // Never recommend a move that commitPlayerChoice counts as a missed win.
        val hu = legal.firstOrNull { it.kind == ChoiceKind.Hu }
        if (hu != null && PracticeGoalGuard.huSatisfiesGoals(state, goals, playerSeat)) return hu
        return when (state.decisionType) {
            DecisionType.ActOnHand -> {
                val ev = referenceEvents.getOrNull(refIndex) as? ActRevEvent ?: return null
                if (ev.seat != playerSeat) return null
                canonicalize(Choice(ChoiceKind.valueOf(ev.choiceKind), ev.payload), legal)
            }
            DecisionType.ReactToDiscard -> {
                ensureReactLoaded()
                val bids = refReactBids ?: return null
                val bid = bids.getOrNull(playerSeat)
                val expected = bid?.let { Choice(ChoiceKind.valueOf(it.kind), it.payload) } ?: Choice.pass()
                canonicalize(expected, legal)
            }
        }
    }

    fun advanceToPlayerTurn() {
        var guard = 0
        while (!state.isTerminal() && guard++ < 10_000) {
            val buf = state.enumerateChoicesInto(choiceBuffer)
            if (buf.isEmpty()) break
            if (isPlayerDecision(buf)) break
            val choice = checkNotNull(opponentChoice(buf, false))
            commitApplied(choice)
        }
        if (state.isTerminal()) resolveTerminal()
    }

    /** True when the next decision is a non-trivial player decision. */
    fun isAwaitingPlayerDecision(): Boolean {
        if (state.isTerminal()) return false
        val buf = state.enumerateChoicesInto(choiceBuffer)
        if (buf.isEmpty()) return false
        return isPlayerDecision(buf)
    }

    /**
     * Applies exactly one non-human choice (including a trivial pass,
     * whoever the actor is). Returns the applied choice, or null when the
     * hand is terminal or a player decision is next.
     */
    fun stepOneNonHuman(): Choice? {
        if (state.isTerminal()) {
            resolveTerminal()
            return null
        }
        val buf = state.enumerateChoicesInto(choiceBuffer)
        if (buf.isEmpty()) return null
        if (isPlayerDecision(buf)) return null
        val choice = opponentChoice(buf, true) ?: return null
        commitApplied(choice)
        if (state.isTerminal()) resolveTerminal()
        return choice
    }

    /** Commits a player choice without stepping opponents (paced hosts). */
    fun submitPlayerChoiceStep(choice: Choice): MoveOutcome = commitPlayerChoice(choice, advance = false)

    fun submitPlayerChoice(choice: Choice): MoveOutcome = commitPlayerChoice(choice, advance = autoAdvance)

    private fun commitPlayerChoice(choice: Choice, advance: Boolean): MoveOutcome {
        if (state.isTerminal()) {
            return MoveOutcome(status, lastError, applied = false)
        }
        val buf = state.enumerateChoicesInto(choiceBuffer)
        val legal = buf.asList()
        val canonical = canonicalize(choice, legal)
            ?: throw IllegalArgumentException("illegal player choice $choice; legal=$legal")

        var error: ExerciseError? = null
        val previouslyBroken = goalBroken
        if (canonical.kind != ChoiceKind.Hu) {
            val hu = legal.firstOrNull { it.kind == ChoiceKind.Hu }
            if (hu != null && PracticeGoalGuard.huSatisfiesGoals(state, goals, playerSeat)) {
                error = ExerciseError(
                    ExerciseErrorKind.MISSED_TARGET_WIN,
                    "a target-completing Hu was available but $canonical was chosen",
                    canonical,
                )
                errorCount++
                lastError = error
            }
        }

        commitApplied(canonical)
        playerMoves++
        if (advance) {
            advanceToPlayerTurn()
        } else if (state.isTerminal()) {
            resolveTerminal()
        }
        if (!previouslyBroken && goalBroken && lastError?.kind == ExerciseErrorKind.GOAL_INVARIANT_BROKEN) {
            error = lastError
        }
        return MoveOutcome(status, error, applied = true)
    }

    // ------------------------------------------------------------ internals

    private fun canonicalize(choice: Choice, legal: List<Choice>): Choice? {
        if (choice in legal) return choice
        if (choice.kind == ChoiceKind.Hu) return legal.firstOrNull { it.kind == ChoiceKind.Hu }
        return null
    }

    private fun canonicalMatches(expected: Choice, actual: Choice): Boolean =
        expected == actual || (expected.kind == ChoiceKind.Hu && actual.kind == ChoiceKind.Hu)

    private fun ensureReactLoaded() {
        if (refReactBids != null) return
        val ev = referenceEvents.getOrNull(refIndex)
        if (ev is ReactRevEvent) refReactBids = ev.bids
    }

    val waitingForChoice get() = pending.waiting

    private fun opponentChoice(buf: ChoiceList, paced: Boolean): Choice? {
        if (state.isTrivialPassOnlyReaction(buf)) return Choice.pass()
        val legal = buf.asList()
        return when (val d = driver) {
            is GuidedWithFallback -> guidedChoice(legal)
                ?: fallbackPick(d.fallback, buf, paced)
            is LiveOpponents -> fallbackPick(d.engine, buf, paced)
        }
    }

    private fun fallbackPick(engine: PlayingEngine, buf: ChoiceList, paced: Boolean): Choice? {
        if (paced && buf.size > 1 && engine is inego.zungjunggame.engines.nn.NnPlayingEngine && engine.asynchronous)
            return pending.poll(state, engine, buf)
        val index = engine.select(state, buf).choiceIndex
        return buf[index.coerceIn(0, buf.size - 1)]
    }

    private fun guidedChoice(legal: List<Choice>): Choice? {
        if (!onLine) return null
        val actor = state.currentPlayer
        return when (state.decisionType) {
            DecisionType.ActOnHand -> {
                val ev = referenceEvents.getOrNull(refIndex) as? ActRevEvent ?: return null
                if (ev.seat != actor) return null
                canonicalize(Choice(ChoiceKind.valueOf(ev.choiceKind), ev.payload), legal)
            }
            DecisionType.ReactToDiscard -> {
                ensureReactLoaded()
                val bids = refReactBids ?: return null
                if (actor !in bids.indices) return null
                val bid = bids[actor]
                val expected = bid?.let { Choice(ChoiceKind.valueOf(it.kind), it.payload) } ?: Choice.pass()
                canonicalize(expected, legal)
            }
        }
    }

    private fun commitApplied(choice: Choice) {
        pending.clear()
        val wasReact = state.decisionType == DecisionType.ReactToDiscard
        val actor = state.currentPlayer
        if (wasReact) ensureReactLoaded()

        // Reference-line bookkeeping before the choice lands.
        if (onLine) {
            if (wasReact) {
                val bid = refReactBids?.getOrNull(actor)
                val expected = bid?.let { Choice(ChoiceKind.valueOf(it.kind), it.payload) } ?: Choice.pass()
                if (!canonicalMatches(expected, choice)) onLine = false
            } else {
                val ev = referenceEvents.getOrNull(refIndex) as? ActRevEvent
                if (ev != null && ev.seat == actor) {
                    val expected = Choice(ChoiceKind.valueOf(ev.choiceKind), ev.payload)
                    if (canonicalMatches(expected, choice)) refIndex++ else onLine = false
                } else if (ev != null) {
                    onLine = false
                }
            }
        }

        if (recoveryPendingMoves != null) {
            appliedSinceSnapshot += AppliedStep(actor, state.decisionType, choice)
        }

        // The last reactor can resolve a bid made on a previous beat.
        val previousMelds = state.players[playerSeat].meldCount
        val playerBid = when {
            actor == playerSeat -> choice
            wasReact && state.kongRobWindow && state.lastDiscarder == playerSeat -> Choice.promoteKong(state.lastDiscarded)
            wasReact && state.hasPendingReaction[playerSeat] -> state.pendingReactions[playerSeat]
            else -> null
        }
        state.applyChoice(choice)
        if (state.isTerminal()) proof = null
        else if (state.decisionType == DecisionType.ActOnHand || !wasReact || actor == playerSeat) {
            val committed = state.players[playerSeat].meldCount > previousMelds ||
                (playerBid?.kind == ChoiceKind.PromoteKong && !state.kongRobWindow)
            refreshFeasibility(if (committed) playerBid else null)
        }

        if (wasReact && refReactBids != null &&
            (state.isTerminal() || state.decisionType != DecisionType.ReactToDiscard)
        ) {
            if (referenceEvents.getOrNull(refIndex) is ReactRevEvent) refIndex++
            refReactBids = null
        }
    }

    /** A verified reference line already witnesses a solution. Otherwise restart on
     * changed public supply, never on another player's still-private reaction bid. */
    private fun refreshFeasibility(committed: Choice? = null) {
        proof = null
        if (goalBroken || state.isTerminal() || goals.patterns.isEmpty() ||
            !PatternCatalog.SUPPORTED.containsAll(goals.patterns)) return
        if (onLine && driver is GuidedWithFallback && refIndex < referenceEvents.size) return
        // The fourth tile has left our concealed hand but the promoted kong has
        // not landed yet. Wait for resolution instead of treating the tile as lost.
        if (state.kongRobWindow && state.lastDiscarder == playerSeat) return
        // Only an incompatible declaration is a player error. The public supply can
        // run out through no action of theirs, regardless of when a search finishes.
        if (committed != null && !PracticeShape(goals, SeatWinds.tileForPlayer(playerSeat, state.eastSeat))
                .accepts(state.players[playerSeat])) {
            markBroken()
            errorCount++
            lastError = ExerciseError(ExerciseErrorKind.GOAL_INVARIANT_BROKEN,
                "No target completion after declaring $committed", committed)
            return
        }
        proof = PracticeGoalSearch(state, goals, playerSeat)
        advanceFeasibility()
    }

    /** Continue a bounded slice per frame. Suspended work carries no verdict. */
    internal fun advanceFeasibility() {
        when (proof?.advance()) {
            Feasibility.Impossible -> markBroken()
            Feasibility.Possible -> proof = null
            Feasibility.Pending, null -> Unit
        }
    }

    private fun markBroken() {
        proof = null
        goalBroken = true
        clearRecoveryPending()
    }

    private fun resolveTerminal() {
        if (terminalCounted) return
        terminalCounted = true
        recoveryPendingMoves = null
        appliedSinceSnapshot.clear()
        if (state.handScore > 0) {
            val score = Scoring.computeHandScoreDetails(state)
            achievedScore = score
            val winner = state.terminalWinnerSeat()
            status = when {
                goalBroken -> ExerciseStatus.FAILED_GOAL_BROKEN
                winner == playerSeat && goals.satisfiedBy(score) -> ExerciseStatus.SOLVED
                winner == playerSeat -> ExerciseStatus.FAILED_WRONG_WIN
                else -> ExerciseStatus.FAILED_OPPONENT_WIN
            }
            if (status != ExerciseStatus.SOLVED) {
                errorCount++
                val kind = when (status) {
                    ExerciseStatus.FAILED_GOAL_BROKEN -> ExerciseErrorKind.GOAL_INVARIANT_BROKEN
                    ExerciseStatus.FAILED_WRONG_WIN -> ExerciseErrorKind.WRONG_WIN
                    else -> ExerciseErrorKind.OPPONENT_WIN
                }
                lastError = ExerciseError(kind, "terminal status $status (achieved ${score.components})", null)
            }
        } else {
            status = ExerciseStatus.FAILED_DRAW
            errorCount++
            lastError = ExerciseError(ExerciseErrorKind.DRAW, "hand exhausted without a win", null)
        }
    }

    // ------------------------------------------------------------ happy-path recovery

    /**
     * Begin a recovery search for the current [playerMoves]: clears any
     * previous journal, marks the path [HappyPathState.Searching], and
     * returns a copy of the state the rollout should simulate from (taken
     * immediately after the player's diverging move). Null — and the path
     * stays [HappyPathState.OffPath] — when the session is on-line, the goal
     * is broken, the hand is over, or this is not a guided exercise.
     */
    fun beginRecoverySnapshot(): GameState? {
        appliedSinceSnapshot.clear()
        recoveryPendingMoves = null
        if (onLine || goalBroken || status != ExerciseStatus.IN_PROGRESS) return null
        if (driver !is GuidedWithFallback) return null
        recoveryPendingMoves = playerMoves
        return state.copy()
    }

    /** Drop the pending recovery for [expectedMoves] (all pending when null). */
    fun clearRecoveryPending(expectedMoves: Int? = null) {
        if (expectedMoves == null || recoveryPendingMoves == expectedMoves) {
            recoveryPendingMoves = null
            appliedSinceSnapshot.clear()
        }
    }

    /**
     * Install a recovered winning line rolled out from the snapshot taken at
     * [expectedPlayerMoves]. Opponent beats may already have been applied
     * since that snapshot (paced stepping never blocks on the search); they
     * are prefix-aligned against [events] — the same deterministic engine
     * drives both, so every beat must match, and any mismatch aborts safely
     * with false. Stale results (the player has moved again, the goal broke,
     * or play is already on-line) are likewise rejected.
     */
    fun installRecoveredPath(expectedPlayerMoves: Int, events: List<RevEvent>): Boolean {
        if (playerMoves != expectedPlayerMoves || recoveryPendingMoves != expectedPlayerMoves) return false
        if (status != ExerciseStatus.IN_PROGRESS || goalBroken || onLine) return false

        var eventIndex = 0
        var stepIndex = 0
        while (stepIndex < appliedSinceSnapshot.size) {
            val step = appliedSinceSnapshot[stepIndex]
            val event = events.getOrNull(eventIndex) ?: return false
            when (event) {
                is ActRevEvent -> {
                    if (step.decisionType != DecisionType.ActOnHand || step.seat != event.seat) return false
                    val expected = Choice(ChoiceKind.valueOf(event.choiceKind), event.payload)
                    if (!canonicalMatches(expected, step.choice)) return false
                    eventIndex++
                    stepIndex++
                }
                is ReactRevEvent -> {
                    if (step.decisionType != DecisionType.ReactToDiscard) {
                        // The window closed before this step: consume the
                        // event and retry the step against the next one.
                        eventIndex++
                        continue
                    }
                    val bid = event.bids.getOrNull(step.seat)
                    val expected = bid?.let { Choice(ChoiceKind.valueOf(it.kind), it.payload) } ?: Choice.pass()
                    if (!canonicalMatches(expected, step.choice)) return false
                    stepIndex++
                }
            }
        }

        // Land the cursor exactly where live play has reached: mid-window
        // keeps the react event (with its bids) current; a window that
        // closed with the last journaled beat is consumed.
        val current = events.getOrNull(eventIndex) as? ReactRevEvent
        val midWindow = current != null && state.decisionType == DecisionType.ReactToDiscard
        refIndex = if (current != null && !midWindow) eventIndex + 1 else eventIndex
        refReactBids = if (midWindow) current.bids else null

        referenceEvents = events
        proof = null
        onLine = true
        recoveryPendingMoves = null
        appliedSinceSnapshot.clear()
        return true
    }

    companion object {
        /**
         * Rehydrate a previously persisted [PracticeExerciseSession] at its
         * exact mid-hand or hand-end position without replaying from the deal.
         */
        fun restore(
            deal: PracticeDeal,
            goals: PracticeGoals,
            playerSeat: Int,
            driver: PracticeOpponentDriver,
            game: GameState,
            referenceEvents: List<RevEvent>,
            refIndex: Int,
            onLine: Boolean,
            status: ExerciseStatus,
            playerMoves: Int,
            errorCount: Int,
            goalBroken: Boolean,
            targetReveal: TargetReveal,
            lastError: ExerciseError?,
            autoAdvance: Boolean = false,
        ): PracticeExerciseSession {
            val session = PracticeExerciseSession(
                deal = deal,
                goals = goals,
                playerSeat = playerSeat,
                driver = driver,
                referenceEvents = referenceEvents,
                autoAdvance = false,
            )
            session.autoAdvance = autoAdvance
            session.proof = null
            session.state = game
            session.refIndex = refIndex.coerceIn(0, referenceEvents.size)
            session.onLine = onLine
            session.status = status
            session.playerMoves = playerMoves
            session.errorCount = errorCount
            session.goalBroken = goalBroken
            session.targetReveal = targetReveal
            session.lastError = lastError
            session.terminalCounted = status != ExerciseStatus.IN_PROGRESS
            session.achievedScore = if (status != ExerciseStatus.IN_PROGRESS && game.handScore > 0) {
                Scoring.computeHandScoreDetails(game)
            } else {
                null
            }
            if (!session.terminalCounted) session.refreshFeasibility()
            return session
        }
    }
}
