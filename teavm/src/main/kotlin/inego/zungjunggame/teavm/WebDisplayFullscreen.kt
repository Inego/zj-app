package inego.zungjunggame.teavm

import com.badlogic.gdx.Gdx
import inego.zungjunggame.platform.DisplayFullscreen
import inego.zungjunggame.platform.SafeArea

/**
 * Web implementation of [DisplayFullscreen] and CSS safe-area publishing.
 *
 * Installed once by [TeaLauncher] before [inego.zungjunggame.Main] starts.
 * Keeps [SafeArea] synchronized with CSS `env(safe-area-inset-*)` (via
 * `viewport-fit=cover` custom properties in `index.html`) so landscape
 * fullscreen and installed PWA launches clear display cutouts.
 */
internal object WebDisplayFullscreen : DisplayFullscreen {
    private var listenersAttached = false

    override val supported: Boolean
        get() = NativeWebDisplay.isFullscreenSupported()

    override val isFullscreen: Boolean
        get() = NativeWebDisplay.isFullscreen()

    override fun toggle() {
        if (NativeWebDisplay.isFullscreen()) {
            NativeWebDisplay.exitFullscreen()
        } else {
            NativeWebDisplay.enterFullscreen()
        }
    }

    fun install() {
        DisplayFullscreen.provider = this
        syncSafeArea()
        if (!listenersAttached) {
            listenersAttached = true
            NativeWebDisplay.attachListeners {
                syncSafeArea()
                Gdx.graphics?.requestRendering()
            }
        }
    }

    fun syncSafeArea() {
        val left = NativeWebDisplay.safeInsetPx("--zj-sal")
        val top = NativeWebDisplay.safeInsetPx("--zj-sat")
        val right = NativeWebDisplay.safeInsetPx("--zj-sar")
        val bottom = NativeWebDisplay.safeInsetPx("--zj-sab")
        SafeArea.setPixels(left, top, right, bottom)
        SafeArea.setTopRightCorner(right, top)
    }
}
