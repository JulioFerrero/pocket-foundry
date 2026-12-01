package app.pocketfoundry.core.logs

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.Instant

class ReportsTest {
    @Test fun `a save's name leaves the logs, its folder and the rest of the line stay`() {
        val logs = """
            0.000 Program arguments: "/data/user/0/dev.pocketfoundry/files/game/bin/arm64/factorio" "--load-game" "/data/user/0/dev.pocketfoundry/files/factorio/saves/Ana's base.zip"
           28.270 Loading map /data/user/0/dev.pocketfoundry/files/factorio/saves/lana12.zip: 3264334 bytes.
            0.010 Write data path: /data/data/dev.pocketfoundry/files/factorio [9013/230837MB]
        """.trimIndent()
        assertEquals("""
            0.000 Program arguments: "/data/user/0/dev.pocketfoundry/files/game/bin/arm64/factorio" "--load-game" "/data/user/0/dev.pocketfoundry/files/factorio/saves/(save).zip"
           28.270 Loading map /data/user/0/dev.pocketfoundry/files/factorio/saves/(save).zip: 3264334 bytes.
            0.010 Write data path: /data/data/dev.pocketfoundry/files/factorio [9013/230837MB]
        """.trimIndent(), Reports.withoutSaveNames(logs))
    }

    @Test fun `a report's date is UTC's, to the millisecond, as ACRA writes it`() {
        assertEquals("2026-11-30T09:05:03.042Z", Reports.date(Instant.parse("2026-11-30T09:05:03.042Z")))
        assertEquals("2026-11-30T09:05:03.000Z", Reports.date(Instant.parse("2026-11-30T09:05:03Z")))
    }

    @Test fun `a log shows its first and last lines and how many are between, or says it's empty or not there`() {
        val file = File.createTempFile("log", ".txt").apply { deleteOnExit() }
        val excerpt = Reports.Excerpt({ file }, last = 3, first = 2)
        file.writeText((1..500).joinToString("\n") { "line $it" })
        assertEquals("line 1\nline 2\n… 495 lines: Report sends them all …\nline 498\nline 499\nline 500", excerpt.of(file))
        file.writeText((1..5).joinToString("\n") { "line $it" })
        assertEquals((1..5).joinToString("\n") { "line $it" }, excerpt.of(file))
        file.writeText("")
        assertEquals("(empty)", excerpt.of(file))
        file.delete()
        assertEquals("(none yet)", excerpt.of(file))
    }
}
