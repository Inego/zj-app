package inego.zungjunggame.practice

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.GameStateUndo
import inego.zungjunggame.engine.HandScoreDetails
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engine.SeatWinds
import inego.zungjunggame.engine.Tiles
import inego.zungjunggame.engine.WallMode
import inego.zungjunggame.engines.PlayingEngine

enum class ExerciseStatus {
    IN_PROGRESS, SOLVED, FAILED_GOAL_BROKEN, FAILED_WRONG_WIN, FAILED_OPPONENT_WIN, FAILED_DRAW,
}

enum class ExerciseErrorKind {
    GOAL_INVARIANT_BROKEN, MISSED_TARGET_WIN, WRONG_WIN, OPPONENT_WIN, DRAW,
}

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
 * Pure domain session for playing one generated exercise forward (Task 3.1).
 * Starts from the trace deal's opening state; the player acts at their
 * decision points while opponents are stepped by the configured
 * [PracticeOpponentDriver]. Every applied choice is recorded with
 * [GameState.applyChoiceWithUndo] so [undoLastPlayerMove] can rewind to the
 * previous player decision point byte-exactly (mirrors BoardController).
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

    private val referenceEvents: List<RevEvent> =
        referenceEvents.ifEmpty { (driver as? GuidedWithFallback)?.referenceEvents ?: emptyList() }

    var state: GameState = freshOpening()
        private set
    var status: ExerciseStatus = ExerciseStatus.IN_PROGRESS
        private set
    var errorCount: Int = 0
        private set
    var retryCount: Int = 0
        private set
    var playerMoves: Int = 0
        private set
    var lastError: ExerciseError? = null
        private set
    var achievedScore: HandScoreDetails? = null
        private set

    private val history = mutableListOf<GameStateUndo>()
    private val decisions = mutableListOf<Int>()
    private val decisionRefStates = mutableListOf<RefSnapshot>()
    private val brokenDecisions = mutableSetOf<Int>()
    private var goalBroken = false
    private var terminalCounted = false

    private var refIndex = 0
    private var refReactBids: List<BidChoice?>? = null
    private var onLine = true

    private val choiceBuffer = ChoiceList()

    /** True while applied choices still match the reference line. */
    val onReferenceLine: Boolean get() = onLine

    /** True when there is a player decision to undo to. */
    val canUndo: Boolean get() = decisions.isNotEmpty()

    /** True when a goal-breaking exposure is currently on the line. */
    val isGoalBroken: Boolean get() = goalBroken

    /** Index of the next unconsumed reference event (diagnostics/tests). */
    val referenceEventIndex: Int get() = refIndex

    fun debugNextReference(): String = referenceEvents.getOrNull(refIndex)?.toString() ?: "exhausted"

    private data class RefSnapshot(val refIndex: Int, val refReactBids: List<BidChoice?>?, val onLine: Boolean)

    init {
        if (autoAdvance) advanceToPlayerTurn()
    }

    private fun freshOpening(): GameState = GameState.fromWallOrder(
        deal.wall, deal.dealer, deal.allowChickenHands, WallMode.PERSONAL,
    )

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
        return when (state.decisionType) {
            DecisionType.ActOnHand -> {
                val ev = referenceEvents.getOrNull(refIndex) as? ActRevEvent
                if (ev != null && ev.seat == playerSeat) {
                    canonicalize(Choice(ChoiceKind.valueOf(ev.choiceKind), ev.payload), legal)
                } else if (ev == null) {
                    // Reference exhausted: generated traces end at the cut
                    // boundary, so the winning declaration itself is implied.
                    val hu = legal.firstOrNull { it.kind == ChoiceKind.Hu }
                    if (hu != null && huSatisfiesRequired(hu)) hu else null
                } else {
                    null
                }
            }
            DecisionType.ReactToDiscard -> {
                ensureReactLoaded()
                val bids = refReactBids
                if (bids != null) {
                    val bid = bids.getOrNull(playerSeat)
                    val expected = bid?.let { Choice(ChoiceKind.valueOf(it.kind), it.payload) } ?: Choice.pass()
                    canonicalize(expected, legal)
                } else {
                    val hu = legal.firstOrNull { it.kind == ChoiceKind.Hu }
                    if (hu != null && huSatisfiesRequired(hu)) hu else null
                }
            }
        }
    }

    fun advanceToPlayerTurn() {
        var guard = 0
        while (!state.isTerminal() && guard++ < 10_000) {
            val buf = state.enumerateChoicesInto(choiceBuffer)
            if (buf.isEmpty()) break
            if (isPlayerDecision(buf)) break
            val choice = opponentChoice(buf)
            commitApplied(choice, wasPlayerDecision = false, refBefore = null)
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
        val choice = opponentChoice(buf)
        commitApplied(choice, wasPlayerDecision = false, refBefore = null)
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
        val wasPlayerDecision = isPlayerDecision(buf)
        val refBefore = RefSnapshot(refIndex, refReactBids, onLine)

        var error: ExerciseError? = null
        goalInvariantViolation(canonical)?.let { message ->
            error = ExerciseError(ExerciseErrorKind.GOAL_INVARIANT_BROKEN, message, canonical)
            errorCount++
            lastError = error
            goalBroken = true
            brokenDecisions += history.size
        }
        if (error == null && canonical.kind != ChoiceKind.Hu) {
            val hu = legal.firstOrNull { it.kind == ChoiceKind.Hu }
            if (hu != null && huSatisfiesRequired(hu)) {
                error = ExerciseError(
                    ExerciseErrorKind.MISSED_TARGET_WIN,
                    "a target-completing Hu was available but $canonical was chosen",
                    canonical,
                )
                errorCount++
                lastError = error
            }
        }

        commitApplied(canonical, wasPlayerDecision, refBefore)
        playerMoves++
        if (advance) {
            advanceToPlayerTurn()
        } else if (state.isTerminal()) {
            resolveTerminal()
        }
        return MoveOutcome(status, error, applied = true)
    }

    fun undoLastPlayerMove(): Boolean {
        if (decisions.isEmpty()) return false
        val targetIndex = decisions.removeAt(decisions.lastIndex)
        val refSnap = decisionRefStates.removeAt(decisionRefStates.lastIndex)
        while (history.size > targetIndex) {
            state.undoChoice(history.removeAt(history.lastIndex))
        }
        brokenDecisions.removeAll { it >= targetIndex }
        goalBroken = brokenDecisions.isNotEmpty()
        refIndex = refSnap.refIndex
        refReactBids = refSnap.refReactBids
        onLine = refSnap.onLine
        retryCount++
        status = ExerciseStatus.IN_PROGRESS
        lastError = null
        achievedScore = null
        terminalCounted = false
        if (playerMoves > 0) playerMoves--
        return true
    }

    fun restartFromOpening(autoAdvance: Boolean = true) {
        this.autoAdvance = autoAdvance
        state = freshOpening()
        history.clear()
        decisions.clear()
        decisionRefStates.clear()
        brokenDecisions.clear()
        goalBroken = false
        terminalCounted = false
        refIndex = 0
        refReactBids = null
        onLine = true
        playerMoves = 0
        status = ExerciseStatus.IN_PROGRESS
        lastError = null
        achievedScore = null
        retryCount++
        if (autoAdvance) advanceToPlayerTurn()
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

    private fun opponentChoice(buf: ChoiceList): Choice {
        if (state.isTrivialPassOnlyReaction(buf)) return Choice.pass()
        val legal = buf.asList()
        return when (val d = driver) {
            is GuidedWithFallback -> guidedChoice(legal)
                ?: fallbackPick(d.fallback, buf)
            is LiveOpponents -> fallbackPick(d.engine, buf)
        }
    }

    private fun fallbackPick(engine: PlayingEngine, buf: ChoiceList): Choice {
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

    private fun commitApplied(choice: Choice, wasPlayerDecision: Boolean, refBefore: RefSnapshot?) {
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

        val delta = state.applyChoiceWithUndo(choice)
        history += delta
        if (wasPlayerDecision) {
            decisions += history.lastIndex
            decisionRefStates += refBefore ?: RefSnapshot(refIndex, refReactBids, onLine)
        }

        if (wasReact && refReactBids != null &&
            (state.isTerminal() || state.decisionType != DecisionType.ReactToDiscard)
        ) {
            if (referenceEvents.getOrNull(refIndex) is ReactRevEvent) refIndex++
            refReactBids = null
        }
    }

    private fun resolveTerminal() {
        if (terminalCounted) return
        terminalCounted = true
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

    // ------------------------------------------------------------ goal checks

    private fun huSatisfiesRequired(hu: Choice): Boolean {
        // Score the hypothetical Hu PlayerState-style rather than applying
        // it on a GameState copy (mid-reaction-window copies do not score
        // reliably). Discard wins fold the claimed tile in, mirroring
        // Scoring's claimedDiscard convention.
        val ps = state.players[playerSeat].copy()
        var claimedDiscard = -1
        var winningTile = -1
        if (state.decisionType == DecisionType.ReactToDiscard && state.lastDiscarded >= 0) {
            winningTile = state.lastDiscarded
            if (ps.concealed[winningTile] >= 4) return false
            ps.concealed[winningTile]++
            claimedDiscard = winningTile
        } else if (state.lastDrawnPlayer == playerSeat && state.lastDrawnTile >= 0) {
            winningTile = state.lastDrawnTile
        }
        val details = Scoring.computeHandScoreDetails(
            ps, playerSeat, state.eastSeat,
            allowChickenHands = false,
            claimedDiscard = claimedDiscard,
            winningTile = winningTile,
        )
        return goals.satisfiedBy(details)
    }

    /**
     * Suits committed by already-exposed melds only. Concealed tiles are
     * not commitment: an un-discarded 1m in hand must not make a Pin pung
     * look off-suit under PURE_ONE_SUIT (the 1m can still be discarded).
     */
    private fun exposedSuits(): Set<Int> {
        val ps = state.players[playerSeat]
        val suits = mutableSetOf<Int>()
        for (i in 0 until ps.meldCount) {
            val value = ps.meldValue[i]
            val tile = if (ps.meldKind[i] == PlayerState.MELD_CHOW) (value / 7) * 9 + (value % 7) else value
            if (tile < 27) suits += tile / 9
        }
        return suits
    }

    private fun goalInvariantViolation(choice: Choice): String? {
        val req = goals.patterns
        val exposureKinds = setOf(
            ChoiceKind.Chow, ChoiceKind.Pung, ChoiceKind.Kong,
            ChoiceKind.PromoteKong, ChoiceKind.ConcealedKong,
        )
        if (choice.kind !in exposureKinds) return null
        if (goals.minimumValueHonors > 0 && choice.kind != ChoiceKind.PromoteKong) {
            val ps = state.players[playerSeat]
            val seatWind = SeatWinds.tileForPlayer(playerSeat, state.eastSeat)
            fun qualifies(tile: Int) = tile == seatWind || tile in Tiles.RED..Tiles.WHITE
            val committed = ps.pungsKongs.indices.count { ps.pungsKongs[it] > 0 && qualifies(it) }
            val added = if (choice.kind != ChoiceKind.Chow && qualifies(choice.payload)) 1 else 0
            if (committed + added + (4 - ps.meldCount - 1) < goals.minimumValueHonors) {
                return "not enough sets left for the required Value Honors"
            }
        }
        val tiles = if (choice.kind == ChoiceKind.Chow) {
            listOf(choice.payload, choice.payload + 1, choice.payload + 2)
        } else {
            listOf(choice.payload)
        }
        val openExposure = choice.kind != ChoiceKind.ConcealedKong
        val concealedRequired = setOf(
            PatternIds.CONCEALED_HAND, PatternIds.SEVEN_PAIRS, PatternIds.THIRTEEN_TERMINALS,
            PatternIds.NINE_GATES, PatternIds.FOUR_CONCEALED_TRIPLETS,
        )
        if (openExposure && req.any { it in concealedRequired }) {
            return "exposing a meld (${choice.kind} ${choice.payload}) breaks a required concealed pattern"
        }
        if (choice.kind == ChoiceKind.ConcealedKong &&
            req.any { it == PatternIds.SEVEN_PAIRS || it == PatternIds.THIRTEEN_TERMINALS || it == PatternIds.NINE_GATES }
        ) {
            return "declaring a concealed kong breaks the required irregular pattern"
        }
        if (choice.kind == ChoiceKind.Chow &&
            req.any {
                it == PatternIds.ALL_TRIPLETS || it == PatternIds.ALL_HONORS ||
                    it == PatternIds.MIXED_GREATER_TERMINALS || it == PatternIds.PURE_GREATER_TERMINALS
            }
        ) {
            return "claiming a chow breaks a required triplet/pung-shaped pattern"
        }
        if (choice.kind == ChoiceKind.Pung || choice.kind == ChoiceKind.Kong ||
            choice.kind == ChoiceKind.PromoteKong || choice.kind == ChoiceKind.ConcealedKong
        ) {
            if (PatternIds.ALL_SEQUENCES in req) {
                return "exposing a pung/kong breaks ALL_SEQUENCES"
            }
        }
        if (PatternIds.NO_TERMINALS in req && tiles.any { Tiles.isTerminalOrHonor(it) }) {
            return "exposing a terminal/honor meld breaks NO_TERMINALS"
        }
        // Suit commitment comes only from already-exposed melds (see
        // exposedSuits): with none exposed, any single-suit exposure sets
        // the direction and is legal; PURE additionally forbids honors.
        val committedSuits = exposedSuits()
        if (PatternIds.PURE_ONE_SUIT in req &&
            tiles.any { it >= 27 || (committedSuits.isNotEmpty() && it / 9 !in committedSuits) }
        ) {
            return "exposing an off-suit/honor meld breaks PURE_ONE_SUIT"
        }
        if (PatternIds.MIXED_ONE_SUIT in req && committedSuits.isNotEmpty() &&
            tiles.any { it < 27 && it / 9 !in committedSuits }
        ) {
            return "exposing a second-suit meld breaks MIXED_ONE_SUIT"
        }
        return null
    }
}
