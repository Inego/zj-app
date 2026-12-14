package inego.zungjunggame.render.hint

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.hints.McHintArmSnapshot
import inego.zungjunggame.hints.OmniscientHintArmSnapshot

/**
 * Immutable hint presentation snapshot for one frame.
 *
 * Owned by [inego.zungjunggame.features.board.FreePlayPresenter] and published
 * onto [inego.zungjunggame.render.table.TableRenderInputs] so
 * [inego.zungjunggame.render.table.PlayTableView] renders hints as controlled
 * data without mutating hint state mid-paint.
 */
data class TableHintState(
    val study: StudyState? = null,
    val coach: NeuralCoachDetails? = null,
    val ui: HintUi = HintUi.Off,
    val mcArms: List<McHintArmSnapshot> = emptyList(),
    val omniscientArms: List<OmniscientHintArmSnapshot> = emptyList(),
    val omniscientEvalsPerSec: Float = 0f,
) {
    val isEmpty: Boolean
        get() = study == null && coach == null && ui is HintUi.Off && mcArms.isEmpty() && omniscientArms.isEmpty()

    val hasArms: Boolean
        get() = mcArms.isNotEmpty() || omniscientArms.isNotEmpty()

    fun highlightedChoices(): List<Choice> = if (study?.hidden == true) emptyList() else ui.highlightedChoices()

    fun recommendedDiscardTypes(): Set<Int> {
        val choices = highlightedChoices()
        if (choices.isEmpty()) return emptySet()
        val types = HashSet<Int>(choices.size)
        for (c in choices) {
            if (c.kind == ChoiceKind.Discard) types.add(c.tile())
        }
        return types
    }

    /**
     * Filter this snapshot against [legalChoices] for the current interactive turn,
     * dropping stale arms or highlights that are no longer legal.
     */
    fun filterForTurn(
        legalChoices: List<Choice>,
        isHumanInteractive: Boolean,
        hintsEnabled: Boolean,
    ): TableHintState {
        if (!hintsEnabled || !isHumanInteractive || isEmpty) return Empty

        var nextMc = mcArms
        if (nextMc.isNotEmpty()) {
            nextMc = nextMc.filter { arm ->
                legalChoices.any { it.kind == arm.choice.kind && it.payload == arm.choice.payload }
            }
            if (nextMc.isEmpty()) return Empty
        }

        var nextOmni = omniscientArms
        var nextEvals = omniscientEvalsPerSec
        if (nextOmni.isNotEmpty()) {
            nextOmni = nextOmni.filter { arm ->
                legalChoices.any { it.kind == arm.choice.kind && it.payload == arm.choice.payload }
            }
            if (nextOmni.isEmpty()) return Empty
        } else {
            nextEvals = 0f
        }

        val nextUi = when (ui) {
            HintUi.Off -> HintUi.Off
            is HintUi.Active, is HintUi.Exhausted -> {
                val still = ui.highlightedChoices().filter { rec ->
                    legalChoices.any { it.kind == rec.kind && it.payload == rec.payload }
                }
                when {
                    still.isEmpty() -> HintUi.Off
                    ui is HintUi.Exhausted -> HintUi.Exhausted(still)
                    else -> HintUi.Active(still)
                }
            }
        }
        return copy(
            ui = nextUi,
            mcArms = nextMc,
            omniscientArms = nextOmni,
            omniscientEvalsPerSec = nextEvals,
        )
    }

    companion object {
        val Empty: TableHintState = TableHintState()

        fun uiFor(choices: List<Choice>): HintUi = when {
            choices.isEmpty() -> HintUi.Off
            choices.size == 1 -> HintUi.Active(choices)
            else -> HintUi.Exhausted(choices)
        }
    }
}
