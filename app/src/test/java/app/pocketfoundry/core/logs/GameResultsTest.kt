package app.pocketfoundry.core.logs

import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.game.FrameCounter
import app.pocketfoundry.core.logs.GameResults.Kept
import app.pocketfoundry.core.logs.GameResults.Outcome
import app.pocketfoundry.core.system.Settings.SpriteQuality
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GameResultsTest {
    private val NOW = 1_796_000_000_000L

    @Test fun `the drivers' outcomes keep the words Acrarium has grouped them by since 0_9_4-beta_1`() {
        assertEquals(listOf("played", "stopped", "didn't start", "failed"),
                     Drivers.Outcome.entries.map { Outcome.of(it).words })
    }

    @Test fun `every game but one played, or one left at the menu, sends its logs`() {
        assertEquals(listOf(Outcome.PLAYED, Outcome.NO_MAP), Outcome.entries.filter { !it.withLogs })
    }

    @Test fun `a game played with nothing drawn says no map, the rest say what they were`() {
        assertEquals(Outcome.NO_MAP, GameResults.outcome(Outcome.PLAYED, emptyList()))
        assertEquals(Outcome.PLAYED, GameResults.outcome(Outcome.PLAYED, listOf(59.5f)))
        assertEquals(Outcome.APP_CLOSED, GameResults.outcome(Outcome.APP_CLOSED, emptyList()))
        assertEquals(Outcome.FAILED, GameResults.outcome(Outcome.FAILED, emptyList()))
    }

    @Test fun `a game that ended badly, unshared, is kept with all it would send and how it ended`() {
        val custom = JSONObject().put("outcome", "failed").put("driver", "Phone's OpenGL ES")
        val kept = GameResults.unsent("Phone's OpenGL ES crashed loading sprites.", "Phone's OpenGL ES (failed): Adreno 610",
                                      "FPS 0", custom, "── game.log ──\nReceived 6")
        assertEquals("Phone's OpenGL ES crashed loading sprites.", GameResults.unsentEnding(kept.toString(), 0L, NOW))
        assertEquals("Phone's OpenGL ES (failed): Adreno 610", kept.getString("group"))
        assertEquals("failed", kept.getJSONObject("custom").getString("outcome"))
        assertEquals("── game.log ──\nReceived 6", kept.getString("logs"))
        assertEquals("The last game didn't end well.",
                     GameResults.unsentEnding(GameResults.unsent(null, "g", "", JSONObject(), null).toString(), 0L, NOW))
    }

    @Test fun `after a no the offer waits two weeks, and with nothing kept or unreadable there is none`() {
        val kept = GameResults.unsent("The app crashed in the game.", "g", "", JSONObject(), null).toString()
        val no = 1_000_000_000_000L
        assertNull(GameResults.unsentEnding(kept, no, no + GameResults.UNSENT_QUIET_MS - 1))
        assertEquals("The app crashed in the game.", GameResults.unsentEnding(kept, no, no + GameResults.UNSENT_QUIET_MS))
        assertNull(GameResults.unsentEnding(null, 0L, no))
        assertNull(GameResults.unsentEnding("{not json", 0L, no))
    }

    @Test fun `a game kept for the next start reads back as it was`() {
        val used = JSONObject().put("screenControls", 412)
        val kept = Kept.fromJson(Kept("vulkan", listOf(59.5f, 29.7f), used).toJson().toString())
        assertEquals("vulkan", kept.driver)
        assertEquals(listOf(59.5f, 29.7f), kept.drawn)
        assertEquals(412, kept.used?.getInt("screenControls"))
    }

    @Test fun `a kept game with nothing of what it was played with reads back without it`() {
        val kept = Kept.fromJson(Kept("vulkan", emptyList(), null).toJson().toString())
        assertEquals(emptyList<Float>(), kept.drawn)
        assertNull(kept.used)
    }

    @Test fun `a game's results say what it was played with, not what its end set for the next game`() {
        // Out of memory at High: the next game loads Medium, set before the results are sent.
        val started = Setup("2400x1080", 60, SpriteQuality.HIGH, lightGraphics = false, keepCoresAwake = true)
        val next = Setup("2400x1080", 60, SpriteQuality.MEDIUM, lightGraphics = false, keepCoresAwake = true)
        val sent = GameResults.setup(started.toJson().toString()) { next }
        assertEquals(SpriteQuality.HIGH, sent.sprites)
        assertEquals("2400x1080", sent.resolution)
        assertEquals(true, sent.keepCoresAwake)
        // A game the app started before it kept them.
        assertEquals(SpriteQuality.MEDIUM, GameResults.setup(null) { next }.sprites)
    }

    private fun sample(frames: Long, seconds: Double) = FrameCounter.Sample(frames, (seconds * 1e9).toLong())

    @Test fun `the rate is the frames drawn between two looks over the time between their swaps`() {
        assertEquals(60f, FrameRateSampler.rate(sample(1000, 10.0), sample(1300, 15.0))!!, 0.001f)
    }

    @Test fun `no rate without a look before, or with nothing drawn since`() {
        assertNull(FrameRateSampler.rate(null, sample(1000, 10.0)))
        assertNull(FrameRateSampler.rate(sample(1000, 10.0), sample(1000, 15.0)))
        assertNull(FrameRateSampler.rate(sample(1000, 10.0), sample(1300, 10.0)))
    }
}
