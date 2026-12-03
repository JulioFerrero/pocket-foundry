package app.pocketfoundry.core.logs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URLEncoder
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

    @Test fun `logs that fit a GitHub link go into it whole, save names out`() {
        val logs = "── phone ──\nPOCO X7 · Android 16\n── game.log ──\n   1.000 Loading map /x/saves/base.zip: 9 bytes.\n"
        assertEquals("── phone ──\nPOCO X7 · Android 16\n── game.log ──\n   1.000 Loading map /x/saves/(save).zip: 9 bytes.",
                     Reports.forIssue(logs, 6000))
    }

    @Test fun `longer logs keep the phone's lines and every log's last lines, a short log whole, within the link`() {
        val phone = "── phone ──\nPOCO X7 · Android 16 · Mali-G615 MC2 · Phone's OpenGL ES · Pocket Foundry 0.9.7\n"
        val game = "── game.log ──\n" + (1..400).joinToString("\n") { "%8.3f Info something happened %d".format(it / 10.0, it) }
        val wm = "\n── wm.log ──\nwm started\nwm stopped"
        val screen = "\n── screen.log ──\n" + (1..120).joinToString("\n") { "12:00:%02d Driver step %d".format(it % 60, it) }
        val issue = Reports.forIssue(phone + game + wm + screen, 4000)
        val lines = issue.lines()

        assertTrue(URLEncoder.encode(issue, "UTF-8").replace("+", "%20").length <= 4000)
        assertTrue(issue.startsWith(phone))
        assertTrue("── wm.log ──\nwm started\nwm stopped\n" in issue)
        assertTrue(lines.contains("── game.log ──") && lines.contains("── screen.log ──"))
        assertTrue(lines.any { Regex("""… \d+ earlier lines""").matches(it) })
        assertTrue(issue.contains("something happened 400\n") && issue.contains("Driver step 120\n"))
        assertFalse(issue.contains("something happened 1\n"))
        assertTrue(lines.last().startsWith("(Cut to fit a link."))
        val gameKept = lines.count { "something happened" in it }
        val screenKept = lines.count { "Driver step" in it }
        assertTrue("game.log $gameKept, screen.log $screenKept", gameKept > 20 && screenKept > 20)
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
