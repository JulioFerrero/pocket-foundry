package app.pocketfoundry.core.stats

import app.pocketfoundry.core.game.FrameCounter
import app.pocketfoundry.core.system.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StatsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `numbers read as the overlay writes them`() {
        assertEquals("60", Stat.FPS.number(59.6f))
        assertEquals("34%", Stat.CPU.number(34.2f))
        assertEquals("2.1G", Stat.RAM.number(2150f))
        assertEquals("850M", Stat.VRAM.number(850f))
        assertEquals("41", Stat.TEMP.number(41.3f))
    }

    @Test fun `a graph runs up to its usual top, or higher where the history goes higher`() {
        assertEquals(60f, Stat.FPS.top(floatArrayOf(30f, 58f), 0f))
        assertEquals(120f, Stat.FPS.top(floatArrayOf(30f, 120f), 0f))
        assertEquals(7354f, Stat.RAM.top(floatArrayOf(2100f), 7354f))
        assertEquals(1450f, Stat.VRAM.top(floatArrayOf(1450f), 0f))
    }

    @Test fun `trouble shows`() {
        assertTrue(Stat.FPS.worrying(20f, null))
        assertFalse(Stat.FPS.worrying(0f, null))   // not drawing: no rate, nothing to worry about
        assertFalse(Stat.FPS.worrying(59f, null))
        assertTrue(Stat.FRAME.worrying(66f, null))
        assertTrue(Stat.RAM.worrying(2100f, 400f))
        assertFalse(Stat.RAM.worrying(2100f, 1800f))
        assertTrue(Stat.TEMP.worrying(46f, null))
    }

    @Test fun `CPU time is counted after the command, whatever it holds`() {
        val stat = "1498 (libld-linux.so (x)) S 1 1498 0 0 -1 4194560 100 0 0 0 250 70 0 0 20 0 41 0 123 0"
        assertEquals(320L, CpuUse.ticks(stat))
        assertNull(CpuUse.ticks("garbage"))
    }

    @Test fun `CPU use is the game's share of every core over about a second`() {
        // 100 ticks a second, 8 cores: 200 ticks in a second is two cores of eight.
        assertEquals(25f, CpuUse.percent(200, 1_000_000_000, 100, 8), 0.01f)
        val use = CpuUse(clockTicks = 100, cores = 8)
        assertNull(use.add(1000, 0))
        assertNull(use.add(1020, 250_000_000))                     // a quarter second says too little
        assertEquals(25f, use.add(1200, 1_000_000_000)!!, 0.01f)
        assertNull(use.add(null, 1_250_000_000))                     // no game
    }

    @Test fun `the GPU's load files read as phones write them`() {
        assertEquals(55f, GpuLoad.percent("55 %\n"))
        assertEquals(37f, GpuLoad.percent("37@585000000Hz"))
        assertNull(GpuLoad.percent("busy"))
        assertEquals(25f, GpuLoad.busyOfTotal("250000 1000000"))
        assertEquals(0f, GpuLoad.busyOfTotal("0 0"))
    }

    @Test fun `the FPS counter's switch carries over to the overlay`() {
        assertEquals(Settings.PANEL, Settings.overlayStyleOf(null, fpsCounter = true))
        assertEquals(Settings.OVERLAY_OFF, Settings.overlayStyleOf(null, fpsCounter = false))
        assertEquals(Settings.STRIP, Settings.overlayStyleOf(Settings.STRIP, fpsCounter = false))
        assertEquals(listOf(Stat.FPS), Settings.overlayStatsOf(null, fpsCounter = true))
        assertEquals(Stat.DEFAULT, Settings.overlayStatsOf(null, fpsCounter = false))
        assertEquals(listOf(Stat.CPU, Stat.TEMP), Settings.overlayStatsOf("cpu,nonsense,temp", fpsCounter = true))
    }

    @Test fun `a stat with nothing to say leaves after a few seconds, but not from a preview`() {
        val frames = FrameCounter(folder.root.resolve("none"))
        val sampler = StatsSampler(frames, gamePid = { null }, temperature = { null }, gpuLoad = null,
                                   cpu = CpuUse(100, 8)).apply { stats = listOf(Stat.FPS, Stat.GPU) }
        repeat(20) { sampler.tick(it * 250_000_000L) }
        assertTrue(sampler.rows().isEmpty())
        val preview = StatsSampler(frames, gamePid = { null }, temperature = { null }, gpuLoad = null, preview = true,
                                   cpu = CpuUse(100, 8)).apply { stats = listOf(Stat.FPS, Stat.GPU) }
        repeat(20) { preview.tick(it * 250_000_000L) }
        assertEquals(listOf(Stat.FPS, Stat.GPU), preview.rows().map { it.stat })
        assertNull(preview.rows().first().value)
    }
}
