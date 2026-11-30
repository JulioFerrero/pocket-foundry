package app.pocketfoundry.core.system

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CpuClocksTest {
    @get:Rule val folder = TemporaryFolder()

    private fun policy(name: String, cores: String, topKhz: Long?) =
        kernelFolder(folder.root, name, "related_cpus" to cores, "cpuinfo_max_freq" to topKhz)

    @Test fun `the fast cores are every group's but the slowest, as on a Xiaomi 12T`() {
        policy("policy0", "0 1 2 3", 2_000_000)
        policy("policy4", "4 5 6", 2_850_000)
        policy("policy7", "7", 2_850_000)
        assertArrayEquals(intArrayOf(4, 5, 6, 7), CpuClocks.fastCores(folder.root))
    }

    @Test fun `one group, or none readable, has no fast cores`() {
        assertArrayEquals(intArrayOf(), CpuClocks.fastCores(folder.root))
        policy("policy0", "0 1 2 3 4 5 6 7", 2_000_000)
        assertArrayEquals(intArrayOf(), CpuClocks.fastCores(folder.root))
        policy("policy4", "4 5", null)
        assertArrayEquals(intArrayOf(), CpuClocks.fastCores(folder.root))
    }

    @Test fun `a phone holding its cores below their top shows as capped, as a vivo X200 Ultra on battery`() {
        kernelFolder(folder.root, "policy0", "related_cpus" to "0 1 2 3 4 5", "cpuinfo_max_freq" to 3532800,
                     "scaling_max_freq" to 3532800, "scaling_cur_freq" to 2000000)
        kernelFolder(folder.root, "policy6", "related_cpus" to "6 7", "cpuinfo_max_freq" to 4320000,
                     "scaling_max_freq" to 1401600, "scaling_cur_freq" to 1401600)
        val clocks = CpuClocks(folder.root).apply { sample() }.groups()
        assertEquals(listOf("0-5", "6-7"), clocks.map { it.cores })
        assertEquals(listOf(false, true), clocks.map { it.capped })
        assertEquals(1401600L, clocks[1].peakKhz)
    }

    @Test fun `a group's cores read as a range when they follow on, a list when not, its folder when unsaid`() {
        assertEquals("0-3", CpuClocks.range(listOf(0, 1, 2, 3)))
        assertEquals("0,2,4", CpuClocks.range(listOf(0, 2, 4)))
        assertEquals("7", CpuClocks.range(listOf(7)))
        kernelFolder(folder.root, "policy0", "cpuinfo_max_freq" to 2_000_000)
        assertEquals(listOf("policy0"), CpuClocks(folder.root).apply { sample() }.groups().map { it.cores })
    }
}
