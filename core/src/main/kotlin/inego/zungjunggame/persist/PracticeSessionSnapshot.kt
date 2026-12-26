package inego.zungjunggame.persist

import inego.zungjunggame.engine.GameState
import inego.zungjunggame.practice.ExerciseErrorKind
import inego.zungjunggame.practice.ExerciseStatus
import inego.zungjunggame.practice.PracticeDeal
import inego.zungjunggame.practice.PracticeTask
import inego.zungjunggame.practice.RevEvent
import inego.zungjunggame.practice.TargetReveal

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
    val task: PracticeTask,
    val comboIndex: Int,
    val referenceEvents: List<RevEvent>,
    val refIndex: Int,
    val onLine: Boolean,
    val status: ExerciseStatus,
    val playerMoves: Int,
    val errorCount: Int,
    val goalBroken: Boolean,
    val targetReveal: TargetReveal,
    val lastErrorKind: ExerciseErrorKind?,
    val lastErrorMessage: String?,
)
