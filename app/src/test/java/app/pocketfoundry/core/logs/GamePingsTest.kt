package app.pocketfoundry.core.logs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GamePingsTest {
    private val install = "3c76aaaa-1111-4222-8333-444455556666"
    private val game = "0b1e2c3d-aaaa-4bbb-8ccc-ddddeeeeffff"

    @Test fun `a ping says the game, the phone and driver, and fits what the server takes`() {
        val ping = GamePings.ping(install, game, "POCO X5 5G", "Adreno (TM) 619", "Zink + Turnip", "0.9.7-beta.1")
        assertEquals(install, ping.getString("install"))
        assertEquals(game, ping.getString("game"))
        assertEquals("POCO X5 5G", ping.getString("phone"))
        assertEquals("Adreno (TM) 619", ping.getString("gpu"))
        assertEquals("Zink + Turnip", ping.getString("driver"))
        assertEquals("0.9.7-beta.1", ping.getString("version"))

        val long = GamePings.ping(install, game, "p".repeat(80), "g".repeat(120), "d".repeat(70), "v".repeat(40))
        assertEquals(64, long.getString("phone").length)
        assertEquals(96, long.getString("gpu").length)
        assertEquals(64, long.getString("driver").length)
        assertEquals(32, long.getString("version").length)
        assertFalse(GamePings.ping(install, game, "Pixel 8", null, "CPU", "0.9.7").has("gpu"))
    }

    @Test fun `every 5 minutes the same ping goes with the minutes so far, and the end with how it ended`() {
        val ping = GamePings.ping(install, game, "POCO X5 5G", "Adreno (TM) 619", "Zink + Turnip", "0.9.7")
        val running = GamePings.with(ping, 5.0, null, late = false)
        assertEquals(5.0, running.getDouble("minutes"), 0.0)
        assertFalse(running.has("end") || running.has("late"))
        assertFalse("the kept ping stays as it was", ping.has("minutes"))

        val ended = GamePings.with(ping, 31.5, "played", late = false)
        assertEquals("played", ended.getString("end"))
        assertEquals("POCO X5 5G", ended.getString("phone"))
    }

    @Test fun `an end sent when the app opens again after a kill has no minutes and says it's late`() {
        val late = GamePings.with(org.json.JSONObject().put("install", install).put("game", game), null, "app closed",
                                  late = true)
        assertEquals(setOf("install", "game", "end", "late"), late.keys().asSequence().toSet())
        assertTrue(late.getBoolean("late"))
    }

    @Test fun `time in the background isn't time played`() {
        val clock = PlayClock(1_000)
        assertEquals(60_000, clock.played(61_000))
        clock.pause(61_000)
        clock.pause(90_000)
        assertEquals(60_000, clock.played(9_000_000))
        clock.resume(9_000_000)
        clock.resume(9_010_000)
        assertEquals(90_000, clock.played(9_030_000))
    }

    @Test fun `minutes to a tenth`() {
        assertEquals(0.0, GamePings.minutes(0), 0.0)
        assertEquals(5.0, GamePings.minutes(300_000), 0.0)
        assertEquals(31.5, GamePings.minutes(1_890_000), 0.0)
        assertEquals(0.1, GamePings.minutes(4_000), 0.0)
    }
}
