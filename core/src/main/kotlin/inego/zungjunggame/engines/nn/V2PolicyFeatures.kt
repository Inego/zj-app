package inego.zungjunggame.engines.nn

import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.Deficiency
import inego.zungjunggame.engine.DeficiencyFast
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.HuCheck
import inego.zungjunggame.engine.INITIAL_DECISION_LIVE_WALL_SIZE
import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.PublicHandHistory
import inego.zungjunggame.engine.isRealSeat
import kotlin.math.ln1p
import kotlin.math.roundToInt

/** V2 feature schema 1, matching zj-rules/src/nn_features_v2.rs. */
internal object V2PolicyFeatures {
    const val CHANNELS = 96
    private const val TILES = NUM_TILE_TYPES
    const val SIZE = CHANNELS * TILES

    fun encode(state: GameState, choices: ChoiceList): FloatArray {
        val seat = state.currentPlayer
        val hand = state.players[seat]
        val reacting = state.decisionType == DecisionType.ReactToDiscard
        val ownDraw = if (state.lastDrawnPlayer == seat) state.lastDrawnTile else -1
        val kongPrompt = choices.firstOrNull { it.kind == ChoiceKind.ConcealedKong }?.tile() ?: -1
        val target = if (reacting) state.lastDiscarded else if (kongPrompt >= 0) kongPrompt else ownDraw

        val planes = Planes()
        val table = PublicTable(state, seat)
        val melds = Deficiency.countOpenMelds(hand)
        for (tile in 0 until TILES) {
            for (copies in 1..4) {
                planes.flag(copies - 1, tile, hand.concealed[tile] >= copies)
                planes.flag(11 + copies, tile, table.unseen[tile] >= copies)
            }
            val set = hand.pungsKongs[tile]
            planes.flag(4, tile, set == PlayerState.PK_OPEN_PUNG)
            planes.flag(5, tile, set == PlayerState.PK_OPEN_KONG)
            planes.flag(6, tile, set == PlayerState.PK_CONCEALED_KONG)
            planes.flag(10, tile, !reacting && state.declinedConcealedKong[tile])
            val entry = table.history[seat][tile]
            planes.set(64, tile, scale(table.discardsAndClaims(seat, tile), 4))
            planes.set(65, tile, entry.last)
            entry.origin?.let { planes.flag(66 + it.ordinal, tile, true) }
            planes.set(69, tile, scale(table.claimedAway[seat][tile], 4))
        }
        hand.openChows.forEachIndexed { index, count -> planes.set(7, chowStart(index), scale(count, 4)) }
        planes.flag(8, state.seatWindTile(seat), true)
        planes.fill(9, scale(melds, 4))
        if (ownDraw >= 0) planes.flag(11, ownDraw, true)
        planes.fill(95, scale(Deficiency.countExposedMelds(hand), 4))

        for (relative in 1 until NUM_PLAYERS) {
            encodeOpponent(planes, state, table, (seat + relative) % NUM_PLAYERS, 16 * relative)
        }
        planes.globalFlag(70, reacting)
        planes.globalFlag(71, state.kongRobWindow)
        planes.globalFlag(72, kongPrompt >= 0)
        if (target >= 0) planes.flag(73, target, true)
        if (reacting && state.lastDiscarder >= 0) {
            val relative = (state.lastDiscarder + NUM_PLAYERS - seat) % NUM_PLAYERS
            if (relative > 0) planes.globalFlag(73 + relative, true)
            if (!state.kongRobWindow && state.lastDiscarded >= 0) {
                val last = state.publicHistory.events.lastOrNull() as? PublicHandHistory.Event.Discard
                val origin = last?.takeIf { it.seat == state.lastDiscarder && it.tile == state.lastDiscarded }
                    ?.origin ?: PublicHandHistory.DiscardOrigin.Unknown
                planes.globalFlag(83 + origin.ordinal, true)
            }
        }
        planes.fill(77, scale(state.liveWallSize, INITIAL_DECISION_LIVE_WALL_SIZE))
        planes.globalFlag(78, !reacting && state.liveWallSize == 0 && state.lastDrawnPlayer == seat)
        planes.globalFlag(
            79, reacting && !state.kongRobWindow && state.liveWallSize == 0 &&
                state.lastDiscarded >= 0 && state.seabedPlayer >= 0 && state.lastDiscarder == state.seabedPlayer,
        )
        planes.globalFlag(80, !reacting && state.lastDrawWasKongSupplement)
        planes.globalFlag(81, state.allowChickenHands)
        planes.globalFlag(82, state.publicHistory.complete)
        for (choice in choices) {
            if (choice.kind == ChoiceKind.Hu) {
                val value = (255 * ln1p(choice.huScore() / 20.0) / ln1p(24.0)).roundToInt()
                planes.fill(93, value.coerceIn(0, 255))
            }
        }
        encodeHandAnalysis(planes, hand, melds, table.unseen, choices, reacting)
        return planes.values
    }

    private fun encodeOpponent(planes: Planes, state: GameState, table: PublicTable, seat: Int, base: Int) {
        val player = state.players[seat]
        val chowMembers = IntArray(TILES)
        player.openChows.forEachIndexed { index, count ->
            val start = chowStart(index)
            planes.set(base + 2, start, scale(count, 4))
            for (tile in start..start + 2) chowMembers[tile] += count
        }
        planes.fill(base + 3, scale(player.pungsKongs.count { it == PlayerState.PK_CONCEALED_KONG }, 4))
        planes.flag(base + 4, state.seatWindTile(seat), true)
        for (tile in 0 until TILES) {
            val entry = table.history[seat][tile]
            val set = player.pungsKongs[tile]
            planes.flag(base, tile, set == PlayerState.PK_OPEN_PUNG)
            planes.flag(base + 1, tile, set == PlayerState.PK_OPEN_KONG)
            planes.set(base + 5, tile, scale(table.discardsAndClaims(seat, tile), 4))
            planes.set(base + 6, tile, entry.first)
            planes.set(base + 7, tile, entry.last)
            entry.origin?.let { planes.flag(base + 8 + it.ordinal, tile, true) }
            planes.set(base + 11, tile, scale(table.claimedAway[seat][tile], 4))
            planes.flag(base + 12, tile, entry.recent)
            planes.flag(base + 13, tile, table.lastOpen[seat] > 0 && entry.last > table.lastOpen[seat])
            planes.set(base + 14, tile, scale(chowMembers[tile], 4))
            planes.set(base + 15, tile, scale(table.claimed[seat][tile], 4))
        }
    }

    private fun encodeHandAnalysis(
        planes: Planes,
        hand: PlayerState,
        melds: Int,
        unseen: IntArray,
        choices: ChoiceList,
        reacting: Boolean,
    ) {
        val legal = choices.filter { it.kind == ChoiceKind.Discard }
        val current = if (legal.isEmpty()) {
            DeficiencyFast.handDeficiencyFast(hand, melds).coerceAtLeast(0)
        } else {
            val deficiency = IntArray(TILES)
            val context = DeficiencyFast.DiscardContext()
            DeficiencyFast.discardDeficienciesFast(hand, melds, deficiency, context)
            val minimum = legal.minOf { deficiency[it.tile()].coerceAtLeast(0) }
            for (choice in legal) {
                val tile = choice.tile()
                val next = deficiency[tile].coerceAtLeast(0)
                val improving = DeficiencyFast.acceptanceCountAfterDiscard(context, tile, unseen, next)
                planes.set(87, tile, scale(next, 8))
                planes.flag(88, tile, next == minimum)
                planes.set(89, tile, scale(improving, 136))
                planes.flag(94, tile, true)
            }
            minimum
        }
        if (reacting) {
            val waits = HuCheck.winningWaitMask(hand.concealed, IntArray(TILES) { 4 }, 4 - melds, melds == 0)
            for (tile in 0 until TILES) planes.flag(90, tile, waits and (1L shl tile) != 0L)
        }
        planes.fill(86, scale(current, 8))
        planes.globalFlag(91, current == 0)
        planes.globalFlag(92, current == 1)
    }

    private class RiverTile {
        var first = 0
        var last = 0
        var origin: PublicHandHistory.DiscardOrigin? = null
        var recent = false
    }

    private class PublicTable(state: GameState, seat: Int) {
        private val rivers = Array(NUM_PLAYERS) { IntArray(TILES) }
        val claimedAway = Array(NUM_PLAYERS) { IntArray(TILES) }
        val claimed = Array(NUM_PLAYERS) { IntArray(TILES) }
        val history = Array(NUM_PLAYERS) { Array(TILES) { RiverTile() } }
        val lastOpen = IntArray(NUM_PLAYERS)
        val unseen = IntArray(TILES) { 4 - state.players[seat].concealed[it] }

        init {
            for ((player, hand) in state.players.withIndex()) {
                for (tile in state.discards[player]) {
                    rivers[player][tile]++
                    unseen[tile]--
                }
                hand.openChows.forEachIndexed { index, count ->
                    val start = chowStart(index)
                    for (tile in start..start + 2) unseen[tile] -= count
                }
                for ((tile, set) in hand.pungsKongs.withIndex()) {
                    if (set == PlayerState.PK_OPEN_PUNG) unseen[tile] -= 3
                    if (set == PlayerState.PK_OPEN_KONG || (seat == player && set == PlayerState.PK_CONCEALED_KONG)) {
                        unseen[tile] -= 4
                    }
                }
                for (slot in 0 until hand.meldCount) {
                    val chow = hand.meldKind[slot] == PlayerState.MELD_CHOW
                    val tile = if (chow) hand.meldClaimTile[slot] else hand.meldValue[slot]
                    if (tile !in 0 until TILES) continue
                    val source = if (chow) hand.meldFrom[slot] else hand.pungKongCalledFrom[tile]
                    if (!source.isRealSeat()) continue
                    claimedAway[source][tile]++
                    claimed[player][tile]++
                }
            }
            val pending = state.lastDiscarded
            if (state.decisionType == DecisionType.ReactToDiscard && pending in 0 until TILES) {
                unseen[pending]--
                if (!state.kongRobWindow && state.lastDiscarder >= 0) rivers[state.lastDiscarder][pending]++
            }
            for (tile in 0 until TILES) unseen[tile] = unseen[tile].coerceAtLeast(0)

            val recentCount = IntArray(NUM_PLAYERS)
            state.publicHistory.events.forEachIndexed { index, event ->
                val ordinal = index + 1
                when (event) {
                    is PublicHandHistory.Event.Discard -> {
                        val entry = history[event.seat][event.tile]
                        if (entry.first == 0) entry.first = ordinal
                        entry.last = ordinal
                        entry.origin = event.origin
                    }
                    is PublicHandHistory.Event.Meld -> if (!event.concealed) lastOpen[event.seat] = ordinal
                }
            }
            for (event in state.publicHistory.events.asReversed()) {
                if (event is PublicHandHistory.Event.Discard && recentCount[event.seat]++ < 3) {
                    history[event.seat][event.tile].recent = true
                }
            }
        }

        fun discardsAndClaims(seat: Int, tile: Int): Int = rivers[seat][tile] + claimedAway[seat][tile]
    }

    private class Planes {
        val values = FloatArray(SIZE)

        fun set(channel: Int, tile: Int, value: Int) {
            values[channel * TILES + tile] = value * (1f / 255f)
        }

        fun fill(channel: Int, value: Int) {
            values.fill(value * (1f / 255f), channel * TILES, (channel + 1) * TILES)
        }

        fun flag(channel: Int, tile: Int, value: Boolean) {
            if (value) set(channel, tile, 255)
        }

        fun globalFlag(channel: Int, value: Boolean) {
            if (value) fill(channel, 255)
        }
    }

    private fun chowStart(index: Int): Int = (index / 7) * 9 + index % 7

    private fun scale(value: Int, max: Int): Int = (255 * value.coerceAtMost(max) + max / 2) / max
}
