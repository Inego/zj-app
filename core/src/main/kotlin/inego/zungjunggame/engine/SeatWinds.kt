package inego.zungjunggame.engine

/**
 * Seat-wind helpers for Zung Jung.
 *
 * Absolute seats (0..3) are fixed around the table. Each hand, one seat is East
 * (dealer); the others follow counter-clockwise: South, West, North.
 */
object SeatWinds {
    /**
     * Seat wind tile for [playerIndex] this hand, relative to the dealer [eastSeat].
     *
     * Total by design: both arguments are normalized, so the result is always one of
     * [Tiles.EAST]..[Tiles.NORTH] and is safe to use as an index into a `NUM_TILE_TYPES`
     * array or to encode a feature plane.
     *
     * Mirrors zj-server's `seat_wind_tile_for_player`, which is total for the same reason,
     * so the two engines agree across the whole input domain. Kotlin's `%` keeps the sign of
     * the dividend, hence the double-mod form on both arguments.
     */
    fun tileForPlayer(playerIndex: Int, eastSeat: Int = 0): Int {
        val east = ((eastSeat % NUM_PLAYERS) + NUM_PLAYERS) % NUM_PLAYERS
        val player = ((playerIndex % NUM_PLAYERS) + NUM_PLAYERS) % NUM_PLAYERS
        return Tiles.EAST + ((player - east + NUM_PLAYERS) % NUM_PLAYERS)
    }
}
