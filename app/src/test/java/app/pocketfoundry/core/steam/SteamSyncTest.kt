package app.pocketfoundry.core.steam

import app.pocketfoundry.core.steam.SteamSync.Status
import app.pocketfoundry.ui.screens.saves.CloudMark
import app.pocketfoundry.ui.screens.saves.achievementNote
import app.pocketfoundry.ui.screens.saves.achievementUnlockedWords
import app.pocketfoundry.ui.screens.saves.autosaveWords
import app.pocketfoundry.ui.screens.saves.cloudLook
import app.pocketfoundry.ui.screens.saves.movedWords
import `in`.dragonbra.javasteam.enums.EResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.UnknownHostException

class SteamSyncTest {
    private fun clash(name: String) = CloudSync.Conflict(CloudSave("$name.zip", "p/$name.zip", "aa", 1, 2), File("$name.zip"))
    private fun result(got: List<String> = emptyList(), sent: List<String> = emptyList(), vararg later: String) =
        CloudSync.Result(got, sent, later.map(::clash))

    @Test fun `it checks at once, then after five minutes or when a save changed`() {
        assertTrue(SteamSync.due(null, unfinished = false) { false })
        assertFalse(SteamSync.due(1_000, unfinished = false) { false })
        assertTrue(SteamSync.due(1_000, unfinished = false) { true })
        assertTrue(SteamSync.due(5 * 60_000, unfinished = false) { false })
    }

    @Test fun `after a failure it waits half a minute, changed saves or not`() {
        assertFalse(SteamSync.due(29_000, unfinished = true) { true })
        assertTrue(SteamSync.due(30_000, unfinished = true) { false })
    }

    @Test fun `only a save the player named asks for a choice, autosaves stay on both sides`() {
        assertTrue(SteamSync.ended(result()) is Status.Synced)
        assertTrue(SteamSync.ended(result(later = arrayOf("_autosave1", "_autosave2"))) is Status.Synced)
        assertTrue(SteamSync.ended(result(later = arrayOf("_autosave1", "base"))) is Status.Choose)
    }

    @Test fun `a failure says what the player can do about it`() {
        assertEquals(Status.Offline, SteamSync.ended(UnknownHostException("steam")))
        assertEquals(Status.Offline, SteamSync.ended(SteamOffline("Steam didn't answer")))
        assertEquals(Status.SignInAgain, SteamSync.ended(SteamRefused(EResult.Expired)))
        assertEquals(31_000_000L, (SteamSync.ended(CloudSync.TooHeavy(31_000_000)) as Status.Heavy).bytes)
        assertEquals("Steam Cloud said Busy", (SteamSync.ended(IOException("Steam Cloud said Busy")) as Status.Failed).message)
        assertTrue(SteamSync.ended(IllegalStateException("x")) is Status.Failed)
    }

    @Test fun `the mark is green only when every named save is on both sides`() {
        assertEquals(CloudMark.DONE, cloudLook(Status.Synced(result())).mark)
        assertEquals("Synced", cloudLook(Status.Synced(result())).words)
        assertEquals("Synced, except 1 autosave", cloudLook(Status.Synced(result(later = arrayOf("_autosave1")))).words)
        val choose = cloudLook(Status.Choose(result(later = arrayOf("_autosave1", "base"))))
        assertEquals(CloudMark.NEEDS_YOU, choose.mark)
        assertEquals("Choose a save", choose.words)
        for (wrong in listOf(Status.Offline, Status.SignInAgain, Status.Failed("x"))) assertEquals(CloudMark.WRONG, cloudLook(wrong).mark)
        assertEquals(CloudMark.NONE, cloudLook(Status.SignedOut).mark)
        assertEquals("Syncing 42%", cloudLook(Status.Working("Uploading base", 0.42f)).words)
    }

    @Test fun `it tells what moved and which autosaves it left`() {
        assertNull(movedWords(result()))
        assertEquals("Got a and b from Steam, sent c.", movedWords(result(listOf("a", "b"), listOf("c"))))
        assertEquals("Sent 4 saves to Steam.", movedWords(result(sent = listOf("a", "b", "c", "d"))))
        assertEquals("Got Blueprints from Steam.", movedWords(result(got = listOf("Blueprints"))))
        assertEquals("Got Achievements from Steam.", movedWords(result(got = listOf(CloudAchievements.TITLE))))
        assertEquals("Sent 4 files to Steam.", movedWords(result(sent = listOf("a", "b", "c", "Blueprints"))))
        assertEquals("Sent 4 files to Steam.", movedWords(result(sent = listOf("a", "b", "c", CloudAchievements.MODDED_TITLE))))
        assertNull(autosaveWords(result(later = arrayOf("base"))))
        assertTrue(autosaveWords(result(later = arrayOf("_autosave2", "base")))!!.startsWith("_autosave2 is different"))
        assertTrue(autosaveWords(result(later = arrayOf("_autosave1", "_autosave2")))!!.startsWith("_autosave1 and _autosave2 are different"))
    }

    @Test fun `blueprint and achievement conflicts ask for the right file`() {
        val bp = CloudSync.Conflict(CloudSave("blueprint-storage-2.dat", "blueprint-storage-2.dat.zstd", "aa", 1, 2), File("blueprint-storage-2.dat"))
        val onlyBp = CloudSync.Result(emptyList(), emptyList(), listOf(bp))
        assertTrue(SteamSync.ended(onlyBp) is Status.Choose)
        assertEquals("Choose blueprints", cloudLook(Status.Choose(onlyBp)).words)
        val mixed = CloudSync.Result(emptyList(), emptyList(), listOf(bp, clash("base")))
        assertEquals("Choose for 2 files", cloudLook(Status.Choose(mixed)).words)

        val ach = CloudSync.Conflict(CloudSave("achievements.dat", "achievements.dat", "bb", 1, 2), File("achievements.dat"))
        val moddedAch = CloudSync.Conflict(CloudSave("achievements-modded.dat", "achievements-modded.dat", "cc", 1, 2), File("achievements-modded.dat"))
        assertEquals("Choose achievements", cloudLook(Status.Choose(CloudSync.Result(emptyList(), emptyList(), listOf(ach)))).words)
        assertEquals("Choose modded achievements", cloudLook(Status.Choose(CloudSync.Result(emptyList(), emptyList(), listOf(moddedAch)))).words)
        assertEquals("Choose for 2 files", cloudLook(Status.Choose(CloudSync.Result(emptyList(), emptyList(), listOf(ach, moddedAch)))).words)
    }

    @Test fun `achievementNote and cloudLook surface warnings cleanly`() {
        assertNull(achievementNote(result()))
        assertNull(achievementUnlockedWords(result()))
        assertEquals(
            "Unlocked 1 achievement on Steam.",
            achievementUnlockedWords(CloudSync.Result(emptyList(), emptyList(), emptyList(), achievementsUnlocked = listOf("Getting on track"))),
        )
        assertEquals(
            "Unlocked 2 achievements on Steam.",
            achievementNote(CloudSync.Result(emptyList(), emptyList(), emptyList(), achievementsUnlocked = listOf("A", "B"))),
        )
        assertEquals(
            "Warning text.",
            achievementNote(CloudSync.Result(emptyList(), emptyList(), emptyList(), achievementWarning = "Warning text.")),
        )
        assertEquals(
            "Unlocked 1 achievement on Steam. Warning text.",
            achievementNote(
                CloudSync.Result(
                    emptyList(),
                    emptyList(),
                    emptyList(),
                    achievementsUnlocked = listOf("A"),
                    achievementWarning = "Warning text.",
                )
            ),
        )
        val warnedSynced = CloudSync.Result(emptyList(), emptyList(), emptyList(), achievementWarning = "Couldn't unlock Steam achievements.")
        val look = cloudLook(Status.Synced(warnedSynced))
        assertEquals(CloudMark.NEEDS_YOU, look.mark)
        assertEquals("Synced, with warning", look.words)

        val warnedAutosave = CloudSync.Result(emptyList(), emptyList(), listOf(clash("_autosave1")), achievementWarning = "Warn")
        val autoLook = cloudLook(Status.Synced(warnedAutosave))
        assertEquals(CloudMark.NEEDS_YOU, autoLook.mark)
        assertEquals("Synced, except 1 autosave, with warning", autoLook.words)
    }

    @Test fun `watchedFiles includes achievement files and queue only when Steam achievements are enabled`() {
        val root = java.nio.file.Files.createTempDirectory("pf-sync-watch").toFile()
        try {
            val paths = app.pocketfoundry.core.system.Paths(File(root, "files"), File(root, "lib"))
            paths.saves.mkdirs()
            paths.gameData.mkdirs()
            File(paths.saves, "base.zip").writeBytes(byteArrayOf(1))
            File(paths.gameData, CloudBlueprints.FILE).writeBytes(byteArrayOf(2))

            // Toggling Steam achievements on changes watchedFiles even before any local achievement file exists.
            val offEmpty = SteamSync.watchedFiles(paths, syncAchievements = false)
            val onEmpty = SteamSync.watchedFiles(paths, syncAchievements = true)
            assertFalse(offEmpty == onEmpty)

            File(paths.gameData, CloudAchievements.FILE).writeBytes(byteArrayOf(3))
            File(paths.gameData, CloudAchievements.MODDED_FILE).writeBytes(byteArrayOf(4))
            AchievementQueue.enqueue(paths.achievementsQueue, "getting-on-track")

            // When disabled, local achievement file or queue edits do not change watchedFiles.
            assertEquals(offEmpty, SteamSync.watchedFiles(paths, syncAchievements = false))

            val onWithFiles = SteamSync.watchedFiles(paths, syncAchievements = true)
            assertTrue(onWithFiles.any { it.startsWith("${CloudAchievements.FILE}:") })
            assertTrue(onWithFiles.any { it.startsWith("${CloudAchievements.MODDED_FILE}:") })
            assertTrue(onWithFiles.any { it.startsWith("${paths.achievementsQueue.name}:") })
        } finally {
            root.deleteRecursively()
        }
    }
}
