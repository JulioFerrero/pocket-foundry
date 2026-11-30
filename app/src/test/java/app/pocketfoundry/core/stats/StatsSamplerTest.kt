package app.pocketfoundry.core.stats

import app.pocketfoundry.core.game.FrameCounter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StatsSamplerTest {
    @get:Rule val folder = TemporaryFolder()

    private fun sampler(stats: List<Stat>, temperature: () -> Float? = { null }) =
        StatsSampler(FrameCounter(folder.root.resolve("none")), gamePid = { null }, temperature = temperature,
                     gpuLoad = null, cpu = CpuUse(100, 8),
                     cores = Cores(intArrayOf(0, 0, 1, 1), LongArray(4) { 2_000_000L }), clockTicks = 100)
            .also { it.stats = stats }

    private fun StatsSampler.tickFiveSeconds() = repeat(20) { tick(it * 250_000_000L) }

    @Test fun `a stat the player picked keeps its row, empty while there's nothing to read`() {
        val sampler = sampler(listOf(Stat.FPS, Stat.GPU, Stat.CORES)).apply { tickFiveSeconds() }
        assertEquals(listOf(Stat.FPS, Stat.GPU, Stat.CORES), sampler.rows().map { it.stat })
        assertTrue(sampler.rows().all { it.value == null })
    }

    @Test fun `the battery is asked every four seconds, and its last answer shows`() {
        var asked = 0
        val sampler = sampler(listOf(Stat.TEMP), temperature = { 30f + ++asked }).apply { tickFiveSeconds() }
        assertEquals(2, asked)
        assertEquals(32f, sampler.rows().single().value)
    }
}
