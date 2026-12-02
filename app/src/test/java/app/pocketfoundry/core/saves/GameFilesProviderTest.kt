package app.pocketfoundry.core.saves

import app.pocketfoundry.core.saves.GameFilesProvider.Companion.file
import app.pocketfoundry.core.saves.GameFilesProvider.Companion.isPlainName
import app.pocketfoundry.core.saves.GameFilesProvider.Companion.numberedName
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
