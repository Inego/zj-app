package inego.zungjunggame.engines

import inego.zungjunggame.engine.PlayerState

/**
 * Privacy-preserving observation of a seat's state, used by [DefaultEngine]
 * for legal choice ranking without omniscient knowledge of opponent concealed
 * hands or remaining wall tiles.
 *
 * Carries the dealer [eastSeat]. Consumers derive the wind for [seat] through
 * [inego.zungjunggame.engine.SeatWinds.tileForPlayer].
 */
data class SeatObservation(
    val seat: Int,
    val eastSeat: Int,
    val liveWallSize: Int,
    val player: PlayerState,
    val remainingTiles: IntArray,
    val lastDiscarded: Int,
    val lastDiscarder: Int,
)
