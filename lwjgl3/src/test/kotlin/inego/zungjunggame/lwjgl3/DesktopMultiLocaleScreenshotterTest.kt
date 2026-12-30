package inego.zungjunggame.lwjgl3

import inego.zungjunggame.i18n.AppLocale
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DesktopMultiLocaleScreenshotterTest {
    @Rule
    @JvmField
    val tmp = TemporaryFolder()

    @Test
    fun ignoresHotkeyOutsideEnglishLocale() {
        var switched = 0
        var captured = 0
        val root = tmp.newFolder("shots")
        val shotter = DesktopMultiLocaleScreenshotter(
            screenshotsRoot = { root },
            nowProvider = { FIXED_TIME },
            isHotkeyPressed = { true },
            currentLocale = { AppLocale.Japanese },
            switchLocaleTransient = { switched++ },
            captureFrameToFile = {
                captured++
                1600 to 900
            },
            log = {},
        )

        shotter.onPostRender {}

        assertEquals(0, switched)
        assertEquals(0, captured)
        assertEquals(0, root.listFiles()?.size ?: 0)
    }

    @Test
    fun capturesAllSevenLandingLocalesAndRestoresEnglish() {
        val root = tmp.newFolder("shots")
        val switched = mutableListOf<AppLocale>()
        val writtenNames = mutableListOf<String>()
        var renders = 0
        var active = AppLocale.English

        val shotter = DesktopMultiLocaleScreenshotter(
            screenshotsRoot = { root },
            nowProvider = { FIXED_TIME },
            isHotkeyPressed = { true },
            currentLocale = { active },
            switchLocaleTransient = {
                active = it
                switched += it
            },
            captureFrameToFile = { file ->
                file.writeBytes(byteArrayOf(1, 2, 3))
                writtenNames += file.name
                1600 to 900
            },
            log = {},
        )

        shotter.onPostRender { renders++ }

        assertEquals(
            listOf("en.png", "id.png", "es.png", "sr.png", "ru.png", "ja.png", "zh-hk.png"),
            writtenNames,
        )
        assertEquals(
            listOf(
                AppLocale.English,
                AppLocale.Indonesian,
                AppLocale.Spanish,
                AppLocale.Serbian,
                AppLocale.Russian,
                AppLocale.Japanese,
                AppLocale.ChineseTraditionalHK,
                AppLocale.English,
            ),
            switched,
        )
        assertEquals(AppLocale.English, active)
        assertEquals(8, renders) // 7 captures + 1 final English repaint

        val expectedDir = File(root, "20261230-220509")
        assertTrue(expectedDir.isDirectory)
        assertEquals(7, expectedDir.listFiles()?.size)
    }

    @Test
    fun restoresEnglishEvenWhenCaptureFailsMidBurst() {
        val root = tmp.newFolder("shots")
        var active = AppLocale.English
        var renders = 0

        val shotter = DesktopMultiLocaleScreenshotter(
            screenshotsRoot = { root },
            nowProvider = { FIXED_TIME },
            isHotkeyPressed = { true },
            currentLocale = { active },
            switchLocaleTransient = { active = it },
            captureFrameToFile = { file ->
                if (file.name == "ru.png") throw IllegalStateException("disk full")
                1600 to 900
            },
            log = {},
        )

        assertFailsWith<IllegalStateException> {
            shotter.onPostRender { renders++ }
        }

        assertEquals(AppLocale.English, active)
        assertEquals(6, renders) // en, id, es, sr, ru (failed) + final English restore
    }

    @Test
    fun createTimestampedDirAvoidsSameSecondCollision() {
        val root = tmp.newFolder("shots")
        val first = DesktopMultiLocaleScreenshotter.createTimestampedDir(root, FIXED_TIME)
        val second = DesktopMultiLocaleScreenshotter.createTimestampedDir(root, FIXED_TIME)
        val third = DesktopMultiLocaleScreenshotter.createTimestampedDir(root, FIXED_TIME)

        assertEquals("20261230-220509", first.name)
        assertEquals("20261230-220509-2", second.name)
        assertEquals("20261230-220509-3", third.name)
    }

    private companion object {
        val FIXED_TIME: LocalDateTime = LocalDateTime.of(2026, 12, 30, 22, 5, 9)
    }
}
