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
        assertEquals("850M", Stat.RAM.number(850f))
        assertEquals("41", Stat.TEMP.number(41.3f))
    }

    @Test fun `a graph runs up to its usual top, or higher where the history goes higher`() {
        assertEquals(60f, Stat.FPS.top(floatArrayOf(30f, 58f), 0f))
        assertEquals(120f, Stat.FPS.top(floatArrayOf(30f, 120f), 0f))
        assertEquals(7354f, Stat.RAM.top(floatArrayOf(2100f), 7354f))
        assertEquals(2.85f, Stat.CLOCK.top(floatArrayOf(2.0f), 2.85f))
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

    @Test fun `a thread's time and the core it ran on are counted after its command`() {
        val stat = "4438 (factorio:gdrv0) S 1498 1498 0 0 -1 4194624 9 0 0 0 1200 300 0 0 20 0 41 0 123 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 6 0"
        assertEquals(1500L to 6, CoreLoad.thread(stat))
        assertNull(CoreLoad.thread("4438 (short) S 1"))
    }

    @Test fun `each core's load is its threads' time on it since the last look`() {
        val load = CoreLoad(cores = 4, clockTicks = 100)
        assertNull(load.add(mapOf(1 to (100L to 3), 2 to (50L to 0)), 0))
        // In a second: thread 1 ran 80 ticks, last on core 3; thread 2 ran 20 on core 1; thread 3 is new, not counted.
        val loads = load.add(mapOf(1 to (180L to 3), 2 to (70L to 1), 3 to (500L to 2)), 1_000_000_000)!!
        assertEquals(listOf(0f, 20f, 0f, 80f), loads.toList())
    }

    @Test fun `a stat the player picked keeps its row, empty while there's nothing to read`() {
        val frames = FrameCounter(folder.root.resolve("none"))
        val sampler = StatsSampler(frames, gamePid = { null }, temperature = { null }, gpuLoad = null,
                                   cpu = CpuUse(100, 8), cores = Cores(intArrayOf(0, 0, 1, 1), LongArray(4) { 2_000_000L }),
                                   clockTicks = 100).apply { stats = listOf(Stat.FPS, Stat.GPU, Stat.CORES) }
        repeat(20) { sampler.tick(it * 250_000_000L) }
        assertEquals(listOf(Stat.FPS, Stat.GPU, Stat.CORES), sampler.rows().map { it.stat })
        assertTrue(sampler.rows().all { it.value == null })
        assertEquals("—", sampler.rows().first().let { if (it.value == null) "—" else "" })
    }
}
