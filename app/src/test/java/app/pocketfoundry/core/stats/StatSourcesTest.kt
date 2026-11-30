package app.pocketfoundry.core.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StatSourcesTest {
    @Test fun `CPU time is counted after the command, whatever it holds`() {
        val stat = "1498 (libld-linux.so (x)) S 1 1498 0 0 -1 4194560 100 0 0 0 250 70 0 0 20 0 41 0 123 0"
        assertEquals(320L, CpuUse.ticks(stat))
        assertNull(CpuUse.ticks("garbage"))
    }

    @Test fun `CPU use is the game's share of every core over about a second`() {
        assertEquals(25f, CpuUse.percent(200, 1_000_000_000, 100, 8), 0.01f)
        val use = CpuUse(clockTicks = 100, cores = 8)
        assertNull(use.add(1000, 0))
        assertNull(use.add(1020, 250_000_000))
        assertEquals(25f, use.add(1200, 1_000_000_000)!!, 0.01f)
        assertNull(use.add(null, 1_250_000_000))
    }

    @Test fun `a thread's time and the core it ran on are counted after its command`() {
        val stat = "4438 (factorio:gdrv0) S 1498 1498 0 0 -1 4194624 9 0 0 0 1200 300 0 0 20 0 41 0 123 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 6 0"
        assertEquals(1500L to 6, CoreLoad.thread(stat))
        assertNull(CoreLoad.thread("4438 (short) S 1"))
    }

    @Test fun `each core's load is its threads' time on it since the last look`() {
        val load = CoreLoad(cores = 4, clockTicks = 100)
        assertNull(load.add(mapOf(1 to (100L to 3), 2 to (50L to 0)), 0))
        val loads = load.add(mapOf(1 to (180L to 3), 2 to (70L to 1), 3 to (500L to 2)), 1_000_000_000)!!
        assertEquals(listOf(0f, 20f, 0f, 80f), loads.toList())
    }

    @Test fun `the GPU's load files read as phones write them`() {
        assertEquals(55f, GpuLoad.percent("55 %\n"))
        assertEquals(37f, GpuLoad.percent("37@585000000Hz"))
        assertNull(GpuLoad.percent("busy"))
        assertEquals(25f, GpuLoad.busyOfTotal("250000 1000000"))
        assertEquals(0f, GpuLoad.busyOfTotal("0 0"))
    }
}
