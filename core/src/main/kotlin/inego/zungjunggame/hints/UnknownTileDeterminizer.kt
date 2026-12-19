package inego.zungjunggame.hints

import inego.zungjunggame.engine.DEAD_WALL_SIZE
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.engine.WALL_SIZE
import kotlin.random.Random

/**
 * Imperfect-information determinization for Monte Carlo playouts.
 *
 * From [observerSeat]'s view, tiles in other players' closed hands and in the
 * remaining live + dead wall are unknown. This shuffles that multiset and
 * rewrites those slots in place. Public info (observer hand, open melds,
 * rivers, pending discard) is preserved. [GameState.unknownTileCountsByPlayer]
 * is rebuilt for each sampled opponent.
 *
 * Reuses an internal tile pool to avoid per-call allocations.
 */
class UnknownTileDeterminizer {
    /** Enough for all remaining wall slots + three closed hands. */
    private val pool = IntArray(WALL_SIZE)
    private val handSizes = IntArray(NUM_PLAYERS)

    /**
     * Shuffle unknown tiles into [state] in place.
     * [state] must already be a working copy (not the live table state).
     */
    fun determinize(state: GameState, observerSeat: Int, rng: Random) {
        require(observerSeat in 0 until NUM_PLAYERS)

        // Canonical order makes a seeded sample independent of hidden allocation.
        val unknown = state.unknownTileCountsByPlayer[observerSeat]
        var poolSize = 0
        for (t in unknown.indices) repeat(unknown[t]) { pool[poolSize++] = t }
        for (p in 0 until NUM_PLAYERS) {
            handSizes[p] = if (p == observerSeat) 0 else state.players[p].concealed.sum()
        }
        require(poolSize == handSizes.sum() + state.liveWallSize + DEAD_WALL_SIZE)

        // Fisher–Yates
        for (i in poolSize - 1 downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = pool[i]
            pool[i] = pool[j]
            pool[j] = tmp
        }

        var idx = 0
        for (p in 0 until NUM_PLAYERS) {
            if (p == observerSeat) continue
            val ps = state.players[p]
            ps.concealed.fill(0)
            val n = handSizes[p]
            for (k in 0 until n) {
                ps.concealed[pool[idx++]]++
            }
            for (t in 0 until NUM_TILE_TYPES) {
                state.unknownTileCountsByPlayer[p][t] =
                    unknown[t] + state.players[observerSeat].concealed[t] - ps.concealed[t]
            }
            // Force active-tile cache rebuild on next ensure.
            ps.activeConcealedTileCount = -1
            // Invalidate hu-score caches for this seat (revision mismatch).
            state.handRevisions[p]++
        }

        state.drawWall.forEachUndrawn(includeDead = true) { i ->
            state.wall[i] = pool[idx++]
        }
        check(idx == poolSize) {
            "determinize pool mismatch: used $idx of $poolSize"
        }
    }
}
