package inego.zungjunggame.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Contract tests for [SeatWinds.tileForPlayer].
 *
 * The function is total. It used to return `-1` for an out-of-range `playerIndex`, but no
 * caller ever tested for that sentinel — every call site passed the result straight into
 * `pungsKongs[seatWind]`, so it only converted an invariant violation into an
 * `ArrayIndexOutOfBoundsException` several frames away from its cause. zj-server's
 * `seat_wind_tile_for_player` was total all along, so Kotlin was the odd one out; the two
 * engines now agree across the whole input domain.
 */
class SeatWindsTest {

    /**
     * The invariant the change exists to establish: whatever it is handed, the result is a
     * wind tile and therefore a safe index into a `NUM_TILE_TYPES`-sized array. Swept over
     * both arguments rather than asserted case by case.
     */
    @Test
    fun tileForPlayerAlwaysYieldsAWindTile() {
        for (playerIndex in -9..9) {
            for (eastSeat in -9..9) {
                val tile = SeatWinds.tileForPlayer(playerIndex, eastSeat)
                assertTrue(
                    tile in Tiles.EAST..Tiles.NORTH,
                    "playerIndex=$playerIndex eastSeat=$eastSeat yielded $tile",
                )
            }
        }
    }

    /** Real seats must be untouched: East sits on the dealer and the winds follow counter-clockwise. */
    @Test
    fun tileForPlayerIsUnchangedForRealSeats() {
        // Dealer is seat 0.
        assertEquals(Tiles.EAST, SeatWinds.tileForPlayer(0, 0))
        assertEquals(Tiles.SOUTH, SeatWinds.tileForPlayer(1, 0))
        assertEquals(Tiles.WEST, SeatWinds.tileForPlayer(2, 0))
        assertEquals(Tiles.NORTH, SeatWinds.tileForPlayer(3, 0))
        // Dealer is seat 1.
        assertEquals(Tiles.EAST, SeatWinds.tileForPlayer(1, 1))
        assertEquals(Tiles.SOUTH, SeatWinds.tileForPlayer(2, 1))
        assertEquals(Tiles.WEST, SeatWinds.tileForPlayer(3, 1))
        assertEquals(Tiles.NORTH, SeatWinds.tileForPlayer(0, 1))
    }

    /**
     * Out-of-range seats must match zj-server, whose
     * `seat_wind_tile_for_player(player_index, east_seat)` computes
     * `tiles::EAST + ((player_index + NUM_PLAYERS - east_seat) % NUM_PLAYERS)` with `east_seat`
     * reduced mod `NUM_PLAYERS` first. Expected values are pinned by hand so that drift in
     * either engine fails here.
     */
    @Test
    fun tileForPlayerAgreesWithZjServerForOutOfRangeSeats() {
        assertEquals(Tiles.EAST, SeatWinds.tileForPlayer(4, 0)) // (4 + 4 - 0) % 4 == 0
        assertEquals(Tiles.SOUTH, SeatWinds.tileForPlayer(5, 0)) // (5 + 4 - 0) % 4 == 1
        assertEquals(Tiles.WEST, SeatWinds.tileForPlayer(7, 1)) // (7 + 4 - 1) % 4 == 2
        assertEquals(Tiles.EAST, SeatWinds.tileForPlayer(-4, 0)) // (-4 + 4 - 0) % 4 == 0
        assertEquals(Tiles.NORTH, SeatWinds.tileForPlayer(-1, 0)) // (-1 + 4 - 0) % 4 == 3
        assertEquals(Tiles.SOUTH, SeatWinds.tileForPlayer(2, 9)) // east 9 % 4 == 1; (2 + 4 - 1) % 4 == 1
    }
}
