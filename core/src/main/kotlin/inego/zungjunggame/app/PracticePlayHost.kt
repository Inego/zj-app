package inego.zungjunggame.app

import com.badlogic.gdx.utils.Disposable
import inego.zungjunggame.audio.SoundCue
import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.practice.ExerciseStatus
import inego.zungjunggame.practice.GuidedWithFallback
import inego.zungjunggame.practice.PracticeExerciseSession
import inego.zungjunggame.render.hint.TableHintState
import inego.zungjunggame.session.board.LocalEventEmitter
import inego.zungjunggame.session.board.NonHumanTurnStepper
import inego.zungjunggame.session.hosts.ActionableDecision
import inego.zungjunggame.session.hosts.ConnectionStatus
import inego.zungjunggame.session.hosts.PlayHost
import inego.zungjunggame.session.hosts.TableHandApply
import inego.zungjunggame.session.table.TableViewState

/**
 * [PlayHost] for one generated practice exercise (Task 3.2).
 *
 * The [PracticeExerciseSession] owns the game and its own undo history;
 * this host owns only presentation: it narrates every session apply
 * through the [LocalEventEmitter] (capture → session apply → emit),
 * paces opponent applies through the [NonHumanTurnStepper] (whose picker
 * steps the session one choice at a time), carries the consume-once
 * [TableHandApply] reset signal, and publishes reference hints as
 * [TableHintState] for the table's existing hint renderer.
 */
class PracticePlayHost(
    private val emitter: LocalEventEmitter,
    private val stepper: NonHumanTurnStepper,
    private val onNextHand: () -> Unit = {},
    private val onLeave: () -> Unit = {},
) : PlayHost, Disposable {

    var session: PracticeExerciseSession? = null
        private set

    val isActive: Boolean get() = session != null

    var hintState: TableHintState = TableHintState.Empty
        private set

    var tableHandApply: TableHandApply = TableHandApply.None
        private set

    var tableHandApplyId: Long = 0L
        private set

    override fun dispose() {
        clearSession()
    }

    /** Attach a freshly generated exercise, snapped to its opening deal. */
    fun installSession(newSession: PracticeExerciseSession) {
        session = newSession
        emitter.clear()
        clearHint()
        stepper.resetStudy()
        publishApply(TableHandApply.Reset)
    }

    fun clearSession() {
        session = null
        emitter.clear()
        clearHint()
    }

    // ------------------------------------------------------------ PlayHost

    override val connectionStatus: ConnectionStatus get() = ConnectionStatus.Local

    override val humanSeat: Int get() = session?.playerSeat ?: 0

    override val allowChickenHands: Boolean get() = session?.deal?.allowChickenHands ?: false

    override val tableView: TableViewState?
        get() {
            val current = session ?: return null
            return TableViewState.fromGameState(current.state, current.playerSeat)
        }

    override val myDecision: ActionableDecision?
        get() {
            val current = session ?: return null
            val view = tableView ?: return null
            if (!view.isHumanInteractiveTurn && !view.isHumanActOnHandPanel) return null
            val state = current.state
            val decisionId = "${state.currentPlayer}_${state.decisionType}_${state.liveWallSize}"
            return ActionableDecision(
                decisionId = decisionId,
                isDiscard = view.isHumanDiscardTurn,
                isClaim = view.isHumanClaimTurn,
                isActOnHandPanel = view.isHumanActOnHandPanel,
                choices = view.myChoices,
            )
        }

    override val decisionTimeLeftMs: Long? get() = null

    override fun submitChoice(choice: Choice): Boolean {
        val current = session ?: return false
        val canonical = current.legalPlayerChoices().firstOrNull { legal ->
            legal.kind == choice.kind && (choice.kind == ChoiceKind.Hu || legal.payload == choice.payload)
        } ?: return false
        val before = emitter.capture(current.state)
        val outcome = try {
            current.submitPlayerChoiceStep(canonical)
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (!outcome.applied) return false
        emitter.emit(before, canonical, current.state)
        clearHint()
        stepper.pauseUntilNextIdle = true
        return true
    }

    override fun submitDiscard(tileType: Int, slotIndex: Int?, isDrawn: Boolean): Boolean {
        val current = session ?: return false
        val discard = current.legalPlayerChoices().firstOrNull {
            it.kind == ChoiceKind.Discard && it.payload == tileType
        } ?: return false
        return submitChoice(discard)
    }

    override fun requestNextHand() {
        onNextHand()
    }

    override fun leave() {
        onLeave()
    }

    // ------------------------------------------------------------ practice verbs

    /**
     * Undo one player move in the session and let the table reconcile its
     * existing tile visuals backward (no Reset/Restored clear, so river and
     * meld tiles fly back into place instead of re-dealing or snapping).
     */
    fun undoLast(): Boolean {
        val current = session ?: return false
        if (!current.undoLastPlayerMove()) return false
        emitter.clear()
        clearHint()
        stepper.resetStudy()
        return true
    }

    /** Restart the current exercise from its opening deal (paced). */
    fun restartHand() {
        val current = session ?: return
        current.restartFromOpening(autoAdvance = false)
        emitter.clear()
        clearHint()
        publishApply(TableHandApply.Reset)
        stepper.resetStudy()
    }

    /**
     * Publish the reference-line hint when guided play still has one; if the
     * exact same hint is already active, apply it (matching the local game's
     * second-tap HINT behavior).
     */
    fun publishHint(): Boolean {
        val current = session ?: return false
        if (current.driver !is GuidedWithFallback) {
            clearHint()
            return false
        }
        val hint = current.referenceHint() ?: run {
            clearHint()
            return false
        }
        val active = hintState.highlightedChoices()
        if (active.size == 1 && active[0].kind == hint.kind && active[0].payload == hint.payload) {
            return submitChoice(hint)
        }
        hintState = TableHintState(ui = TableHintState.uiFor(listOf(hint)))
        return true
    }

    fun clearHint() {
        hintState = TableHintState.Empty
    }

    /**
     * The stepper's picker step: one opponent choice from the session,
     * narrated through the emitter exactly like a human submit.
     */
    fun applyStepOne(state: inego.zungjunggame.engine.GameState): Boolean {
        val current = session ?: return false
        if (state !== current.state) return false
        val before = emitter.capture(state)
        val applied = current.stepOneNonHuman() ?: return false
        emitter.emit(before, applied, current.state)
        return true
    }

    /** Advance paced opponent play one beat; true when a choice was applied. */
    fun tickStepping(): Boolean {
        val current = session ?: return false
        if (current.status != ExerciseStatus.IN_PROGRESS) return false
        return stepper.tryStep(current.state, active = true)
    }

    fun tryPresent(boardIdle: Boolean): Boolean = emitter.tryPresent(boardIdle)

    fun needsFrame(): Boolean {
        val current = session ?: return false
        return stepper.needsFrame(current.state, current.status == ExerciseStatus.IN_PROGRESS) ||
            emitter.needsPresentFrame()
    }

    fun consumePendingSoundCues(): List<SoundCue> = emitter.consumePendingSoundCues()

    private fun publishApply(apply: TableHandApply) {
        tableHandApply = apply
        tableHandApplyId++
    }
}
