package inego.zungjunggame.teavm

import com.badlogic.gdx.Gdx
import com.github.xpenatan.gdx.teavm.backends.web.BrowserFiber
import inego.zungjunggame.engines.nn.NnInference
import inego.zungjunggame.engines.nn.NnLoad
import org.teavm.jso.JSObject

internal class WebOrtInference private constructor(private val transport: JSObject) : NnInference {
    override val asynchronous = true

    override val load: NnLoad
        get() {
            val state = NativeOnnxPolicy.state(transport) ?: return NnLoad.Starting
            val error = NativeOnnxPolicy.error(state)
            if (error.isNotEmpty()) return NnLoad.Failed(error)
            if (NativeOnnxPolicy.ready(state)) return NnLoad.Ready
            return if (NativeOnnxPolicy.phase(state) == "download") {
                NnLoad.Downloading(
                    loadedBytes = NativeOnnxPolicy.loaded(state).toLong(),
                    totalBytes = NativeOnnxPolicy.total(state).toLong(),
                )
            } else {
                NnLoad.Starting
            }
        }

    private var disposed = false

    override fun request(features: FloatArray, done: (FloatArray?) -> Unit) {
        val input = NativeOnnxPolicy.floats(features.size)
        for (index in features.indices) NativeOnnxPolicy.set(input, index, features[index])
        NativeOnnxPolicy.request(transport, input) { logits ->
            BrowserFiber.enter {
                if (!disposed) {
                    val result = if (logits != null && NativeOnnxPolicy.length(logits) == NnInference.ACTIONS) {
                        FloatArray(NnInference.ACTIONS) { NativeOnnxPolicy.get(logits, it) }
                    } else null
                    Gdx.app.postRunnable { if (!disposed) done(result) }
                }
            }
        }
    }

    override fun dispose() {
        disposed = true
        NativeOnnxPolicy.close(transport)
    }

    companion object {
        fun open(path: String): NnInference? = NativeOnnxPolicy.open(path)?.let { WebOrtInference(it) }
    }
}
