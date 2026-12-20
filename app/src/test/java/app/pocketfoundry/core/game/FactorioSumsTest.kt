package app.pocketfoundry.core.game

import app.pocketfoundry.core.game.FactorioSums.Verdict
import app.pocketfoundry.core.system.Http
import app.pocketfoundry.core.system.PrefetchInputStream
import app.pocketfoundry.core.system.ResumingInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream

class FactorioSumsTest {
    private val demo = "c98da594e45a97f6e3f6257e3d3b4dff76074a7e7963c2d9383f57bb39249c3a"
    private val other = "0".repeat(64)
    private val sums = FactorioSums(sequenceOf(
        "$demo  factorio-demo_linux-arm64_2.1.23.tar.xz",
        "17824fc60af0a9cee6a54101832f5687d478685d805e5b6f260e007c551f4cf8  factorio_linux-arm64_2.1.27.tar.xz",
        "not a sum line",
    ))

    @Test fun `a file whose hash is listed is Factorio's own, whatever its name`() {
        assertEquals(Verdict.Official("factorio-demo_linux-arm64_2.1.23.tar.xz"), sums.verdict(demo, "demo.tar.xz"))
        assertEquals(Verdict.Official("factorio-demo_linux-arm64_2.1.23.tar.xz"), sums.verdict(demo.uppercase(), null))
    }

    @Test fun `a listed name with another hash is a damaged download`() {
        assertEquals(Verdict.Damaged("factorio_linux-arm64_2.1.27.tar.xz"),
                     sums.verdict(other, "factorio_linux-arm64_2.1.27.tar.xz"))
    }

    @Test fun `a browser's second download keeps the name it copies`() {
        for (name in listOf("factorio_linux-arm64_2.1.27 (1).tar.xz", "factorio_linux-arm64_2.1.27(2).tar.xz",
                            "factorio_linux-arm64_2.1.27-1.tar.xz")) {
            assertEquals(name, Verdict.Damaged("factorio_linux-arm64_2.1.27.tar.xz"), sums.verdict(other, name))
        }
    }

    @Test fun `an unlisted name and hash say nothing`() {
        assertEquals(Verdict.Unknown, sums.verdict(other, "factorio_linux-arm64_2.1.99.tar.xz"))
        assertEquals(Verdict.Unknown, sums.verdict(other, null))
    }

    @Test fun `the app's copy of the list reads whole, with the arm64 builds in it`() {
        val lines = File("src/main/assets/${FactorioSums.ASSET}").readLines()
        val app = FactorioSums(lines.asSequence())
        assertTrue(lines.size >= 300)
        assertEquals(Verdict.Official("factorio-demo_linux-arm64_2.1.23.tar.xz"), app.verdict(demo, null))
        for (line in lines) {
            val (hash, name) = line.split("  ")
            assertEquals(line, Verdict.Official(name), app.verdict(hash, null))
        }
    }

    @Test fun `a failure on Factorio's own file is ours`() {
        val error = GameImport.explained(IOException("The .xz data is damaged (liblzma error 9)")) {
                                         Verdict.Official("factorio-demo_linux-arm64_2.1.23.tar.xz") }
        assertEquals("The import failed on Pocket Foundry's side: report it from Logs. The file is Factorio's own " +
                     "factorio-demo_linux-arm64_2.1.23.tar.xz, undamaged (The .xz data is damaged (liblzma error 9)).",
                     error.message)
    }

    @Test fun `a damaged download is named and sent back for another`() {
        val error = GameImport.explained(IOException("The .xz data is damaged (liblzma error 9)")) {
                                         Verdict.Damaged("factorio-demo_linux-arm64_2.1.23.tar.xz") }
        assertEquals("This download is damaged: download it again. It doesn't match Factorio's own " +
                     "factorio-demo_linux-arm64_2.1.23.tar.xz.", error.message)
    }

    @Test fun `refusals, a full phone and unknown files keep their own message`() {
        val official = Verdict.Official("factorio-headless_linux-arm64_2.1.27.tar.xz")
        val refused = GameImport.Refused(GameImport.HEADLESS)
        assertEquals(refused, GameImport.explained(refused) { official })
        val full = IOException("write failed: ENOSPC (No space left on device)")
        assertEquals(full, GameImport.explained(IOException("copy failed", full)) { error("hashed") }.cause)
        val cut = IOException("The .xz file is cut short")
        assertEquals(cut, GameImport.explained(cut) { Verdict.Unknown })
    }

    @Test fun `a download that stops says so, through the unpack's read-ahead`() {
        var connections = 0
        val download = ResumingInputStream({
            if (++connections > 1) throw Http.Status("dl.factorio.com", 404)
            object : InputStream() {
                override fun read(): Int = throw IOException("Connection reset")
            } to 1000L
        }, wait = {}).start()
        val error = assertThrows(IOException::class.java) { PrefetchInputStream(download).use { it.readBytes() } }
        val explained = GameImport.explained(error) { Verdict.Official("factorio_linux-arm64_2.1.27.tar.xz") }
        assertTrue(explained is ResumingInputStream.Stopped)
    }
}
