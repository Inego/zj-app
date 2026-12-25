package inego.zungjunggame.practice

import kotlin.random.Random

/** Session-wide choices. Only the drawn combo reaches the single-deal generator. */
class PracticeTask(
    combos: List<PracticeGoals>,
    val difficulty: PracticeDifficulty,
    val playerSeat: Int = 0,
    val allowChickenHands: Boolean = false,
    val fastBots: Boolean = false,
) {
    val combos = combos.distinct()

    init {
        require(this.combos.isNotEmpty())
    }

    fun draw(rng: Random): PracticeExerciseSpec =
        PracticeExerciseSpec(combos.random(rng), difficulty, playerSeat, allowChickenHands)
}
