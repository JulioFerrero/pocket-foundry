package app.pocketfoundry.core.system

import app.pocketfoundry.core.stats.Stat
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
        assertEquals(Settings.PANEL, Settings.overlayStyleOf(null, fpsCounter = true))
        assertEquals(Settings.OVERLAY_OFF, Settings.overlayStyleOf(null, fpsCounter = false))
        assertEquals(Settings.STRIP, Settings.overlayStyleOf(Settings.STRIP, fpsCounter = false))
        assertEquals(listOf(Stat.FPS), Settings.overlayStatsOf(null, fpsCounter = true))
        assertEquals(Stat.DEFAULT, Settings.overlayStatsOf(null, fpsCounter = false))
        assertEquals(listOf(Stat.CPU, Stat.TEMP), Settings.overlayStatsOf("cpu,nonsense,temp", fpsCounter = true))
    }
}
