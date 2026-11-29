package inego.zungjunggame.engines.nn

import com.badlogic.gdx.utils.Disposable

/** A platform session for the shipped V2.1 policy graph. */
interface NnInference : Disposable {
    val asynchronous: Boolean get() = false

    /**
     * How far this session is from answering. The default is the native
     * behaviour: `open` has already built the session when it returns.
     */
    val load: NnLoad get() = NnLoad.Ready
    val reportDecisionMicros: ((Long) -> Unit)? get() = null

    fun infer(features: FloatArray): FloatArray? = null

    /** Delivers one result on the game thread. Null means the runtime failed. */
    fun request(features: FloatArray, done: (FloatArray?) -> Unit) = done(infer(features))

    companion object {
        const val CATALOG = "nn/index.txt"
        const val FEATURES = "features"
        const val LOGITS = "policy_logits"
        const val CHANNELS = V2PolicyFeatures.CHANNELS
        const val TILES = 34
        const val ACTIONS = 76

        /** Installed by the platform launcher before the app graph is built. */
        var open: (String) -> NnInference? = { null }
    }
}
