package inego.zungjunggame.engines.nn

import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.Deficiency
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.engine.PublicHandHistory

/** V3 feature schema 3 (136 x 34), matching zj-rules/src/nn_features_v3.rs. */
internal object V3PolicyFeatures {
    const val EXTRA_CHANNELS = 40
    const val CHANNELS = V2PolicyFeatures.CHANNELS + EXTRA_CHANNELS
    private const val TILES = NUM_TILE_TYPES
    const val SIZE = CHANNELS * TILES
    private val OPEN_CHOW_CHANNELS = intArrayOf(7, 18, 34, 50)

    fun encode(state: GameState, choices: ChoiceList): FloatArray {
        val out = FloatArray(SIZE)
        val baseV2 = V2PolicyFeatures.encode(state, choices)
        baseV2.copyInto(out)

        // Schema 3: center-anchor open chows on chowStart + 1 (middle tile) for exact rank-mirror symmetry.
        for (channel in OPEN_CHOW_CHANNELS) {
            val base = channel * TILES
            for (suit in 0 until 3) {
                val s = base + suit * 9
                out[s + 8] = 0f
                for (r in 7 downTo 1) {
                    out[s + r] = out[s + r - 1]
                }
                out[s] = 0f
            }
        }

        val seat = state.currentPlayer
        val events = state.publicHistory.events
        val lastEvent = events.lastOrNull() as? PublicHandHistory.Event.Discard
        val pendingUnresolved = state.decisionType == DecisionType.ReactToDiscard &&
            !state.kongRobWindow &&
            lastEvent != null &&
            lastEvent.seat == state.lastDiscarder &&
            lastEvent.tile == state.lastDiscarded
        val resolvedLen = if (pendingUnresolved) (events.size - 1).coerceAtLeast(0) else events.size

        val tsumogiriStreak = IntArray(NUM_PLAYERS)
        val turnsSinceTedashi = IntArray(NUM_PLAYERS)
        val totalDiscards = IntArray(NUM_PLAYERS)
        val tedashiDiscards = IntArray(NUM_PLAYERS)
        val firstOpen = IntArray(NUM_PLAYERS)
        val lastOpen = IntArray(NUM_PLAYERS)
        val lastHandChangeOrd = IntArray(NUM_PLAYERS)
        val awaitingPostMeld = BooleanArray(NUM_PLAYERS)

        val tedashiTile = Array(NUM_PLAYERS) { IntArray(TILES) }
        val tsumogiriTile = Array(NUM_PLAYERS) { IntArray(TILES) }
        val postMeldDiscard = Array(NUM_PLAYERS) { BooleanArray(TILES) }
        val lastOrd = Array(NUM_PLAYERS) { IntArray(TILES) }
        val secondLastOrd = Array(NUM_PLAYERS) { IntArray(TILES) }

        val latestOtherResolvedOrd = Array(NUM_PLAYERS) { IntArray(TILES) }
        val latestGlobalResolvedOrd = IntArray(TILES)

        events.forEachIndexed { index, event ->
            val ordinal = (index + 1).coerceAtMost(255)
            when (event) {
                is PublicHandHistory.Event.Discard -> {
                    val p = event.seat
                    val t = event.tile
                    totalDiscards[p]++
                    secondLastOrd[p][t] = lastOrd[p][t]
                    lastOrd[p][t] = ordinal
                    when (event.origin) {
                        PublicHandHistory.DiscardOrigin.Drawn -> {
                            tsumogiriStreak[p]++
                            turnsSinceTedashi[p]++
                            tsumogiriTile[p][t] = (tsumogiriTile[p][t] + 1).coerceAtMost(255)
                        }
                        PublicHandHistory.DiscardOrigin.Hand -> {
                            tsumogiriStreak[p] = 0
                            turnsSinceTedashi[p] = 0
                            tedashiDiscards[p]++
                            tedashiTile[p][t] = (tedashiTile[p][t] + 1).coerceAtMost(255)
                            lastHandChangeOrd[p] = ordinal
                        }
                        PublicHandHistory.DiscardOrigin.Unknown -> {
                            tsumogiriStreak[p] = 0
                            turnsSinceTedashi[p]++
                        }
                    }
                    if (awaitingPostMeld[p]) {
                        postMeldDiscard[p][t] = true
                        awaitingPostMeld[p] = false
                    }
                    if (index < resolvedLen) {
                        latestGlobalResolvedOrd[t] = ordinal
                        for (other in 0 until NUM_PLAYERS) {
                            if (other != p) latestOtherResolvedOrd[other][t] = ordinal
                        }
                    }
                }
                is PublicHandHistory.Event.Meld -> {
                    if (!event.concealed) {
                        val p = event.seat
                        if (firstOpen[p] == 0) firstOpen[p] = ordinal
                        lastOpen[p] = ordinal
                        lastHandChangeOrd[p] = ordinal
                        tsumogiriStreak[p] = 0
                        turnsSinceTedashi[p] = 0
                        awaitingPostMeld[p] = true
                    }
                }
            }
        }

        fun set(channel: Int, tile: Int, value: Int) {
            out[channel * TILES + tile] = value * (1f / 255f)
        }

        fun fill(channel: Int, value: Int) {
            out.fill(value * (1f / 255f), channel * TILES, (channel + 1) * TILES)
        }

        fun flag(channel: Int, tile: Int, enabled: Boolean) {
            if (enabled) set(channel, tile, 255)
        }

        var totalOppMelds = 0
        for (relative in 1 until NUM_PLAYERS) {
            val player = (seat + relative) % NUM_PLAYERS
            totalOppMelds += Deficiency.countExposedMelds(state.players[player])
            val base = V2PolicyFeatures.CHANNELS + (relative - 1) * 12
            fill(base, scale(tsumogiriStreak[player], 12))
            fill(base + 1, scale(turnsSinceTedashi[player], 18))
            fill(base + 2, scale(totalDiscards[player], 24))
            fill(base + 3, scale(tedashiDiscards[player], 24))
            fill(base + 4, firstOpen[player])
            fill(base + 5, lastOpen[player])
            for (tile in 0 until TILES) {
                set(base + 6, tile, scale(tedashiTile[player][tile], 4))
                set(base + 7, tile, scale(tsumogiriTile[player][tile], 4))
                flag(base + 8, tile, postMeldDiscard[player][tile])
                flag(
                    base + 9,
                    tile,
                    lastHandChangeOrd[player] > 0 && latestOtherResolvedOrd[player][tile] > lastHandChangeOrd[player],
                )
                flag(
                    base + 10,
                    tile,
                    lastOpen[player] > 0 && latestOtherResolvedOrd[player][tile] > lastOpen[player],
                )
                set(base + 11, tile, secondLastOrd[player][tile])
            }
        }

        val tableBase = V2PolicyFeatures.CHANNELS + 36
        fill(tableBase, events.size.coerceAtMost(255))
        fill(tableBase + 1, scale(totalOppMelds, 12))
        for (tile in 0 until TILES) {
            set(tableBase + 2, tile, latestGlobalResolvedOrd[tile])
            set(tableBase + 3, tile, scale(tedashiTile[seat][tile], 4))
        }

        return out
    }

    private fun scale(value: Int, max: Int): Int = (255 * value.coerceAtMost(max) + max / 2) / max
}
