package inego.zungjunggame.practice

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.PublicHandHistory
import inego.zungjunggame.engine.ReactionContext
import inego.zungjunggame.engine.ReactionSource
import inego.zungjunggame.engine.WallMode
import inego.zungjunggame.engine.resolveReactions

/**
 * In-process replacement for Rust `zjpractice record` + `verify`
 * (replay.rs `apply`/`record`, request.rs `Phase::at` + target matching),
 * replaying candidate lines through the Kotlin engine [GameState].
 * Any violation throws [ReverseRejectedException] with a `field: message`
 * style mirroring the Rust Issue strings.
 */
object PracticeVerifier {

    data class VerifiedTrace(
        val deal: PracticeDeal,
        val events: List<RevEvent>,
        val draws: List<RevDraw>,
        val finalState: GameState,
        val cutState: GameState,
        val openingConcealed: Array<IntArray>,
    ) {
        override fun equals(other: Any?): Boolean =
            other is VerifiedTrace && deal == other.deal && events == other.events &&
                draws == other.draws &&
                openingConcealed.contentDeepEquals(other.openingConcealed)

        override fun hashCode(): Int {
            var result = deal.hashCode()
            result = 31 * result + events.hashCode()
            result = 31 * result + draws.hashCode()
            return 31 * result + openingConcealed.contentDeepHashCode()
        }
    }

    fun verify(request: PracticeRequest, line: PracticeLine, expectedDraws: List<RevDraw>): VerifiedTrace {
        val state = try {
            GameState.fromWallOrder(
                line.deal.wall, line.deal.dealer, line.deal.allowChickenHands, WallMode.PERSONAL,
            )
        } catch (error: IllegalArgumentException) {
            throw ReverseRejectedException("deal.wall: ${error.message}")
        }
        val openingConcealed = Array(4) { seat -> state.players[seat].concealed.copyOf() }
        val canonical = mutableListOf<RevEvent>()
        var drawIndex = 0
        var cutState: GameState? = if (line.cut == 0) state.copy() else null
        if (line.cut > line.events.size) throw ReverseRejectedException("cut: cut is past the end of the trace")
        for ((index, event) in line.events.withIndex()) {
            val stepNo = index + 1
            if (state.isTerminal()) {
                throw ReverseRejectedException("event $stepNo: decision after settlement")
            }
            val liveBefore = state.liveWallSize
            canonical += when (event) {
                is ActRevEvent -> applyAct(state, event, stepNo)
                is ReactRevEvent -> applyReact(state, event, stepNo)
            }
            val liveAfter = state.liveWallSize
            if (liveAfter == liveBefore - 1) {
                val produced = RevDraw(
                    seat = state.lastDrawnPlayer,
                    tile = state.lastDrawnTile,
                    kind = if (state.lastDrawWasKongSupplement) "supplement" else "ordinary",
                )
                val expected = expectedDraws.getOrNull(drawIndex)
                if (produced != expected) {
                    throw ReverseRejectedException(
                        "draw mismatch at event $stepNo: produced $produced expected $expected",
                    )
                }
                drawIndex++
            } else if (liveAfter != liveBefore) {
                throw ReverseRejectedException("event $stepNo: live wall changed by ${liveBefore - liveAfter}")
            }
            if (stepNo == line.cut) cutState = state.copy()
        }
        if (drawIndex != expectedDraws.size) {
            throw ReverseRejectedException(
                "draw mismatch: produced $drawIndex draws for ${expectedDraws.size} expected",
            )
        }
        val cut = cutState ?: throw ReverseRejectedException("cut: cut is inside the replay")
        checkTarget(request, line, cut)
        return VerifiedTrace(line.deal, canonical, expectedDraws, state, cut, openingConcealed)
    }

    private fun canonicalChoice(legal: List<Choice>, choice: Choice): Choice? {
        if (choice in legal) return choice
        if (choice.kind == ChoiceKind.Hu) return legal.firstOrNull { it.kind == ChoiceKind.Hu }
        return null
    }

    private fun applyAct(state: GameState, event: ActRevEvent, stepNo: Int): RevEvent {
        if (state.decisionType != DecisionType.ActOnHand) {
            throw ReverseRejectedException("event $stepNo event.kind: reaction window must resolve first")
        }
        if (event.seat != state.currentPlayer) {
            throw ReverseRejectedException("event $stepNo event.seat: wrong acting seat")
        }
        val requested = Choice(ChoiceKind.valueOf(event.choiceKind), event.payload)
        val choice = canonicalChoice(state.enumerateHandActions(event.seat).asList(), requested)
            ?: throw ReverseRejectedException("event $stepNo event.choice: illegal hand action $requested")
        if (choice.kind == ChoiceKind.Discard) {
            val matchesDraw = state.lastDrawnPlayer == event.seat && state.lastDrawnTile == choice.payload
            if (event.origin == "drawn" && !matchesDraw) {
                throw ReverseRejectedException("event $stepNo event.origin: discard origin conflicts with available copies")
            }
            if (event.origin == "hand" && matchesDraw &&
                state.players[event.seat].concealed[choice.payload] == 1
            ) {
                throw ReverseRejectedException("event $stepNo event.origin: discard origin conflicts with available copies")
            }
        } else if (event.origin != "unknown") {
            throw ReverseRejectedException("event $stepNo event.origin: only discards have an origin")
        }
        state.applyChoice(choice)
        if (choice.kind == ChoiceKind.Discard && event.origin != "unknown") {
            val recorded = (state.publicHistory.events.lastOrNull() as? PublicHandHistory.Event.Discard)
                ?: throw ReverseRejectedException("event $stepNo event.origin: discard not recorded")
            if (recorded.origin.name.lowercase() != event.origin) {
                throw ReverseRejectedException(
                    "event $stepNo event.origin: engine recorded ${recorded.origin.name.lowercase()} != ${event.origin}",
                )
            }
        }
        return ActRevEvent(event.seat, choice.kind.name, choice.payload, event.origin)
    }

    private fun applyReact(state: GameState, event: ReactRevEvent, stepNo: Int): RevEvent {
        val context = ReactionContext.fromState(state)
            ?: throw ReverseRejectedException("event $stepNo event.kind: no pending reaction window")
        val choices = Array(4) { Choice.pass() }
        val canonicalBids = MutableList<BidChoice?>(4) { null }
        for (seat in 0..3) {
            val bid = event.bids.getOrNull(seat)
            if (seat == context.sourceSeat) {
                if (bid != null) {
                    throw ReverseRejectedException("event $stepNo event.bids.$seat: the source cannot bid")
                }
                continue
            }
            val legal = state.enumerateReactions(context, seat).asList()
            if (bid == null) {
                if (!(legal.size == 1 && legal[0] == Choice.pass())) {
                    throw ReverseRejectedException("event $stepNo event.bids.$seat: illegal or missing bid")
                }
            } else {
                val choice = canonicalChoice(legal, Choice(ChoiceKind.valueOf(bid.kind), bid.payload))
                    ?: throw ReverseRejectedException("event $stepNo event.bids.$seat: illegal or missing bid")
                choices[seat] = choice
                canonicalBids[seat] = BidChoice(choice.kind.name, choice.payload)
            }
        }
        resolveReactions(context.sourceSeat, choices) // sanity: resolution exists before applying
        repeat(3) {
            val current = state.currentPlayer
            state.applyChoice(choices[current])
        }
        return ReactRevEvent(canonicalBids)
    }

    /** Phase at a boundary (request.rs `Phase::at`); boundary 0 is Opening. */
    fun phaseAt(state: GameState, boundaryIndex: Int): String {
        if (boundaryIndex == 0) return "opening"
        return when {
            state.isTerminal() -> "terminal"
            state.decisionType == DecisionType.ReactToDiscard ->
                if (state.kongRobWindow) "robbing_kong" else "after_discard"
            state.lastDrawWasKongSupplement -> "after_supplement"
            state.lastDrawnTile >= 0 -> "after_draw"
            state.lastDiscarder >= 0 -> "after_claim"
            else -> "act_on_hand"
        }
    }

    fun actualMelds(state: GameState, seat: Int): List<ReverseMeld> {
        val player = state.players[seat]
        return (0 until player.meldCount).map { order ->
            if (player.meldKind[order] == PlayerState.MELD_CHOW) {
                val index = player.meldValue[order]
                val first = (index / 7) * 9 + (index % 7)
                ReverseMeld(
                    kind = "chow",
                    tiles = mutableListOf(first, first + 1, first + 2),
                    claimed = player.meldClaimTile[order].takeIf { it >= 0 },
                    from = player.meldFrom[order].takeIf { it >= 0 },
                    order = order,
                )
            } else {
                val value = player.meldValue[order]
                val from = player.pungKongCalledFrom[value].takeIf { it >= 0 }
                when (player.pungsKongs[value]) {
                    PlayerState.PK_OPEN_PUNG ->
                        ReverseMeld("pung", MutableList(3) { value }, value, from, order)
                    PlayerState.PK_OPEN_KONG ->
                        ReverseMeld("kong", MutableList(4) { value }, value, from, order)
                    PlayerState.PK_CONCEALED_KONG ->
                        ReverseMeld("concealed_kong", MutableList(4) { value }, null, null, order)
                    else -> throw ReverseRejectedException("target.seats.$seat.melds: set without a kind")
                }
            }
        }
    }

    private fun meldCompatible(expected: ReverseMeld, actual: ReverseMeld): Boolean =
        expected.kind == actual.kind && expected.tiles.sorted() == actual.tiles.sorted() &&
            (expected.claimed == null || expected.claimed == actual.claimed) &&
            (expected.from == null || expected.from == actual.from) &&
            (expected.order == null || expected.order == actual.order)

    private fun covers(expected: List<ReverseMeld>, actual: List<ReverseMeld>): Boolean {
        fun rec(ei: Int, usedMask: Int): Boolean {
            if (ei == expected.size) return true
            for (ai in actual.indices) {
                if (usedMask and (1 shl ai) != 0) continue
                if (meldCompatible(expected[ei], actual[ai]) && rec(ei + 1, usedMask or (1 shl ai))) {
                    return true
                }
            }
            return false
        }
        return expected.size <= actual.size && rec(0, 0)
    }

    private fun checkTarget(request: PracticeRequest, line: PracticeLine, cut: GameState) {
        val target = request.target
        fun check(field: String, matched: Boolean, detail: String = "") {
            if (!matched) throw ReverseRejectedException("$field: verified replay does not satisfy the observation $detail")
        }
        target.dealer?.let { check("target.dealer", it == cut.eastSeat, "(want $it got ${cut.eastSeat})") }
        target.allowChickenHands?.let {
            check("target.allow_chicken_hands", it == cut.allowChickenHands)
        }
        target.actingSeat?.let {
            check("target.acting_seat", it == cut.currentPlayer, "(want $it got ${cut.currentPlayer})")
        }
        target.phase?.let {
            val actual = phaseAt(cut, line.cut)
            check("target.phase", it == actual, "(want $it got $actual)")
        }
        target.discarder?.let { discarder ->
            val context = if (cut.isTerminal()) null else ReactionContext.fromState(cut)
            val pendingSeat = (context?.source as? ReactionSource.Discard)?.seat
            check("target.discarder", pendingSeat == discarder, "(want $discarder got $pendingSeat)")
        }
        target.liveRemaining?.let { live ->
            val actual = cut.liveWallSize
            val matched = (live.exact == null || actual == live.exact) &&
                (live.min == null || actual >= live.min) &&
                (live.max == null || actual <= live.max)
            check("target.live_remaining", matched, "(got $actual)")
        }
        for ((seat, obs) in target.seats) {
            obs.concealed?.let { exact ->
                val expectedCounts = IntArray(34)
                for (tile in exact) expectedCounts[tile]++
                check(
                    "target.seats.$seat.concealed",
                    expectedCounts.contentEquals(cut.players[seat].concealed),
                )
            }
            obs.melds?.let { exactMelds ->
                val expected = exactMelds.map {
                    normalizeMeld(it.kind, it.tiles, it.claimed, it.from, it.order)
                }
                val actual = actualMelds(cut, seat)
                check(
                    "target.seats.$seat.melds.exact",
                    expected.size == actual.size && covers(expected, actual),
                    "(want $expected got $actual)",
                )
            }
        }
        if (target.history.isNotEmpty()) {
            val discardSteps = line.events.take(line.cut)
                .filterIsInstance<ActRevEvent>()
                .filter { it.choiceKind == "Discard" }
                .map { it.seat to it.payload }
            var matched = true
            var cursor = 0
            for (event in target.history) {
                var found = false
                while (cursor < discardSteps.size) {
                    if (discardSteps[cursor] == (event.seat to event.payload)) {
                        found = true
                        cursor++
                        break
                    }
                    cursor++
                }
                if (!found) {
                    matched = false
                    break
                }
            }
            check("target.history", matched)
        }
    }
}

/** JSON serializer for `zjpractice record` line inputs (replay.rs schema),
 *  so Rust can cross-check Kotlin-generated lines directly. */
object PracticeTraceSerializer {

    fun lineToJson(
        line: PracticeLine,
        seed: Long? = null,
        attempt: Int? = null,
        checksum: String? = null,
        generator: String = "reverse-transformer-v1",
    ): String {
        val sb = StringBuilder()
        sb.append("{\"deal\":").append(dealToJson(line.deal))
        sb.append(",\"events\":").append(eventsToJson(line.events))
        sb.append(",\"start\":").append(line.start)
        sb.append(",\"cut\":").append(line.cut)
        sb.append(",\"provenance\":{")
        sb.append("\"seed\":").append(seed?.toString() ?: "null")
        sb.append(",\"generator\":").append(quoted(generator))
        sb.append(",\"policies\":[null,null,null,null]")
        sb.append(",\"model_checksum\":").append(checksum?.let { quoted(it) } ?: "null")
        sb.append(",\"sampling\":")
        if (attempt != null) sb.append("{\"attempt\":").append(attempt).append("}") else sb.append("null")
        sb.append(",\"scripted_events\":[]}}")
        return sb.toString()
    }

    fun dealToJson(deal: PracticeDeal): String = buildString {
        append("{\"wall_mode\":").append(quoted(deal.wallMode))
        append(",\"wall\":[").append(deal.wall.joinToString(",")).append("]")
        append(",\"dealer\":").append(deal.dealer)
        append(",\"allow_chicken_hands\":").append(deal.allowChickenHands)
        append("}")
    }

    fun eventsToJson(events: List<RevEvent>): String =
        events.joinToString(",", "[", "]") { eventToJson(it) }

    fun eventToJson(event: RevEvent): String = when (event) {
        is ActRevEvent ->
            "{\"kind\":\"act\",\"seat\":${event.seat}," +
                "\"choice\":{\"kind\":${quoted(event.choiceKind)},\"payload\":${event.payload}}," +
                "\"origin\":${quoted(event.origin)}}"
        is ReactRevEvent ->
            "{\"kind\":\"react\",\"bids\":[" +
                event.bids.joinToString(",") { bid ->
                    if (bid == null) "null"
                    else "{\"kind\":${quoted(bid.kind)},\"payload\":${bid.payload}}"
                } + "]}"
    }

    private fun quoted(value: String): String = buildString {
        append('"')
        for (char in value) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char.code < 0x20) append("\\u" + char.code.toString(16).padStart(4, '0')) else append(char)
            }
        }
        append('"')
    }
}
