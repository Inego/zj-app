package inego.zungjunggame.teavm;

import org.teavm.interop.Async;
import org.teavm.interop.AsyncCallback;
import org.teavm.jso.*;
import inego.zungjunggame.engine.*;
import inego.zungjunggame.engines.nn.NnPlayingEngine;
import kotlin.Unit;

final class PracticeBridge {
    @Async static native int pick(NnPlayingEngine engine, GameState state, ChoiceList choices);
    private static void pick(NnPlayingEngine engine, GameState state, ChoiceList choices, AsyncCallback<Integer> cb) {
        engine.requestRank(state, choices, best -> {
            cb.complete(engine.botIndex(state, choices, best != null ? best : engine.fallbackRank(state, choices)));
            return Unit.INSTANCE;
        });
    }

    @JSFunctor interface Progress extends JSObject { void update(int bytes); }
    @JSBody(script="return window.zjPractice.open();")
    static native JSObject open();
    @JSBody(params="w",script="w.close();")
    static native void close(JSObject w);
    @JSBody(script="return {};")
    static native JSObject feeds();
    @JSBody(params={"f","key","data","shape","integer"},script="f[key]={data:data,dims:shape.split(',').map(Number),integer:integer};")
    static native void put(JSObject f,String key,JSObject data,String shape,boolean integer);
    @JSBody(params={"out","name"},script="return out[name].dims.join(',');")
    static native String shape(JSObject out,String name);
    @JSBody(params={"out","name"},script="return out[name].data;")
    static native JSObject data(JSObject out,String name);
    @JSBody(params={"w","graph","feeds","progress","done"},script="w.run(graph,feeds,progress,done);")
    static native void submit(JSObject w,String graph,JSObject feeds,Progress progress,NativeOnnxPolicy.Complete done);

    @Async static native JSObject run(JSObject w,String graph,JSObject feeds,Progress progress);
    private static void run(JSObject w,String graph,JSObject feeds,Progress progress,AsyncCallback<JSObject> cb) {
        submit(w,graph,feeds,progress,cb::complete);
    }
}
