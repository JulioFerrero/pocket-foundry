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
    @Test fun `the FPS counter's switch carries over to the overlay`() {
        assertEquals(Overlay.PANEL, Settings.overlayStyleOf(null, fpsCounter = true))
        assertEquals(Overlay.OFF, Settings.overlayStyleOf(null, fpsCounter = false))
        assertEquals(Overlay.STRIP, Settings.overlayStyleOf("strip", fpsCounter = false))
        assertEquals(Overlay.OFF, Settings.overlayStyleOf("off", fpsCounter = true))
        assertEquals(listOf(Stat.FPS), Settings.overlayStatsOf(null, fpsCounter = true))
        assertEquals(Stat.DEFAULT, Settings.overlayStatsOf(null, fpsCounter = false))
        assertEquals(listOf(Stat.CPU, Stat.TEMP), Settings.overlayStatsOf("cpu,nonsense,temp", fpsCounter = true))
        assertEquals(listOf(Stat.FPS, Stat.RAM), Settings.overlayStatsOf("fps,gpu,ram", fpsCounter = false))
        assertEquals(Stat.DEFAULT, Settings.overlayStatsOf("gpu", fpsCounter = false))
    }

    @Test fun `an install from before graphicsChosen keeps the sprites the player set, as the player's choice`() {
        val prefs = FakePrefs("spriteQuality" to "medium")
        Settings(prefs).setGraphicsDefaults(SpriteQuality.LOW, lightGraphics = true, onlyUnset = true)
        with(Settings(prefs)) {
            assertTrue(graphicsChosen)
            assertEquals(SpriteQuality.MEDIUM, spriteQuality)
            assertTrue(lightGraphics)
        }
    }

    @Test fun `a new install takes the driver's graphics, not as the player's choice`() {
        val settings = Settings(FakePrefs())
        settings.setGraphicsDefaults(SpriteQuality.LOW, lightGraphics = true, onlyUnset = true)
        assertFalse(settings.graphicsChosen)
        assertEquals(SpriteQuality.LOW, settings.spriteQuality)
        assertTrue(settings.lightGraphics)
    }

    @Test fun `a choice made since graphicsChosen stays at each start, and a driver switch replaces it`() {
        val settings = Settings(FakePrefs())
        settings.setGraphicsDefaults(SpriteQuality.LOW, lightGraphics = true, onlyUnset = true)
        settings.spriteQuality = SpriteQuality.HIGH
        settings.lightGraphics = false
        settings.graphicsChosen = true
        settings.setGraphicsDefaults(SpriteQuality.LOW, lightGraphics = true, onlyUnset = true)
        assertTrue(settings.graphicsChosen)
        assertEquals(SpriteQuality.HIGH, settings.spriteQuality)
        assertFalse(settings.lightGraphics)
        settings.setGraphicsDefaults(SpriteQuality.MEDIUM, lightGraphics = true, onlyUnset = false)
        assertFalse(settings.graphicsChosen)
        assertEquals(SpriteQuality.MEDIUM, settings.spriteQuality)
        assertTrue(settings.lightGraphics)
    }

    @Test fun `the old FPS counter switch turns on the panel with FPS, until the player picks an overlay`() {
        val prefs = FakePrefs("fpsCounter" to true)
        assertEquals(Overlay.PANEL, Settings(prefs).overlayStyle)
        assertEquals(listOf(Stat.FPS), Settings(prefs).overlayStats)
        Settings(prefs).overlayStyle = Overlay.MINIMAL
        Settings(prefs).overlayStats = listOf(Stat.CPU, Stat.TEMP)
        assertEquals(Overlay.MINIMAL, Settings(prefs).overlayStyle)
        assertEquals(listOf(Stat.CPU, Stat.TEMP), Settings(prefs).overlayStats)
        assertEquals("minimal", prefs.values["overlayStyle"])
        assertEquals("cpu,temp", prefs.values["overlayStats"])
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
    }

    @Test fun `beta drivers are on by default in the app's betas, off in its releases, and stay as the player sets them`() {
        assertEquals(true, Settings(FakePrefs(), betaApp = true).betaDrivers)
        assertEquals(false, Settings(FakePrefs(), betaApp = false).betaDrivers)
        val prefs = FakePrefs()
        Settings(prefs, betaApp = true).betaDrivers = false
        assertEquals(false, Settings(prefs, betaApp = true).betaDrivers)
    }

    @Test fun `steam achievement sync is off by default and persists when toggled`() {
        val prefs = FakePrefs()
        assertEquals(false, Settings(prefs).steamAchievements)
        assertEquals(false, Settings(prefs).steamAchievementsInitialized)
        Settings(prefs).steamAchievements = true
        Settings(prefs).steamAchievementsInitialized = true
        assertEquals(true, Settings(prefs).steamAchievements)
        assertEquals(true, Settings(prefs).steamAchievementsInitialized)
        Settings(prefs).steamAchievements = false
        Settings(prefs).steamAchievementsInitialized = false
        assertEquals(false, Settings(prefs).steamAchievements)
        assertEquals(false, Settings(prefs).steamAchievementsInitialized)
    }
}
