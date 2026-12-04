package inego.zungjunggame.engine

/** Whether this value indexes one of the four players. */
internal fun Int.isRealSeat(): Boolean = this in 0 until NUM_PLAYERS
