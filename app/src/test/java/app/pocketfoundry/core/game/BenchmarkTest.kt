package app.pocketfoundry.core.game

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class BenchmarkTest {
    @Test fun `each run's time from Factorio's output, the best as updates a second`() {
        val log = File.createTempFile("benchmark", ".log").apply {
            // A vivo X200 Ultra on flame_Sla 10k, as Factorio wrote it.
            writeText("""
                  Performed 1000 updates in 14992.909 ms
                  avg: 14.993 ms, min: 9.435 ms, max: 45.992 ms
                  Performed 1000 updates in 14188.013 ms
                  avg: 14.188 ms, min: 8.753 ms, max: 40.041 ms
            """.trimIndent())
        }
        val runs = Benchmark.runs(log)
        assertEquals(listOf(14992.909, 14188.013), runs)
        assertEquals(70.48, Benchmark.Result("flame", runs, emptyList()).ups, 0.01)
    }
}
