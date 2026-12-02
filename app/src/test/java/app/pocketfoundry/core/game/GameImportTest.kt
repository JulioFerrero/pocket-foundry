package app.pocketfoundry.core.game

import app.pocketfoundry.core.system.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class GameImportTest {
    @get:Rule val folder = TemporaryFolder()
    private val paths by lazy { Paths(folder.root, folder.root) }

    private fun game(vararg files: String) = folder.newFolder().also { dir ->
        for (path in files) File(dir, path).apply { parentFile.mkdirs() }.writeText("")
    }

    @Test fun `the full game is played`() {
        assertNull(GameImport.refusal(paths, game("bin/arm64/factorio", "data/base/graphics/entity/inserter.png")))
    }

    @Test fun `the headless server is refused, with the same binary and no graphics`() {
        // Issue 83: it imported, then exited at once with "This is a headless executable".
        val refusal = GameImport.refusal(paths, game("bin/arm64/factorio", "data/base/info.json"))
        assertTrue(refusal!!.startsWith("That's Factorio's headless server"))
    }

    @Test fun `the headless server's sprite folder, with only the sprites' lua files, is refused too`() {
        // 2.1.24's headless build has data/base/graphics/entity/ with about 400 .lua files and no PNG (2026-11-27).
        val refusal = GameImport.refusal(paths, game("bin/arm64/factorio", "data/base/graphics/entity/inserter/inserter.lua"))
        assertEquals(GameImport.HEADLESS, refusal)
        assertNull(GameImport.refusal(paths, game("bin/arm64/factorio", "data/base/graphics/entity/inserter/inserter.lua",
                                                  "data/base/graphics/entity/inserter/inserter-hand.png")))
    }

    private fun folder(dir: File, text: String) = dir.apply { mkdirs(); File(this, "bin").writeText(text) }

    private fun File.game() = File(this, "bin").readText()

    private val failsIntoPlace = { from: File, to: File -> from != paths.gameStaging && from.renameTo(to) }

    @Test fun `an imported game takes the old one's place, leaving nothing aside`() {
        folder(paths.game, "old")
        GameImport.replace(paths, folder(paths.gameStaging, "new"))
        assertEquals("new", paths.game.game())
        assertFalse(paths.gameReplaced.exists())
        assertFalse(paths.gameStaging.exists())
    }

    @Test fun `an imported game that can't be moved into place leaves the old one where it was`() {
        folder(paths.game, "old")
        assertThrows(IOException::class.java) {
            GameImport.replace(paths, folder(paths.gameStaging, "new"), failsIntoPlace)
        }
        assertEquals("old", paths.game.game())
        assertFalse(paths.gameReplaced.exists())
    }

    @Test fun `a game left aside by an import that stopped between its moves comes back`() {
        folder(paths.gameReplaced, "old")
        assertThrows(IOException::class.java) {
            GameImport.replace(paths, folder(paths.gameStaging, "new"), failsIntoPlace)
        }
        assertEquals("old", paths.game.game())
        GameImport.replace(paths, paths.gameStaging)
        assertEquals("new", paths.game.game())
        assertFalse(paths.gameReplaced.exists())
    }

    @Test fun `the first import needs no old game`() {
        GameImport.replace(paths, folder(paths.gameStaging, "new"))
        assertEquals("new", paths.game.game())
    }

    @Test fun `another build is refused by its missing binary`() {
        assertEquals("That isn't the Linux arm64 build of Factorio (bin/arm64/factorio is missing)",
                     GameImport.refusal(paths, game("bin/x64/factorio", "data/base/graphics/entity/inserter.png")))
    }
}
