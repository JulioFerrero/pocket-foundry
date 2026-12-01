package app.pocketfoundry.core.system

import app.pocketfoundry.core.stats.Stat
import app.pocketfoundry.core.system.Settings.Consent
import app.pocketfoundry.core.system.Settings.Overlay
import app.pocketfoundry.core.system.Settings.ScreenControls
import app.pocketfoundry.core.system.Settings.SpriteQuality
import app.pocketfoundry.core.system.Settings.Touch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTest {
    @Test fun `Fast CPU is on by default only on a MediaTek chip, however old the Android`() {
        assertTrue(Settings.mediaTek(34, "Mediatek", "mt6895"))     // Xiaomi 12T
        assertFalse(Settings.mediaTek(34, "QTI", "qcom"))           // POCO F3 (#92)
        assertFalse(Settings.mediaTek(36, "Google", "tensor"))
        assertTrue(Settings.mediaTek(30, null, "mt6768"))
        assertFalse(Settings.mediaTek(30, null, "qcom"))
        assertFalse(Settings.mediaTek(29, null, null))
    }

    @Test fun `the FPS counter's switch carries over to the overlay`() {
        assertEquals(Overlay.PANEL, Settings.overlayStyleOf(null, fpsCounter = true))
        assertEquals(Overlay.OFF, Settings.overlayStyleOf(null, fpsCounter = false))
        assertEquals(Overlay.STRIP, Settings.overlayStyleOf("strip", fpsCounter = false))
        assertEquals(Overlay.OFF, Settings.overlayStyleOf("off", fpsCounter = true))
        assertEquals(listOf(Stat.FPS), Settings.overlayStatsOf(null, fpsCounter = true))
        assertEquals(Stat.DEFAULT, Settings.overlayStatsOf(null, fpsCounter = false))
        assertEquals(listOf(Stat.CPU, Stat.TEMP), Settings.overlayStatsOf("cpu,nonsense,temp", fpsCounter = true))
    }

    @Test fun `each choice keeps the string phones already store, and one unknown reads as the default`() {
        assertEquals(listOf("high", "medium", "low"), SpriteQuality.entries.map { it.id })
        assertEquals(listOf("direct", "trackpad", "box"), Touch.entries.map { it.id })
        assertEquals(listOf("pad", "keys"), ScreenControls.entries.map { it.id })
        assertEquals(listOf("ask", "on", "off"), Consent.entries.map { it.id })
        assertEquals(listOf("off", "panel", "strip", "minimal", "graphs"), Overlay.entries.map { it.id })
        assertEquals(Touch.TRACKPAD, Settings.choiceOf("trackpad", Touch.BOX))
        assertEquals(Touch.BOX, Settings.choiceOf("pinch", Touch.BOX))
        assertEquals(SpriteQuality.HIGH, Settings.choiceOf(null, SpriteQuality.HIGH))
    }

    @Test fun `sprites lower a step at a time, and Factorio hears Low as Medium`() {
        assertEquals(listOf(SpriteQuality.MEDIUM, SpriteQuality.LOW, null), SpriteQuality.entries.map { it.lower })
        assertEquals(listOf("high", "medium", "medium"), SpriteQuality.entries.map { it.gameQuality })
        assertEquals(listOf("High", "Medium", "Low"), SpriteQuality.entries.map { it.label })
    }
}
