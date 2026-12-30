package inego.zungjunggame.lwjgl3

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.Input
import com.badlogic.gdx.files.FileHandle
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.PixmapIO
import inego.zungjunggame.i18n.AppLocale
import inego.zungjunggame.i18n.LocaleController
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.Deflater

/**
 * Desktop-only global hotkey (`F12`) that captures the current screen across
 * all 7 landing-page locales into a timestamped folder under
 * `<DesktopDataDir.root>/screenshots/<yyyyMMdd-HHmmss>/`.
 *
 * Only activates when the active locale is [AppLocale.English]. Each locale is
 * applied transiently (no `ui.locale` persistence, no [inego.zungjunggame.i18n.LocaleBus]
 * server push) and painted via [renderFrozenFrame] before buffer swap, then
 * English is restored and repainted so the screen never drifts or flickers.
 */
class DesktopMultiLocaleScreenshotter(
    private val screenshotsRoot: () -> File = { File(DesktopDataDir.root, "screenshots") },
    private val nowProvider: () -> LocalDateTime = { LocalDateTime.now() },
    private val isHotkeyPressed: () -> Boolean = { Gdx.input.isKeyJustPressed(Input.Keys.F12) },
    private val currentLocale: () -> AppLocale = { LocaleController.current },
    private val switchLocaleTransient: (AppLocale) -> Unit = { LocaleController.setLocaleTransient(it) },
    private val captureFrameToFile: (File) -> Pair<Int, Int> = ::captureBackBufferPng,
    private val log: (String) -> Unit = { msg ->
        Gdx.app?.log(TAG, msg)
        println("[$TAG] $msg")
    },
) {
    data class TargetLocale(
        val slug: String,
        val locale: AppLocale,
    )

    private var inProgress = false

    fun onPostRender(renderFrozenFrame: () -> Unit) {
        if (inProgress) return
        if (!isHotkeyPressed()) return
        if (currentLocale() != AppLocale.English) return

        inProgress = true
        val startNs = System.nanoTime()
        val outputDir = createTimestampedDir(screenshotsRoot(), nowProvider())
        var captured = 0
        var lastSize = 0 to 0
        try {
            for (target in TARGET_LOCALES) {
                switchLocaleTransient(target.locale)
                renderFrozenFrame()
                val outFile = File(outputDir, "${target.slug}.png")
                lastSize = captureFrameToFile(outFile)
                captured++
            }
        } catch (t: Throwable) {
            log("capture failed after $captured/${TARGET_LOCALES.size} shot(s) in ${outputDir.absolutePath}: ${t.message}")
            throw t
        } finally {
            try {
                switchLocaleTransient(AppLocale.English)
                renderFrozenFrame()
            } finally {
                inProgress = false
            }
        }

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        log(
            "saved $captured locale screenshot(s) (${lastSize.first}x${lastSize.second}) " +
                "in ${elapsedMs}ms -> ${outputDir.absolutePath}",
        )
    }

    companion object {
        private const val TAG = "Screenshots"
        private val TIMESTAMP_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

        /**
         * The 7 landing-page locales, using the exact lowercase URL slugs from
         * `zj-server/landing-src/manifest.json` as filenames (`<slug>.png`).
         */
        val TARGET_LOCALES: List<TargetLocale> = listOf(
            TargetLocale("en", AppLocale.English),
            TargetLocale("id", AppLocale.Indonesian),
            TargetLocale("es", AppLocale.Spanish),
            TargetLocale("sr", AppLocale.Serbian),
            TargetLocale("ru", AppLocale.Russian),
            TargetLocale("ja", AppLocale.Japanese),
            TargetLocale("zh-hk", AppLocale.ChineseTraditionalHK),
        )

        internal fun createTimestampedDir(root: File, now: LocalDateTime): File {
            val baseName = TIMESTAMP_FORMAT.format(now)
            var candidate = File(root, baseName)
            var suffix = 2
            while (candidate.exists()) {
                candidate = File(root, "$baseName-$suffix")
                suffix++
            }
            if (!candidate.mkdirs() && !candidate.isDirectory) {
                error("Could not create screenshot directory: ${candidate.absolutePath}")
            }
            return candidate
        }

        private fun captureBackBufferPng(outFile: File): Pair<Int, Int> {
            val w = Gdx.graphics.backBufferWidth.coerceAtLeast(1)
            val h = Gdx.graphics.backBufferHeight.coerceAtLeast(1)
            val pixmap = Pixmap.createFromFrameBuffer(0, 0, w, h)
            try {
                forceOpaqueAlpha(pixmap)
                PixmapIO.writePNG(
                    FileHandle(outFile),
                    pixmap,
                    Deflater.DEFAULT_COMPRESSION,
                    true,
                )
            } finally {
                pixmap.dispose()
            }
            return w to h
        }

        /**
         * Overlays blended with standard alpha leave backbuffer alpha < 255 in
         * places; force every pixel opaque so saved PNGs match the window look.
         */
        private fun forceOpaqueAlpha(pixmap: Pixmap) {
            val pixels = pixmap.pixels
            val limit = pixels.limit()
            var i = 3
            while (i < limit) {
                pixels.put(i, 0xFF.toByte())
                i += 4
            }
        }
    }
}
