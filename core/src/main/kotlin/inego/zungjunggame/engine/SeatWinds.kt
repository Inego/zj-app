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
     * array without a bounds check. It previously returned `-1` for an out-of-range
     * [playerIndex], which no caller ever tested for — every call site passed the result
     * straight into `pungsKongs[seatWind]`, so the sentinel only turned an invariant
     * violation into an `ArrayIndexOutOfBoundsException` several frames away from its cause.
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

    fun name(windTile: Int): String = when (windTile) {
        Tiles.EAST -> "East"
        Tiles.SOUTH -> "South"
        Tiles.WEST -> "West"
        Tiles.NORTH -> "North"
        else -> "?"
    }
}
