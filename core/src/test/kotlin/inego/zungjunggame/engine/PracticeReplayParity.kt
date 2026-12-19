
package inego.zungjunggame.engine

import com.badlogic.gdx.utils.JsonReader
import com.badlogic.gdx.utils.JsonValue
import inego.zungjunggame.persist.LocalGameConfigKey
import inego.zungjunggame.persist.SessionSnapshot
import inego.zungjunggame.persist.SessionSnapshotKey
import inego.zungjunggame.persist.SessionSnapshotSchema
import inego.zungjunggame.session.DealResult
import inego.zungjunggame.session.GameSession
import inego.zungjunggame.state.DefaultStateStore
import inego.zungjunggame.state.InMemoryStateBackend
import inego.zungjunggame.state.MigrationResult
import inego.zungjunggame.state.StateSlot
import java.io.File
import java.nio.ByteBuffer

/** Runs the frozen Rust practice traces through the local game and save APIs. */
object PracticeReplayParity {
    @JvmStatic
    fun main(args: Array<String>) {
        val traces = requireNotNull(File(args.single()).listFiles { file -> file.name.endsWith(".trace.json") })
        check(traces.isNotEmpty())
        for (file in traces.sortedBy { it.name }) {
            try {
                verify(JsonReader().parse(file.readText()))
            } catch (failure: IllegalStateException) {
                error(file.name + " | " + failure.message)
            }
            println("Verified " + file.name)
        }
    }

    private fun verify(trace: JsonValue) {
        check(trace.getInt("version") == 1)
        val deal = trace["deal"]
        val wall = deal["wall"].asIntArray()
        val mode = WallMode.valueOf(deal.getString("wall_mode").uppercase())
        val dealer = deal.getInt("dealer")
        val opening = GameState.fromWallOrder(wall, dealer, deal.getBoolean("allow_chicken_hands"), mode)
        val openingCounts = Array(NUM_PLAYERS) { IntArray(NUM_TILE_TYPES) }
        for (draw in trace["opening"]) openingCounts[draw.getInt("seat")][draw.getInt("tile")]++
        for (seat in 0 until NUM_PLAYERS) {
            check(opening.players[seat].concealed.contentEquals(openingCounts[seat])) { "opening seat " + seat }
        }
        check(opening.liveWallSize == 69 && opening.currentPlayer == dealer && opening.wallMode == mode)
        val steps = trace["steps"].toList()
        val savedStates = mutableListOf(encode(opening))
        var state = opening.copy()
        for ((index, step) in steps.withIndex()) {
            at(index + 1) {
                val before = savedStates.last()
                val undo = transition(state, step)
                val after = encode(state)
                undo.asReversed().forEach(state::undoChoice)
                check(encode(state).contentEquals(before)) { "undo changed the saved state" }
                transition(state, step)
                check(encode(state).contentEquals(after)) { "redo diverged from the first execution" }
                val restored = decode(after)
                check(encode(restored).contentEquals(after)) { "save/restore changed the state" }
                state = restored
                savedStates += after
            }
        }
        check(encode(opening).contentEquals(savedStates.first())) { "playing a copy changed the opening" }

        val cut = trace.getInt("cut")
        val store = DefaultStateStore(InMemoryStateBackend())
        val session = GameSession(StateSlot(store, SessionSnapshotKey), StateSlot(store, LocalGameConfigKey))
        val retry = requireNotNull(SessionSnapshotSchema.decode(savedStates[cut]))
        session.applySnapshot(retry)
        val resumed = requireNotNull(session.state)
        if (!resumed.isTerminal()) {
            check(session.replayHand() is DealResult.Dealt)
            check(encode(requireNotNull(session.state)).contentEquals(savedStates.first())) { "replay from deal differs" }
        }
        for (index in cut until steps.size) {
            at(index + 1) {
                transition(resumed, steps[index])
                check(encode(resumed).contentEquals(savedStates[index + 1])) { "retry from cut diverged" }
            }
        }
        val untaggedCut = if (mode == WallMode.SHARED) restoreLegacy(savedStates[cut]) else null
        if (untaggedCut != null) {
            check(untaggedCut.wallMode == WallMode.SHARED)
            for (index in cut until steps.size) {
                at(index + 1) {
                    transition(untaggedCut, steps[index])
                    check(encode(untaggedCut).contentEquals(savedStates[index + 1])) { "legacy shared resume diverged" }
                }
            }
        }
        val win = trace["win"]
        check(state.isTerminal() == trace.getBoolean("terminal")) { "terminal state differs" }
        if (win.isNull) {
            check(state.handScore == 0)
        } else {
            check(state.isTerminal() && state.terminalWinnerSeat() == win.getInt("seat"))
            check(state.computeScoreDeltas().contentEquals(win["deltas"].asIntArray()))
            val source = when {
                state.kongRobWindow -> "robbing_kong"
                state.terminalDiscarderSeat() >= 0 -> "discard"
                else -> "self_draw"
            }
            check(source == win.getString("source"))
            check(state.terminalDiscarderSeat() == if (win["from"].isNull) -1 else win.getInt("from"))
            val tile = when {
                source != "self_draw" -> state.lastDiscarded
                state.lastDrawnTile >= 0 -> state.lastDrawnTile
                else -> trace["opening"].last().getInt("tile")
            }
            check(tile == win.getInt("tile"))
            val details = Scoring.computeHandScoreDetails(state)
            check(details.totalScore == win["score"].getInt("total_score"))
            check(details.uncappedTotal == win["score"].getInt("uncapped_total"))
            check(details.components.map { it.id to it.points }.sortedBy { it.first } ==
                win["score"]["components"].map { it.getString("id") to it.getInt("points") }.sortedBy { it.first })
        }
    }

    private fun transition(state: GameState, step: JsonValue): List<GameStateUndo> {
        val before = state.liveWallSize
        val cursorBefore = state.drawWall.snapshot()
        val event = step["event"]
        val undo = when (event.getString("kind")) {
            "act" -> {
                val seat = event.getInt("seat")
                val choice = choice(event["choice"])
                check(state.decisionType == DecisionType.ActOnHand && state.currentPlayer == seat)
                check(choice in state.enumerateHandActions(seat)) { "illegal hand action " + choice }
                val undo = state.applyChoiceWithUndo(choice)
                if (choice.kind == ChoiceKind.Discard && event.getString("origin") != "unknown") {
                    val discard = state.publicHistory.events.last() as PublicHandHistory.Event.Discard
                    check(discard.origin.name.lowercase() == event.getString("origin")) { "discard origin differs" }
                }
                listOf(undo)
            }
            "react" -> collectBids(state, event, step["window"])
            else -> error("unknown transition kind")
        }
        val draws = if (step["draw"].isNull) 0 else 1
        check(state.liveWallSize == before - draws && state.liveWallSize == step.getInt("live_remaining")) {
            "live wall count differs"
        }
        if (draws == 1) {
            val draw = step["draw"]
            check(state.lastDrawnPlayer == draw.getInt("seat")) { "draw recipient differs" }
            check(state.lastDrawnTile == draw.getInt("tile")) { "draw tile differs" }
            check(state.lastDrawWasKongSupplement == (draw.getString("kind") == "supplement")) {
                "draw kind differs"
            }
            val slot = if (cursorBefore == null) LIVE_WALL_DRAWABLE_SIZE - before else {
                val cursor = requireNotNull(state.drawWall.snapshot())
                val changes = cursor.front.indices.flatMap { seat ->
                    val removed = mutableListOf<Int>()
                    if (cursor.front[seat] != cursorBefore.front[seat]) {
                        check(cursor.front[seat] == cursorBefore.front[seat] + 1)
                        removed += cursorBefore.front[seat]
                    }
                    if (cursor.back[seat] != cursorBefore.back[seat]) {
                        check(cursor.back[seat] == cursorBefore.back[seat] - 1)
                        removed += cursor.back[seat]
                    }
                    removed
                }
                check(changes.size == 1) { "expected one quarter cursor change" }
                changes.single()
            }
            check(slot == step.getInt("wall_slot")) { "original wall slot differs" }
        }
        return undo
    }

    private fun collectBids(state: GameState, event: JsonValue, window: JsonValue): List<GameStateUndo> {
        val context = requireNotNull(ReactionContext.fromState(state))
        val expected = window["context"]
        val source = expected["source"].child
        check(context.sourceSeat == source.getInt("seat") && context.tile == source.getInt("tile"))
        check(context.kongRobWindow == expected.getBoolean("kong_rob_window"))
        check((context.source is ReactionSource.PromotedKong) == (source.name == "PromotedKong"))
        check(context.lastDrawWasKongSupplement == expected.getBoolean("last_draw_was_kong_supplement"))
        check(context.liveWallSize == expected.getInt("live_wall_size"))
        val bids = Array(NUM_PLAYERS) { seat ->
            val bid = event["bids"][seat]
            val legal = state.enumerateReactions(context, seat)
            if (bid.isNull) {
                check(legal.asList() == listOf(Choice.pass()))
                Choice.pass()
            } else {
                check(seat != context.sourceSeat)
                choice(bid).also { check(it in legal) }
            }
        }
        when (val result = resolveReactions(context.sourceSeat, bids)) {
            ReactionResolution.AllPass -> check(window["resolution"].asString() == "AllPass")
            is ReactionResolution.Winning -> {
                val winner = window["resolution"]["Winning"]
                check(result.seat == winner.getInt("seat") && result.choice == choice(winner["choice"]))
            }
        }
        return List(NUM_PLAYERS - 1) { state.applyChoiceWithUndo(bids[state.currentPlayer]) }
    }

    private fun choice(value: JsonValue) = Choice(ChoiceKind.valueOf(value.getString("kind")), value.getInt("payload"))

    private fun encode(state: GameState): ByteArray = SessionSnapshotSchema.encode(
        SessionSnapshot(emptyList(), state, (state.eastSeat + 1) % NUM_PLAYERS, false, 42L),
    )

    private fun decode(bytes: ByteArray): GameState = requireNotNull(SessionSnapshotSchema.decode(bytes)).game

    private fun restoreLegacy(bytes: ByteArray): GameState {
        // Version 11 has the same payload up to the absent version-12 wall tag.
        val untagged = bytes.copyOf(bytes.size - 1)
        ByteBuffer.wrap(untagged).putInt(4, 11)
        val migration = SessionSnapshotSchema.migrations.last().migrate(11, untagged) as MigrationResult.Migrated
        return decode(migration.bytes)
    }

    private inline fun at(event: Int, block: () -> Unit) {
        try {
            block()
        } catch (failure: Exception) {
            throw IllegalStateException("event " + event + " | " + failure.message, failure)
        }
    }
}
