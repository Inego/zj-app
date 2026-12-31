package inego.zungjunggame.teavm;

import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;

/** Browser Worker transport for both TeaVM backends. */
final class NativeOnnxPolicy {
    @JSFunctor
    interface Complete extends JSObject {
        void complete(JSObject logits);
    }

    @JSBody(params = "path", script = "return window.zjOnnxPolicy ? window.zjOnnxPolicy.open(path) : null;")
    static native JSObject open(String path);

    @JSBody(params = "size", script = "return new Float32Array(size);")
    static native JSObject floats(int size);

    @JSBody(params = {"array", "index", "value"}, script = "array[index] = value;")
    static native void set(JSObject array, int index, float value);

    @JSBody(params = {"array", "index"}, script = "return array[index];")
    static native float get(JSObject array, int index);

    @JSBody(params = "array", script = "return array.length;")
    static native int length(JSObject array);

    @JSBody(params = {"transport", "features", "mode", "callback"}, script = "transport.request(features, mode, callback);")
    static native void request(JSObject transport, JSObject features, String mode, Complete callback);

    @JSBody(params = {"transport", "features", "batch", "callback"}, script = "transport.request(features, 'batch', callback, batch);")
    static native void requestBatch(JSObject transport, JSObject features, int batch, Complete callback);

    @JSBody(params = {"outputs", "name"}, script = "return outputs[name] || null;")
    static native JSObject output(JSObject outputs, String name);

    @JSBody(params = "transport", script = "return transport.state ? transport.state() : null;")
    static native JSObject state(JSObject transport);

    @JSBody(params = "state", script = "return state.phase || '';")
    static native String phase(JSObject state);

    @JSBody(params = "state", script = "return state.loaded || 0;")
    static native double loaded(JSObject state);

    @JSBody(params = "state", script = "return state.total || 0;")
    static native double total(JSObject state);

    @JSBody(params = "state", script = "return !!state.ready;")
    static native boolean ready(JSObject state);

    @JSBody(params = "state", script = "return state.error || '';")
    static native String error(JSObject state);

    @JSBody(params = "transport", script = "transport.close();")
    static native void close(JSObject transport);

    @JSBody(params = {"outputs", "key"}, script = "return outputs[key] || null;")
    static native String metadata(JSObject outputs, String key);

    private NativeOnnxPolicy() {}
}
