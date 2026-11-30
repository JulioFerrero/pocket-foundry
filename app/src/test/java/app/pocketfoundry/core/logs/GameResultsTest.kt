package app.pocketfoundry.core.logs

import app.pocketfoundry.core.controller.Input
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.SpeedTest
import app.pocketfoundry.core.logs.GameResults.Outcome
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameResultsTest {
    @Test fun `the drivers' outcomes keep the words Acrarium has grouped them by since 0_9_4-beta_1`() {
        assertEquals(listOf("played", "stopped", "didn't start", "failed"),
                     Drivers.Outcome.values().map { Outcome.of(it).words })
    }

    @Test fun `a result names the controls' mode and the devices connected`() {
        assertEquals(listOf("pad", "mouse & keys", "keyboard"), Input.entries.map(GameResults::modeWords))
        val connected = JSONArray(listOf(
            JSONObject().put("name", "8BitDo Ultimate 2C Wireless (2dc8:301a)").put("kinds", "gamepad").put("external", true),
            JSONObject().put("name", "AYN Odin Controller (2020:3001)").put("kinds", "gamepad").put("external", false)))
        assertEquals("Connected: 8BitDo Ultimate 2C Wireless (2dc8:301a), gamepad · " +
                     "AYN Odin Controller (2020:3001), gamepad, built in", GameResults.connectedWords(connected))
    }

    @Test fun `a result lists every button of its layout, a line each`() {
        val layout = JSONObject("""{"screen":[2400,1080],"frame":1080,"opacity":0.55,"hidden":false,
            "controls":[{"id":"A","name":"A","x":0.8,"y":0.75,"size":0.183,"px":[1920,810,198,198]},
                        {"id":"hide","name":"Hide controls","x":0,"y":0,"size":0.125,"drawer":"more"}],
            "removed":["L3"]}""")
        assertEquals(listOf("Layout on 2400x1080 px, opacity 55% (x, y of the frame, size of its height; middle and size in px):",
                            "  A: 0.8, 0.75, size 0.183 · 1920,810 198x198 px",
                            "  hide: 0.0, 0.0, size 0.125 · in more",
                            "  removed: L3"), GameResults.layoutLines(layout))
    }

    @Test fun `every game but one played, or one left at the menu, sends its logs`() {
        assertEquals(listOf(Outcome.PLAYED, Outcome.NO_MAP), Outcome.values().filter { !it.withLogs })
    }

    @Test fun `a game played with nothing drawn says no map, the rest say what they were`() {
        assertEquals(Outcome.NO_MAP, GameResults.outcome(Outcome.PLAYED, emptyList()))
        assertEquals(Outcome.PLAYED, GameResults.outcome(Outcome.PLAYED, listOf(59.5f)))
        assertEquals(Outcome.APP_CLOSED, GameResults.outcome(Outcome.APP_CLOSED, emptyList()))
        assertEquals(Outcome.FAILED, GameResults.outcome(Outcome.FAILED, emptyList()))
    }

    @Test fun `the middle and the slowest tenth of the rates, rounded`() {
        val rates = (1..10).map { it * 6f }   // 6, 12 … 60
        assertEquals(36, GameResults.percentile(rates, 0.5))
        assertEquals(12, GameResults.percentile(rates, 0.1))
        assertEquals(0, GameResults.percentile(emptyList(), 0.5))
        assertEquals(59, GameResults.percentile(listOf(59.4f), 0.1))
    }

    @Test fun `a driver tried says its check, its speed test and its last game, in a line and as JSON`() {
        val tried = GameResults.Tried("Phone's Vulkan", "Zink · PowerVR 25.3", "Passed",
                                      listOf(SpeedTest.Measured(1721, 771, 4.2), SpeedTest.Measured(860, 385, 2.0)),
                                      "played")
        assertEquals("Phone's Vulkan: Passed · speed test 4.2 ms a frame at 1721x771, 2.0 at 860x385 · last game played",
                     tried.line())
        val json = tried.toJson()
        assertEquals(4.2, json.getDouble("speedMs"), 0.0)
        assertEquals(2, json.getJSONArray("speed").length())
        assertEquals("played", json.getString("lastGame"))
    }

    @Test fun `a driver never checked nor timed says so, and has no speed`() {
        val tried = GameResults.Tried("Phone's OpenGL ES", "MobileGlues 2.3.0", null, emptyList(), null)
        assertEquals("Phone's OpenGL ES: not checked", tried.line())
        assertTrue(tried.toJson().isNull("speedMs"))
        assertEquals("", tried.toJson().getString("check"))
    }
}
