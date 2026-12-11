package inego.zungjunggame.online

import com.badlogic.gdx.utils.Disposable
import inego.zungjunggame.engine.GameConfig
import inego.zungjunggame.net.ChallengeRounds
import inego.zungjunggame.net.ChallengeStart
import inego.zungjunggame.net.ShadowRankedStartClient
import inego.zungjunggame.net.ShadowRankedStartFailure
import inego.zungjunggame.net.ShadowRankedStartOutcome
import inego.zungjunggame.platform.newRandom

private val START_KEY_RANDOM = newRandom()
private var startKeySequence = 0

/**
 * A fresh idempotency key for one Start action: 24 random hex characters and a process-local
 * sequence, so two actions cannot share a key even when the platform clock has coarse
 * resolution. [newRandom] is the platform-safe generator: TeaVM cannot use `java.util.UUID`.
 */
internal fun newShadowRankedStartKey(): String {
    startKeySequence += 1
    return buildString(32) {
        repeat(24) { append("0123456789abcdef"[START_KEY_RANDOM.nextInt(16)]) }
        append(startKeySequence.toString(16).padStart(8, '0'))
    }
}

/**
 * The draft a fresh Shadow Ranked start holds before the player picks: the
 * shortest ranked axis, no chicken. Shared by the hub's start reading and its
 * rounds/chicken controls, so an unedited and a first-edited draft agree.
 */
internal val DEFAULT_SHADOW_RANKED_DRAFT: GameConfig =
    GameConfig(rounds = 1, allowChickenHands = false)

/** The explicit states of one Shadow Ranked start lifecycle. */
sealed interface ShadowRankedStartState {
    data object Idle : ShadowRankedStartState
    data object Starting : ShadowRankedStartState
    data class Started(val start: ChallengeStart) : ShadowRankedStartState
    data class Failed(val failure: ShadowRankedStartFailure) : ShadowRankedStartState
}

/**
 * Owns the Shadow Ranked start lifecycle: `Idle → Starting → (Started | Failed)`
 * and back to [ShadowRankedStartState.Idle] on [cancel]/[reset]. Seams arrive
 * through the constructor: the current access [token], the [client], and an
 * [onStarted] callback the effect uses to enter the table.
 *
 * The client owns the token-null decision ([ShadowRankedStartFailure.NoSession]),
 * so the starter only drives the state machine around it. [cancel] abandons an
 * in-flight start and drops its late response; [retry] replays the remembered
 * draft and only from [ShadowRankedStartState.Failed]. Each Start action carries
 * one idempotency key; a transient failure reuses it, while an ended action's
 * rejection turns the next Retry into a fresh Start with a new key.
 */
class ShadowRankedStarter(
    private val token: () -> String?,
    private val client: ShadowRankedStartClient = ShadowRankedStartClient(),
    private val onStarted: (ChallengeStart) -> Unit = {},
) : Disposable {
    private var state: ShadowRankedStartState = ShadowRankedStartState.Idle
    private var lastConfig: GameConfig? = null
    private var lastFastBots: Boolean = false
    private var generation = 0

    /**
     * The key of the Start action this state machine is driving. A fresh [start] mints one; a
     * [retry] after a transient failure reuses it so the server can return the assignment the
     * first, unacknowledged request already made.
     */
    private var startKey: String? = null

    fun snapshot(): ShadowRankedStartState = state

    fun start(config: GameConfig, fastBots: Boolean = false) {
        if (state is ShadowRankedStartState.Starting) return
        lastConfig = config
        lastFastBots = fastBots
        // An explicit Start is a new action, even when it follows a failure.
        startKey = newShadowRankedStartKey()
        launch(config, fastBots)
    }

    /** Abandon an in-flight start; a response that lands later is ignored. */
    fun cancel() {
        if (state !is ShadowRankedStartState.Starting) return
        generation++
        startKey = null
        state = ShadowRankedStartState.Idle
    }

    /** Replay the remembered draft. Only a failure can be retried. */
    fun retry(fastBots: Boolean? = null) {
        val failed = state as? ShadowRankedStartState.Failed ?: return
        val config = lastConfig ?: return
        if (failed.failure == ShadowRankedStartFailure.Ended) {
            // The server said this action is over. The next press is a fresh Start, with a new
            // key; replaying the old key could only repeat that refusal.
            start(config, fastBots = fastBots ?: lastFastBots)
        } else {
            // The same action, under the same key: its options are the ones the first request
            // sent, and the server binds the key to all of them. A changed toggle cannot ride
            // along on a retry — it would either be refused or silently answered by the old table.
            launch(config, fastBots = lastFastBots)
        }
    }

    /** Log-out path: drop any in-flight start and the remembered draft. */
    fun reset() {
        generation++
        lastConfig = null
        lastFastBots = false
        startKey = null
        state = ShadowRankedStartState.Idle
    }

    /**
     * Send the remembered draft under the action's key. A retry arrives here with the key the
     * failed request used; a new action arrives with the fresh key [start] minted.
     */
    private fun launch(config: GameConfig, fastBots: Boolean) {
        val key = startKey ?: newShadowRankedStartKey().also { startKey = it }
        val gen = ++generation
        state = ShadowRankedStartState.Starting
        client.start(
            token = token(),
            rounds = config.rounds.toChallengeRounds(),
            allowChicken = config.allowChickenHands,
            fastBots = fastBots,
            idempotencyKey = key,
        ) callback@{ outcome ->
            if (gen != generation) return@callback
            when (outcome) {
                is ShadowRankedStartOutcome.Started -> {
                    // The action is handed off to the table; the next Start is a new action.
                    startKey = null
                    state = ShadowRankedStartState.Started(outcome.start)
                    onStarted(outcome.start)
                }
                is ShadowRankedStartOutcome.Failed ->
                    state = ShadowRankedStartState.Failed(outcome.failure)
            }
        }
    }

    /** Scope close: drop a late response exactly as [reset] does. */
    override fun dispose() = reset()
}

/**
 * Shadow Ranked's wire axis is exactly one or two rounds, so the draft's
 * `1 → [ChallengeRounds.One]` and `2 → [ChallengeRounds.Two]`. The local 4-round
 * default and unlimited are not Shadow Ranked choices and map to
 * [ChallengeRounds.One]; the hub's start section only offers the two.
 */
internal fun Int?.toChallengeRounds(): ChallengeRounds =
    if (this == 2) ChallengeRounds.Two else ChallengeRounds.One
