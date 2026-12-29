package inego.zungjunggame.teavm;

import com.github.xpenatan.gdx.teavm.backends.web.BrowserFiber;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;

/**
 * Browser Fullscreen API and CSS {@code env(safe-area-inset-*)} bridge.
 *
 * <p>Fullscreens {@code document.documentElement} (not {@code <canvas>}) so
 * sibling DOM overlays (such as Google Sign-In) remain visible, requests
 * {@code navigationUI: "hide"} to suppress Android Chrome's system bars, and
 * reports unsupported when already launched in standalone/fullscreen PWA mode
 * or on browsers without Fullscreen API (iPhone Safari).
 */
public final class NativeWebDisplay {
    private NativeWebDisplay() {}

    @JSFunctor
    public interface DisplayChangeCallback extends JSObject {
        void onChange();
    }

    /**
     * Subscribes to fullscreen, viewport, and orientation changes. Every
     * browser callback hops through {@link BrowserFiber#enter} before touching
     * Kotlin/TeaVM code.
     */
    public static void attachListeners(Runnable onChange) {
        attachListenersNative(() -> BrowserFiber.enter(onChange::run));
    }

    @JSBody(script = """
        try {
            if (window.navigator && window.navigator.standalone === true) return false;
            if (window.matchMedia && (
                window.matchMedia('(display-mode: fullscreen)').matches ||
                window.matchMedia('(display-mode: standalone)').matches
            )) return false;
            var el = document.documentElement;
            var enabled = document.fullscreenEnabled || document.webkitFullscreenEnabled;
            return !!(enabled && el && (el.requestFullscreen || el.webkitRequestFullscreen));
        } catch (e) {
            return false;
        }
    """)
    public static native boolean isFullscreenSupported();

    @JSBody(script = """
        try {
            return !!(document.fullscreenElement || document.webkitFullscreenElement);
        } catch (e) {
            return false;
        }
    """)
    public static native boolean isFullscreen();

    @JSBody(script = """
        try {
            var el = document.documentElement;
            if (!el) return;
            if (el.requestFullscreen) {
                var p;
                try {
                    p = el.requestFullscreen({ navigationUI: 'hide' });
                } catch (optErr) {
                    p = el.requestFullscreen();
                }
                if (p && typeof p.catch === 'function') p.catch(function() {});
            } else if (el.webkitRequestFullscreen) {
                el.webkitRequestFullscreen();
            }
        } catch (e) {}
    """)
    public static native void enterFullscreen();

    @JSBody(script = """
        try {
            if (document.exitFullscreen) {
                var p = document.exitFullscreen();
                if (p && typeof p.catch === 'function') p.catch(function() {});
            } else if (document.webkitExitFullscreen) {
                document.webkitExitFullscreen();
            }
        } catch (e) {}
    """)
    public static native void exitFullscreen();

    /**
     * Reads a CSS custom property exposing {@code env(safe-area-inset-*)} and
     * converts it to physical canvas pixels ({@code cssPx * devicePixelRatio}).
     */
    @JSBody(params = {"cssVar"}, script = """
        try {
            var raw = getComputedStyle(document.documentElement).getPropertyValue(cssVar);
            var cssPx = parseFloat(raw) || 0;
            if (cssPx <= 0) return 0;
            var dpr = window.devicePixelRatio || 1;
            return Math.round(cssPx * dpr);
        } catch (e) {
            return 0;
        }
    """)
    public static native int safeInsetPx(String cssVar);

    @JSBody(params = {"cb"}, script = """
        try {
            var notify = function() { cb(); };
            document.addEventListener('fullscreenchange', notify, false);
            document.addEventListener('webkitfullscreenchange', notify, false);
            window.addEventListener('resize', notify, false);
            window.addEventListener('orientationchange', notify, false);
            if (window.visualViewport) {
                window.visualViewport.addEventListener('resize', notify, false);
            }
        } catch (e) {}
    """)
    private static native void attachListenersNative(DisplayChangeCallback cb);
}
