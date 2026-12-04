package inego.zungjunggame.session

import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.Tiles
import inego.zungjunggame.net.MeldTileWire
import inego.zungjunggame.net.MeldWire
import inego.zungjunggame.net.SeatSnapshotViewWire
import inego.zungjunggame.net.SeatSnapshotWire
import inego.zungjunggame.net.ServerMessageWire
import inego.zungjunggame.net.WireJson
import inego.zungjunggame.session.online.toSeatObservation
import inego.zungjunggame.session.online.toTableViewState
import inego.zungjunggame.session.table.TableViewState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SeatObservationMapperTest {

    @Test
    fun meldReconstructionConcealedKongAndOpenKong() {
        val snapshot = SeatSnapshotWire(
            handNumber = 1,
            mySeat = 0,
            eastSeat = 0,
            liveWallSize = 50,
            currentPlayer = 0,
            decisionType = "ActOnHand",
            lastDiscarder = null,
            lastDiscarded = null,
            isPendingDiscard = false,
            isKongRobWindow = false,
            handScore = 0,
            winnerSeat = null,
            winSource = null,
            isTerminal = false,
            scoreDeltas = null,
            seats = listOf(
                SeatSnapshotViewWire(
                    seat = 0,
                    concealedCount = 7,
                    concealedTiles = listOf(0, 0, 1, 2, 3, 4, 5),
                    drawnTile = 5,
                    hasDrawnTile = true,
                    melds = listOf(
                        // Concealed kong: outer closed, inner open
                        MeldWire(
                            tiles = listOf(
                                MeldTileWire(Tiles.EAST, open = false, rotated = false),
                                MeldTileWire(Tiles.EAST, open = true, rotated = false),
                                MeldTileWire(Tiles.EAST, open = true, rotated = false),
                                MeldTileWire(Tiles.EAST, open = false, rotated = false),
                            ),
                        ),
                        // Open kong: all 4 open
                        MeldWire(
                            tiles = listOf(
                                MeldTileWire(Tiles.SOUTH, open = true, rotated = false),
                                MeldTileWire(Tiles.SOUTH, open = true, rotated = false),
                                MeldTileWire(Tiles.SOUTH, open = true, rotated = false),
                                MeldTileWire(Tiles.SOUTH, open = true, rotated = true),
                            ),
                        ),
                    ),
                    river = emptyList(),
                    seatWindTile = Tiles.EAST,
                ),
                SeatSnapshotViewWire(
                    seat = 1,
                    concealedCount = 13,
                    concealedTiles = null,
                    drawnTile = -1,
                    hasDrawnTile = false,
                    melds = emptyList(),
                    river = emptyList(),
                    seatWindTile = Tiles.SOUTH,
                ),
                SeatSnapshotViewWire(
                    seat = 2,
                    concealedCount = 13,
                    concealedTiles = null,
                    drawnTile = -1,
                    hasDrawnTile = false,
                    melds = emptyList(),
                    river = emptyList(),
                    seatWindTile = Tiles.WEST,
                ),
                SeatSnapshotViewWire(
                    seat = 3,
                    concealedCount = 13,
                    concealedTiles = null,
                    drawnTile = -1,
                    hasDrawnTile = false,
                    melds = emptyList(),
                    river = emptyList(),
                    seatWindTile = Tiles.NORTH,
                ),
            ),
        )

        val obs = snapshot.toSeatObservation()
        assertNotNull(obs)
        assertEquals(PlayerState.PK_CONCEALED_KONG, obs.player.pungsKongs[Tiles.EAST])
        assertEquals(PlayerState.PK_OPEN_KONG, obs.player.pungsKongs[Tiles.SOUTH])
    }

    @Test
    fun meldReconstructionPungAndChow() {
        val snapshot = SeatSnapshotWire(
            handNumber = 1,
            mySeat = 0,
            eastSeat = 0,
            liveWallSize = 50,
            currentPlayer = 0,
            decisionType = "ActOnHand",
            lastDiscarder = null,
            lastDiscarded = null,
            isPendingDiscard = false,
            isKongRobWindow = false,
            handScore = 0,
            winnerSeat = null,
            winSource = null,
            isTerminal = false,
            scoreDeltas = null,
            seats = listOf(
                SeatSnapshotViewWire(
                    seat = 0,
                    concealedCount = 7,
                    concealedTiles = listOf(0, 0, 1, 2, 3, 4, 5),
                    drawnTile = -1,
                    hasDrawnTile = false,
                    melds = listOf(
                        // Open pung: 3 identical, all open
                        MeldWire(
                            tiles = listOf(
                                MeldTileWire(Tiles.RED, open = true, rotated = false),
                                MeldTileWire(Tiles.RED, open = true, rotated = false),
                                MeldTileWire(Tiles.RED, open = true, rotated = true),
                            ),
                        ),
                        // Chow: 1m, 2m, 3m
                        MeldWire(
                            tiles = listOf(
                                MeldTileWire(0, open = true, rotated = true),
                                MeldTileWire(1, open = true, rotated = false),
                                MeldTileWire(2, open = true, rotated = false),
                            ),
                        ),
                    ),
                    river = emptyList(),
                    seatWindTile = Tiles.EAST,
                ),
                SeatSnapshotViewWire(seat = 1, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.SOUTH),
                SeatSnapshotViewWire(seat = 2, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.WEST),
                SeatSnapshotViewWire(seat = 3, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.NORTH),
            ),
        )

        val obs = snapshot.toSeatObservation()
        assertNotNull(obs)
        assertEquals(PlayerState.PK_OPEN_PUNG, obs.player.pungsKongs[Tiles.RED])
        assertEquals(1, obs.player.openChows[0]) // 1m-2m-3m is chow index 0
    }

    @Test
    fun opponentConcealedTilesNeverLeak() {
        val snapshot = SeatSnapshotWire(
            handNumber = 1,
            mySeat = 1,
            eastSeat = 0,
            liveWallSize = 50,
            currentPlayer = 1,
            decisionType = "ActOnHand",
            lastDiscarder = null,
            lastDiscarded = null,
            isPendingDiscard = false,
            isKongRobWindow = false,
            handScore = 0,
            winnerSeat = null,
            winSource = null,
            isTerminal = false,
            scoreDeltas = null,
            seats = listOf(
                // Opponent has concealedTiles = null
                SeatSnapshotViewWire(seat = 0, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.EAST),
                // Own seat
                SeatSnapshotViewWire(seat = 1, concealedCount = 13, concealedTiles = listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.SOUTH),
                SeatSnapshotViewWire(seat = 2, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.WEST),
                SeatSnapshotViewWire(seat = 3, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.NORTH),
            ),
        )

        val obs = snapshot.toSeatObservation()
        assertNotNull(obs)
        assertEquals(1, obs.seat)
        assertEquals(0, obs.eastSeat)
        // Hand contains only own tiles
        for (t in 0..12) {
            assertEquals(1, obs.player.concealed[t])
        }
        for (t in 13 until NUM_TILE_TYPES) {
            assertEquals(0, obs.player.concealed[t])
        }
    }

    @Test
    fun remainingTilesMatchesGameStateUnknownTileCounts() {
        val state = GameState.generateRandom(Random(12345))
        val human = 0
        val view = TableViewState.fromGameState(state, human)
        val obs = view.toSeatObservation()
        assertNotNull(obs)

        val expected = state.unknownTileCountsByPlayer[human]
        assertContentEquals(expected, obs.remainingTiles)
    }

    @Test
    fun claimedChowTileIsCountedOnceAfterTheClaim() {
        // Seat 0 is on its ActOnHand turn after claiming 2m for a 1m-2m-3m chow.
        // The claimed tile is now in the meld, not the discarder's river, but the
        // snapshot still carries it as lastDiscarded. It must not be subtracted a
        // second time by the last-discard fallback: seat 0 holds one more 2m, so
        // two copies are visible and two are still unseen.
        val chowTile = 1 // 2m
        val snapshot = SeatSnapshotWire(
            handNumber = 1,
            mySeat = 0,
            eastSeat = 0,
            liveWallSize = 50,
            currentPlayer = 0,
            decisionType = "ActOnHand",
            lastDiscarder = 1,
            lastDiscarded = chowTile,
            isPendingDiscard = false,
            isKongRobWindow = false,
            handScore = 0,
            winnerSeat = null,
            winSource = null,
            isTerminal = false,
            scoreDeltas = null,
            seats = listOf(
                SeatSnapshotViewWire(
                    seat = 0,
                    concealedCount = 10,
                    concealedTiles = listOf(chowTile, 3, 4, 5, 6, 7, 8, 9, 10, 11),
                    drawnTile = -1,
                    hasDrawnTile = false,
                    melds = listOf(
                        MeldWire(
                            tiles = listOf(
                                MeldTileWire(0, open = true, rotated = false),
                                MeldTileWire(chowTile, open = true, rotated = true),
                                MeldTileWire(2, open = true, rotated = false),
                            ),
                        ),
                    ),
                    river = emptyList(),
                    seatWindTile = Tiles.EAST,
                ),
                SeatSnapshotViewWire(seat = 1, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.SOUTH),
                SeatSnapshotViewWire(seat = 2, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.WEST),
                SeatSnapshotViewWire(seat = 3, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.NORTH),
            ),
        )

        val obs = snapshot.toSeatObservation()
        assertNotNull(obs)
        assertEquals(2, obs.remainingTiles[chowTile])
    }

    @Test
    fun returnsNullWhenOwnConcealedTilesNull() {
        val snapshot = SeatSnapshotWire(
            handNumber = 1,
            mySeat = 0,
            eastSeat = 0,
            liveWallSize = 50,
            currentPlayer = 0,
            decisionType = "ActOnHand",
            lastDiscarder = null,
            lastDiscarded = null,
            isPendingDiscard = false,
            isKongRobWindow = false,
            handScore = 0,
            winnerSeat = null,
            winSource = null,
            isTerminal = false,
            scoreDeltas = null,
            seats = listOf(
                SeatSnapshotViewWire(seat = 0, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.EAST),
                SeatSnapshotViewWire(seat = 1, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.SOUTH),
                SeatSnapshotViewWire(seat = 2, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.WEST),
                SeatSnapshotViewWire(seat = 3, concealedCount = 13, concealedTiles = null, drawnTile = -1, hasDrawnTile = false, melds = emptyList(), river = emptyList(), seatWindTile = Tiles.NORTH),
            ),
        )
        assertNull(snapshot.toSeatObservation())
    }

    @Test
    fun observationCarriesTheDealerVerbatim() {
        for (eastSeat in listOf(Int.MIN_VALUE, -9, -1, 0, 1, 2, 3, 4, 9, Int.MAX_VALUE)) {
            for (mySeat in 0 until NUM_PLAYERS) {
                val obs = assertNotNull(
                    snapshotWithSeatWindTile(eastSeat, mySeat, Tiles.EAST).toSeatObservation(),
                )
                assertEquals(mySeat, obs.seat)
                assertEquals(eastSeat, obs.eastSeat, "mySeat=$mySeat")
            }
        }
    }

    @Test
    fun observationIgnoresTheWireSeatWindTile() {
        val snapshot = snapshotWithSeatWindTile(eastSeat = 2, mySeat = 1, seatWindTile = Tiles.NORTH)
        val expected = assertNotNull(snapshot.toSeatObservation())
        val windTiles = (Tiles.EAST..Tiles.NORTH).toList()
        val otherTiles = listOf(Tiles.CHAR_1, Tiles.BAMBOO_7, Tiles.RED, Tiles.WHITE, -1, NUM_TILE_TYPES)
        for (windTile in windTiles + otherTiles) {
            val changed = snapshotWithSeatWindTile(eastSeat = 2, mySeat = 1, seatWindTile = windTile)
            val actual = assertNotNull(changed.toSeatObservation())
            assertEquals(expected.eastSeat, actual.eastSeat)
            assertContentEquals(expected.player.concealed, actual.player.concealed)
            assertContentEquals(expected.remainingTiles, actual.remainingTiles)
        }
    }

    @Test
    fun onlineTableDisplaysTheWindFromTheWire() {
        val message = assertIs<ServerMessageWire.SeatSnapshotMsg>(
            WireJson.parseServerMessage(wireSnapshot(windField = ", \"seat_wind_tile\": 30")),
        )

        assertEquals(Tiles.NORTH, message.snapshot.toTableViewState().seats[0].seatWindTile)
    }

    @Test
    fun onlineSnapshotRequiresTheServerWindField() {
        val error = assertFailsWith<IllegalArgumentException> {
            WireJson.parseServerMessage(wireSnapshot(windField = ""))
        }
        assertContains(error.message.orEmpty(), "seat_wind_tile")
    }

    private fun wireSnapshot(windField: String): String =
        """
        {
          "type": "seat_snapshot",
          "hand_number": 1,
          "my_seat": 0,
          "east_seat": 0,
          "live_wall_size": 50,
          "current_player": 0,
          "decision_type": "ActOnHand",
          "seats": [
            {"seat": 0, "concealed_count": 14$windField},
            {"seat": 1, "concealed_count": 13, "seat_wind_tile": 28},
            {"seat": 2, "concealed_count": 13, "seat_wind_tile": 29},
            {"seat": 3, "concealed_count": 13, "seat_wind_tile": 27}
          ]
        }
        """.trimIndent()

    private fun snapshotWithSeatWindTile(
        eastSeat: Int,
        mySeat: Int,
        seatWindTile: Int,
    ): SeatSnapshotWire =
        SeatSnapshotWire(
            handNumber = 1,
            mySeat = mySeat,
            eastSeat = eastSeat,
            liveWallSize = 50,
            currentPlayer = mySeat,
            decisionType = "ActOnHand",
            lastDiscarder = null,
            lastDiscarded = null,
            isPendingDiscard = false,
            isKongRobWindow = false,
            handScore = 0,
            winnerSeat = null,
            winSource = null,
            isTerminal = false,
            scoreDeltas = null,
            seats = (0 until NUM_PLAYERS).map { seat ->
                SeatSnapshotViewWire(
                    seat = seat,
                    concealedCount = 13,
                    concealedTiles = if (seat == mySeat) List(13) { it } else null,
                    drawnTile = -1,
                    hasDrawnTile = false,
                    melds = emptyList(),
                    river = emptyList(),
                    seatWindTile = seatWindTile,
                )
            },
        )

}
