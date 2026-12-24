package inego.zungjunggame.practice

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.PublicHandHistory
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engines.PlayingEngine

/**
 * Deterministic forward rollout that searches for a new happy path after
 * the player diverges from the generated reference line.
 *
 * Pure and TeaVM-safe: no threads, no IO, no ORT — the caller owns the
 * snapshot copy, the engine policy, and the [cancelled] abort predicate
 * (checked before every simulated decision, so a superseded search stops
 * at the next NN call). The simulation never touches the live session
 * state; it works on its own copy and records the continuation in the
 * same [RevEvent] format the session consumes ([ActRevEvent] per
 * act-on-hand step, one [ReactRevEvent] per reaction window, matching
 * [PracticeVerifier]'s canonical bids — including a partial first window
 * when the player diverged mid-reaction).
 *
 * Returns the recorded events only when the rollout ends in a win for
 * [playerSeat] satisfying every required goal; otherwise null (off-path).
 */
object PracticePathRecovery {

    private const val MAX_DECISIONS = 1_000

    fun recover(
        snapshot: GameState,
        goals: PracticeGoals,
        playerSeat: Int,
        engine: PlayingEngine,
        cancelled: () -> Boolean = { false },
    ): List<RevEvent>? {
        val sim = snapshot.copy()
        val events = mutableListOf<RevEvent>()
        val buffer = ChoiceList()
        var reactBids: MutableList<BidChoice?>? = null

        var guard = 0
        while (!sim.isTerminal() && guard++ < MAX_DECISIONS) {
            if (cancelled()) return null
            val buf = sim.enumerateChoicesInto(buffer)
            if (buf.isEmpty()) break
            val actor = sim.currentPlayer
            val wasReact = sim.decisionType == DecisionType.ReactToDiscard
            val trivial = sim.isTrivialPassOnlyReaction(buf)

            val choice = when {
                trivial -> Choice.pass()
                actor != playerSeat -> pick(engine, sim, buf)
                else -> playerChoice(sim, goals, playerSeat, engine, buf)
            }

            if (wasReact && reactBids == null) {
                reactBids = MutableList<BidChoice?>(4) { null }
            }
            if (wasReact && !trivial && reactBids != null) {
                reactBids[actor] = BidChoice(choice.kind.name, choice.payload)
            }

            sim.applyChoice(choice)

            if (wasReact) {
                if (sim.isTerminal() || sim.decisionType != DecisionType.ReactToDiscard) {
                    events += ReactRevEvent(reactBids!!.toList())
                    reactBids = null
                }
            } else {
                val origin = if (choice.kind == ChoiceKind.Discard) {
                    (sim.publicHistory.events.lastOrNull() as? PublicHandHistory.Event.Discard)
                        ?.origin?.name?.lowercase() ?: "unknown"
                } else {
                    "unknown"
                }
                events += ActRevEvent(actor, choice.kind.name, choice.payload, origin)
            }
        }

        if (!cancelled() && sim.isTerminal() && sim.handScore > 0 &&
            sim.terminalWinnerSeat() == playerSeat &&
            goals.satisfiedBy(Scoring.computeHandScoreDetails(sim))
        ) {
            return events
        }
        return null
    }

    /**
     * The player's simulated move: a goal-satisfying Hu immediately, else
     * the engine's pick over the goal-consistent subset — non-satisfying
     * Hu and goal-breaking exposures are filtered out (discards, passes
     * and keeps are never filtered, so the subset is non-empty in any
     * real decision; the unfiltered list is the fallback if it ever were).
     */
    private fun playerChoice(
        sim: GameState,
        goals: PracticeGoals,
        playerSeat: Int,
        engine: PlayingEngine,
        buf: ChoiceList,
    ): Choice {
        val legal = buf.asList()
        val hu = legal.firstOrNull { it.kind == ChoiceKind.Hu }
        if (hu != null && PracticeGoalGuard.huSatisfiesGoals(sim, goals, playerSeat)) return hu
        val filtered = ChoiceList()
        for (choice in legal) {
            if (choice.kind == ChoiceKind.Hu) continue
            if (PracticeGoalGuard.goalInvariantViolation(sim, goals, playerSeat, choice) != null) continue
            filtered.pushBack(choice)
        }
        return pick(engine, sim, if (filtered.isEmpty()) buf else filtered)
    }

    private fun pick(engine: PlayingEngine, sim: GameState, choices: ChoiceList): Choice {
        val index = engine.select(sim, choices).choiceIndex
        return choices[index.coerceIn(0, choices.size - 1)]
    }
}

/**
 * Non-blocking happy-path recovery, mirroring
 * [ReverseBackendProvider.PracticeGenerationRunner]: implementations run
 * the rollout off the calling (render) thread and invoke [start]'s
 * callback exactly once unless cancelled; a cancelled search may still
 * invoke its callback with null, but the host drops results whose move
 * count no longer matches. Platforms with no runner installed (TeaVM,
 * Android) simply never start a search — the HUD shows OffPath.
 */
interface PracticePathRecoveryRunner {
    fun start(
        snapshot: GameState,
        goals: PracticeGoals,
        playerSeat: Int,
        engine: PlayingEngine,
        onDone: (List<RevEvent>?) -> Unit,
    )

    /** Supersede any in-flight search; its result must not be delivered as current. */
    fun cancel()

    /** Releases worker resources. Default: no-op. */
    fun dispose() {}
}

/** Installation point for the platform [PracticePathRecoveryRunner] factory. */
object PracticePathRecoveryProvider {

    /** Creates a runner on demand; null when no backend was installed. */
    @Volatile
    var factory: (() -> PracticePathRecoveryRunner)? = null
}
