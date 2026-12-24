package inego.zungjunggame.persist

import inego.zungjunggame.engine.GameState
import inego.zungjunggame.practice.ExerciseErrorKind
import inego.zungjunggame.practice.ExerciseStatus
import inego.zungjunggame.practice.PracticeDeal
import inego.zungjunggame.practice.PracticeGoals
import inego.zungjunggame.practice.RevEvent

/**
 * In-progress (or just-finished, still hosted) Pattern Practice exercise that
 * survives app exit / process death — peer to [SessionSnapshot] and
 * [TutorialSessionSnapshot].
 *
 * Kept under its own key (`session.practice`) so a parked free-play game and a
 * parked tutorial lesson remain untouched while practicing patterns.
 */
data class PracticeSessionSnapshot(
    val game: GameState,
    val deal: PracticeDeal,
    val goals: PracticeGoals,
    val difficultyMin: Int,
    val difficultyMax: Int,
    val playerSeat: Int,
    val fastBots: Boolean,
    val referenceEvents: List<RevEvent>,
    val refIndex: Int,
    val onLine: Boolean,
    val status: ExerciseStatus,
    val playerMoves: Int,
    val errorCount: Int,
    val goalBroken: Boolean,
    val lastErrorKind: ExerciseErrorKind?,
    val lastErrorMessage: String?,
)
