package app.pocketfoundry.core.logs

import app.pocketfoundry.core.controller.Input
import app.pocketfoundry.core.controller.InputUse
import app.pocketfoundry.core.controller.InputUse.With
import app.pocketfoundry.core.drivers.SpeedTest
import app.pocketfoundry.core.logs.GameResults.Outcome
import app.pocketfoundry.core.system.Settings.SpriteQuality
import app.pocketfoundry.core.system.Settings.Touch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayedTest {
    private val gamepad = JSONObject().put("name", "8BitDo Ultimate 2C Wireless (2dc8:301a)").put("kinds", "gamepad")
        .put("external", true)
    private val vulkan = TriedDriver("Phone's Vulkan", "Zink · Adreno 740", "Passed", emptyList(), "played")
    private val sixtyFps = (1..10).map { it * 6f }

    private fun played(outcome: Outcome = Outcome.PLAYED, ending: String? = null, choice: DriverChoice? = null,
                       drawn: List<Float> = emptyList(), controls: Controls = Controls.fromJson(null),
                       layout: JSONObject? = null, used: JSONObject? = null) =
        Played(outcome, ending, "Phone's Vulkan", "Zink · Adreno 740", choice, listOf(vulkan), "Adreno 740",
               "2.0.72 (build 84292, linux64, full)",
               Setup("1920x864", 60, SpriteQuality.HIGH, lightGraphics = false, keepCoresAwake = true), drawn = drawn, android = "15", controls = controls, layout = layout, used = used)

    @Test fun `a played game's results keep the keys Grafana reads`() {
        val json = played(drawn = sixtyFps, choice = DriverChoice("vulkan", false, "it passed its check"),
                          controls = Controls.of(Input.PAD, Touch.BOX, JSONArray(listOf(gamepad)))).toJson()
        assertEquals(setOf("outcome", "ending", "driver", "driverVersion", "beta", "chosenBy", "chosenWhy", "drivers", "gpu",
                           "factorio", "resolution", "frameRate", "sprites", "graphics", "fastCpu", "fps", "fpsLow",
                           "minutesDrawn", "android", "controls", "touch", "layout", "connected", "used"),
                     json.keys().asSequence().toSet())
        assertEquals(36, json.getInt("fps"))
        assertEquals(12, json.getInt("fpsLow"))
        assertEquals(0.8, json.getDouble("minutesDrawn"), 0.0)
        assertEquals("app", json.getString("chosenBy"))
        assertEquals("it passed its check", json.getString("chosenWhy"))
        assertEquals("high", json.getString("sprites"))
        assertEquals("full", json.getString("graphics"))
        assertEquals("pad", json.getString("controls"))
        assertEquals("box", json.getString("touch"))
        assertEquals(1, json.getJSONArray("connected").length())
        assertEquals("", json.getString("ending"))
        assertTrue(json.isNull("layout"))
        assertTrue(json.isNull("used"))
    }

    @Test fun `a played game's details say how it ended, then all it was played with`() {
        val layout = JSONObject("""{"screen":[2400,1080],"frame":1080,"opacity":0.55,"hidden":false,
            "controls":[{"id":"A","name":"A","x":0.8,"y":0.75,"size":0.183,"px":[1920,810,198,198]}],"removed":[]}""")
        val used = InputUse.counted(mapOf(With.SCREEN_CONTROLS to 412), listOf("8BitDo Ultimate 2C Wireless (2dc8:301a)"))
        val played = played(ending = "Factorio closed: out of memory", drawn = sixtyFps,
                            choice = DriverChoice("vulkan", false, "it passed its check"),
                            controls = Controls.of(Input.PAD, Touch.BOX, JSONArray(listOf(gamepad))), layout = layout,
                            used = used)
        assertEquals("Phone's Vulkan (played): Adreno 740", played.group)
        val lines = played.details().lines()
        assertEquals("Factorio closed: out of memory", lines.first())
        fun says(vararg facts: String) =
            assertTrue(facts.joinToString(), lines.any { line -> facts.all { it in line } })
        says("FPS 36", "12", "0.8 minutes")
        says("app's pick", "it passed its check")
        says("pad", "touch box")
        says("8BitDo Ultimate 2C Wireless (2dc8:301a)", "gamepad")
        says("screen controls 412")
        says("Phone's Vulkan", "Passed", "played")
        says("2400x1080", "55%")
        says("A: 0.8, 0.75", "1920,810")
    }

    @Test fun `a game with nothing drawn nor controls kept says only who chose the driver, and the drivers`() {
        val played = played(outcome = Outcome.NO_MAP, choice = DriverChoice("vulkan", true, "the player's"))
        assertEquals("Phone's Vulkan (no map): Adreno 740", played.group)
        assertEquals("Driver: the player's pick\nPhone's Vulkan: Passed · last game played", played.details())
        val json = played.toJson()
        assertEquals("player", json.getString("chosenBy"))
        assertEquals(0, json.getInt("fps"))
        assertEquals(0.0, json.getDouble("minutesDrawn"), 0.0)
        assertEquals("", played(choice = null).toJson().getString("chosenBy"))
    }

    @Test fun `the controls and the driver's choice, kept while a game runs, read back as they were`() {
        val controls = Controls.fromJson(Controls.of(Input.KEYS, Touch.TRACKPAD, JSONArray(listOf(gamepad))).toJson().toString())
        assertEquals(Input.KEYS, controls.input)
        assertEquals("Controls: mouse & keys, touch trackpad", controls.line())
        assertEquals(1, controls.connected.length())
        val choice = DriverChoice.fromJson(DriverChoice("vulkan", true, "the player's").toJson().toString())!!
        assertEquals("vulkan", choice.driver)
        assertEquals("Driver: the player's pick", choice.line())
    }

    @Test fun `controls never kept, or unreadable, are none`() {
        for (kept in listOf(null, "not json")) {
            val controls = Controls.fromJson(kept)
            assertNull(controls.input)
            assertNull(controls.line())
            assertEquals(0, controls.connected.length())
        }
        assertNull(DriverChoice.fromJson("not json"))
    }

    @Test fun `a result names the controls' mode and the devices connected`() {
        assertEquals(listOf("pad", "mouse & keys", "keyboard"), Input.entries.map { Controls.modeWords(it) })
        val connected = JSONArray(listOf(
            JSONObject().put("name", "8BitDo Ultimate 2C Wireless (2dc8:301a)").put("kinds", "gamepad").put("external", true),
            JSONObject().put("name", "AYN Odin Controller (2020:3001)").put("kinds", "gamepad").put("external", false)))
        assertEquals("Connected: 8BitDo Ultimate 2C Wireless (2dc8:301a), gamepad · " +
                     "AYN Odin Controller (2020:3001), gamepad, built in", Played.connectedWords(connected))
    }

    @Test fun `a result lists every button of its layout, a line each`() {
        val layout = JSONObject("""{"screen":[2400,1080],"frame":1080,"opacity":0.55,"hidden":false,
            "controls":[{"id":"A","name":"A","x":0.8,"y":0.75,"size":0.183,"px":[1920,810,198,198]},
                        {"id":"hide","name":"Hide controls","x":0,"y":0,"size":0.125,"drawer":"more"}],
            "removed":["L3"]}""")
        assertEquals(listOf("Layout on 2400x1080 px, opacity 55% (x, y of the frame, size of its height; middle and size in px):",
                            "  A: 0.8, 0.75, size 0.183 · 1920,810 198x198 px",
                            "  hide: 0.0, 0.0, size 0.125 · in more",
                            "  removed: L3"), Played.layoutLines(layout))
    }

    @Test fun `a mouse and keys layout lists each set's keys under its title, then the gestures`() {
        val layout = JSONObject("""{"screen":[2400,1080],"frame":1080,"opacity":0.8,"hidden":true,
            "sets":{"game":{"title":"In game","removed":["e","r"],"controls":[
                {"id":"q","name":"Q","x":0.1,"y":0.2,"size":0.1,"units":1.5,"px":[100,200,150,100],"sends":"Q",
                 "latch":true,"longPressMs":500},
                {"id":"map","name":"Map","x":0.9,"y":0.1,"size":0.1,"drawer":"more","shows":"map"}]}},
            "gestures":{"twoFingerTap":""}}""")
        assertEquals(listOf("Layout on 2400x1080 px, opacity 80%, hidden (x, y of the frame, size of its height; middle and size in px):",
                            "Set In game:",
                            "  q: 0.1, 0.2, size 0.1, 1.5 keys wide · 100,200 150x100 px · sends Q · latched · long press 500 ms",
                            "  map: 0.9, 0.1, size 0.1 · in more · brings map",
                            "  removed: e, r",
                            "Gestures: twoFingerTap nothing"), Played.layoutLines(layout))
        val untitled = JSONObject("""{"screen":[2400,1080],"sets":{"set-1":{"controls":[]}}}""")
        assertEquals("Set set-1:", Played.layoutLines(untitled)[1])
    }

    @Test fun `the rates count in whatever order they were drawn`() {
        val json = played(drawn = sixtyFps.reversed()).toJson()
        assertEquals(36, json.getInt("fps"))
        assertEquals(12, json.getInt("fpsLow"))
    }

    @Test fun `the middle and the slowest tenth of the rates, rounded`() {
        assertEquals(36, Played.percentile(sixtyFps, 0.5))
        assertEquals(12, Played.percentile(sixtyFps, 0.1))
        assertEquals(0, Played.percentile(emptyList(), 0.5))
        assertEquals(59, Played.percentile(listOf(59.4f), 0.1))
    }

    @Test fun `a driver tried says its check, its speed test and its last game, in a line and as JSON`() {
        val tried = TriedDriver("Phone's Vulkan", "Zink · PowerVR 25.3", "Passed",
                                listOf(SpeedTest.Measured(1721, 771, 4.2), SpeedTest.Measured(860, 385, 2.0)), "played")
        assertEquals("Phone's Vulkan: Passed · speed test 4.2 ms a frame at 1721x771, 2.0 at 860x385 · last game played",
                     tried.line())
        val json = tried.toJson()
        assertEquals(4.2, json.getDouble("speedMs"), 0.0)
        assertEquals(2, json.getJSONArray("speed").length())
        assertEquals("played", json.getString("lastGame"))
    }

    @Test fun `a driver never checked nor timed says so, and has no speed`() {
        val tried = TriedDriver("Phone's OpenGL ES", "MobileGlues 2.3.0", null, emptyList(), null)
        assertEquals("Phone's OpenGL ES: not checked", tried.line())
        assertTrue(tried.toJson().isNull("speedMs"))
        assertEquals("", tried.toJson().getString("check"))
    }
}
