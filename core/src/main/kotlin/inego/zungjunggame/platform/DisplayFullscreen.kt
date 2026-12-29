package inego.zungjunggame.platform

import com.badlogic.gdx.Gdx

/**
 * Platform fullscreen control.
 *
 * Desktop uses libGDX's display-mode toggle (F11). Web installs a browser
 * Fullscreen API controller on `document.documentElement` with
 * `navigationUI: "hide"`, and reports [supported] = false on browsers that
 * disallow fullscreen (iPhone Safari) or when already launched in standalone /
 * fullscreen PWA display mode. Android is always fullscreen via its Activity
 * theme, so no provider is installed and [isSupported] stays false.
 */
interface DisplayFullscreen {
    /** Whether an explicit user-triggered Fullscreen toggle makes sense here. */
    val supported: Boolean

    /** Whether the app is currently in fullscreen mode (live query). */
    val isFullscreen: Boolean

    /** Enter or leave fullscreen mode. */
    fun toggle()

    companion object {
        /** Installed by platform launchers (Web) before [inego.zungjunggame.Main] starts. */
        var provider: DisplayFullscreen? = null

        /** True when a UI Fullscreen toggle should be offered. */
        fun isSupported(): Boolean = provider?.supported ?: false

        /** Current fullscreen state (live query, never cached). */
        fun isActive(): Boolean = provider?.isFullscreen ?: (Gdx.graphics?.isFullscreen == true)

        /**
         * Toggle fullscreen. Uses [provider] when installed (Web); otherwise
         * delegates to [desktopFallback] (LWJGL3 F11).
         */
        fun toggle(desktopFallback: () -> Unit) {
            val p = provider
            if (p != null) {
                if (p.supported) p.toggle()
            } else {
                desktopFallback()
            }
        }
    }
}
