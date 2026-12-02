package app.pocketfoundry.core.drivers

import app.pocketfoundry.core.drivers.Drivers.Outcome
import app.pocketfoundry.core.system.FakePrefs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DriverRecordsTest {
    private val prefs = FakePrefs()
    private var runtime = "0123456789abcdef"
    private val records = DriverRecords(prefs) { runtime }

    @Test fun `the app's Turnip, kept as zink before 0_8_18, comes over as turnip with its choice and records`() {
        prefs.values["driver"] = "zink"
        records.setOptions("zink", "TU_DEBUG=noconform")
        records.setSetting("zink", "flip", true)
        records.setOutcome("zink", Outcome.RAN)
        records.setCheck("zink", CheckRecord("11 · $runtime"))
        records.rename("zink", "turnip")
        assertEquals("turnip", records.choice())
        assertEquals("TU_DEBUG=noconform", records.options("turnip"))
        assertEquals(setOf("flip"), records.settings("turnip"))
        assertEquals(Outcome.RAN, records.outcome("turnip"))
        assertEquals("11 · $runtime", records.check("turnip")?.version)
        assertEquals("", records.options("zink"))
        assertNull(records.check("zink"))
        records.rename("zink", "turnip")
        assertEquals("TU_DEBUG=noconform", records.options("turnip"))
    }

    @Test fun `a rename leaves what the new name already has, and another driver's choice`() {
        records.setChoice("panvk")
        records.setOptions("zink", "OLD=1")
        records.setOptions("turnip", "NEW=1")
        records.rename("zink", "turnip")
        assertEquals("NEW=1", records.options("turnip"))
        assertEquals("panvk", records.choice())
    }

    @Test fun `Options kept for every driver before go to the chosen one, once`() {
        prefs.values["driverOptions"] = "MESA_GL_VERSION_OVERRIDE=3.3"
        records.moveOldOptions("panvk")
        assertEquals("MESA_GL_VERSION_OVERRIDE=3.3", records.options("panvk"))
        assertFalse(prefs.contains("driverOptions"))
        records.setOptions("panvk", "")
        records.moveOldOptions("panvk")
        assertEquals("", records.options("panvk"))
    }

    @Test fun `a game played under another runtime says nothing of this one`() {
        records.setOutcome("turnip", Outcome.FAILED)
        assertEquals(Outcome.FAILED, records.outcome("turnip"))
        runtime = "fedcba9876543210"
        assertNull(records.outcome("turnip"))
    }

    @Test fun `a new build forgets its games and check, and keeps the player's options and settings`() {
        records.setOptions("turnip", "TU_DEBUG=noconform")
        records.setSetting("turnip", "flip", true)
        records.setOutcome("turnip", Outcome.DIDNT_START)
        records.setCheck("turnip", CheckRecord("v"))
        records.forgetGames("turnip")
        assertNull(records.outcome("turnip"))
        assertNull(records.check("turnip"))
        assertEquals("TU_DEBUG=noconform", records.options("turnip"))
        assertEquals(setOf("flip"), records.settings("turnip"))
    }

    @Test fun `the records keep the keys and shapes phones already store`() {
        records.setChoice("turnip")
        records.setOptions("turnip", "TU_DEBUG=noconform")
        records.setSetting("turnip", "flip", true)
        records.setOutcome("turnip", Outcome.RAN)
        assertEquals("turnip", prefs.values["driver"])
        assertEquals("TU_DEBUG=noconform", JSONObject(prefs.values["driverOptionsById"] as String).getString("turnip"))
        assertEquals("flip", JSONObject(prefs.values["driverSettings"] as String).getJSONArray("turnip").getString(0))
        val game = JSONObject(prefs.values["driverGames"] as String).getJSONObject("turnip")
        assertEquals("RAN", game.getString("outcome"))
        assertEquals(runtime, game.getString("runtime"))
    }
}
