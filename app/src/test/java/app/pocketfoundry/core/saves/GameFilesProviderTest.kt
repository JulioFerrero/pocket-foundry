package app.pocketfoundry.core.saves

import app.pocketfoundry.core.saves.GameFilesProvider.Companion.file
import app.pocketfoundry.core.saves.GameFilesProvider.Companion.isPlainName
import app.pocketfoundry.core.saves.GameFilesProvider.Companion.numberedName
import app.pocketfoundry.core.saves.GameFilesProvider.Companion.replacesMod
import app.pocketfoundry.core.saves.GameFilesProvider.Companion.unnumberMods
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

class GameFilesProviderTest {
    @get:Rule val temp = TemporaryFolder()
    private val base by lazy { temp.newFolder("factorio").canonicalFile }

    private fun refused(id: String) = assertThrows(id, FileNotFoundException::class.java) { file(base, id) }

    @Test fun `a document is a file under the game's folder`() {
        assertEquals(base, file(base, "/"))
        assertEquals(File(base, "saves/base.zip"), file(base, "/saves/base.zip"))
        assertEquals(File(base, "mods/player-data.json"), file(base, "/mods/player-data.json"))
    }

    @Test fun `nothing outside the game's folder, nor the login or a hidden file, is a document`() {
        refused("/../files/debug.env")
        refused("/saves/../../x")
        refused("/player-data.json")
        refused("/.hidden")
        refused("/saves/.part")
        Files.createSymbolicLink(File(base, "out").toPath(), temp.newFolder("outside").toPath())
        refused("/out/x")
        refused("/.hidden/../player-data.json")
    }

    @Test fun `a sibling folder whose name starts like the game's is outside it`() {
        File(temp.newFolder("factorio-other"), "x").writeText("")
        refused("/../factorio-other/x")
        refused("/../factorio-other")
    }

    @Test fun `the number goes before the extension`() {
        assertEquals("save (1).zip", numberedName("save.zip", 1, isDir = false))
        assertEquals("config (12).ini", numberedName("config.ini", 12, isDir = false))
    }

    @Test fun `only the last extension counts`() {
        assertEquals("mods.tar (2).gz", numberedName("mods.tar.gz", 2, isDir = false))
    }

    @Test fun `a name without an extension gets the number at the end`() {
        assertEquals("notes (3)", numberedName("notes", 3, isDir = false))
        assertEquals("notes (1).", numberedName("notes.", 1, isDir = false))
    }

    @Test fun `a leading dot isn't an extension`() {
        assertEquals(".hidden (1)", numberedName(".hidden", 1, isDir = false))
    }

    @Test fun `folders have no extension`() {
        assertEquals("mods (1)", numberedName("mods", 1, isDir = true))
        assertEquals("my.folder (2)", numberedName("my.folder", 2, isDir = true))
    }

    @Test fun `a mod zip copied in again replaces the one there instead of getting a number`() {
        val mods = File(base, "mods").apply { mkdirs() }
        val mod = File(mods, "helmod_2.4.1.zip").apply { writeText("old") }
        assertTrue(replacesMod(base, mod))
        assertFalse(replacesMod(base, File(mods, "flib_0.16.5.zip")))
        assertFalse(replacesMod(base, File(mods, "mod-list.json").apply { writeText("{}") }))
        assertFalse(replacesMod(base, File(base, "saves/base.zip").apply { parentFile!!.mkdirs(); writeText("") }))
        assertFalse(replacesMod(base, File(mods, "folder.zip").apply { mkdir() }))
    }

    @Test fun `numbered copies of a mod go back to the name Factorio loads, the newest kept`() {
        // A Galaxy S25 FE's helmod and a K13 Turbo Pro's bobpower, whose games wouldn't start.
        val mods = File(base, "mods").apply { mkdirs() }
        fun mod(name: String, text: String, modified: Long) =
            File(mods, name).apply { writeText(text); setLastModified(modified) }
        mod("helmod_2.4.1.zip", "first", 1_000_000L)
        mod("helmod_2.4.1 (1).zip", "second", 2_000_000L)
        mod("bobpower_3.0.2 (2).zip", "newest", 3_000_000L)
        mod("bobpower_3.0.2 (1).zip", "older", 2_000_000L)
        mod("flib_0.16.5.zip", "flib", 1_000_000L)
        File(mods, "unpacked (1)").mkdir()

        val lines = unnumberMods(mods)

        assertEquals(listOf("bobpower_3.0.2.zip", "flib_0.16.5.zip", "helmod_2.4.1.zip", "unpacked (1)"),
                     mods.list()!!.sorted())
        assertEquals("second", File(mods, "helmod_2.4.1.zip").readText())
        assertEquals("newest", File(mods, "bobpower_3.0.2.zip").readText())
        assertEquals(setOf("mods: helmod_2.4.1.zip removed, an older copy of helmod_2.4.1.zip",
                           "mods: helmod_2.4.1 (1).zip renamed to helmod_2.4.1.zip",
                           "mods: bobpower_3.0.2 (1).zip removed, an older copy of bobpower_3.0.2.zip",
                           "mods: bobpower_3.0.2 (2).zip renamed to bobpower_3.0.2.zip"), lines.toSet())
        assertEquals(emptyList<String>(), unnumberMods(mods))
        assertEquals(emptyList<String>(), unnumberMods(File(base, "no-mods-yet")))
    }

    @Test fun `a name without a slash passes, dots and all`() {
        assertTrue(isPlainName("save.zip"))
        assertTrue(isPlainName(".hidden"))
        assertTrue(isPlainName("my mods..zip"))
    }

    @Test fun `a slash, dot, dot dot or nothing is refused`() {
        assertFalse(isPlainName("../x"))
        assertFalse(isPlainName("mods/x"))
        assertFalse(isPlainName("/x"))
        assertFalse(isPlainName("."))
        assertFalse(isPlainName(".."))
        assertFalse(isPlainName(""))
    }
}
