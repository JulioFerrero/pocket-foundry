package app.pocketfoundry.core.steam

import app.pocketfoundry.core.steam.SteamSync.Status
import app.pocketfoundry.ui.screens.saves.CloudMark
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
        assertEquals("Sent 4 files to Steam.", movedWords(result(sent = listOf("a", "b", "c", "Blueprints"))))
        assertNull(autosaveWords(result(later = arrayOf("base"))))
        assertTrue(autosaveWords(result(later = arrayOf("_autosave2", "base")))!!.startsWith("_autosave2 is different"))
        assertTrue(autosaveWords(result(later = arrayOf("_autosave1", "_autosave2")))!!.startsWith("_autosave1 and _autosave2 are different"))
    }

    @Test fun `blueprint conflicts ask for blueprints instead of a save`() {
        val bp = CloudSync.Conflict(CloudSave("blueprint-storage-2.dat", "blueprint-storage-2.dat.zstd", "aa", 1, 2), File("blueprint-storage-2.dat"))
        val onlyBp = CloudSync.Result(emptyList(), emptyList(), listOf(bp))
        assertTrue(SteamSync.ended(onlyBp) is Status.Choose)
        assertEquals("Choose blueprints", cloudLook(Status.Choose(onlyBp)).words)
        val mixed = CloudSync.Result(emptyList(), emptyList(), listOf(bp, clash("base")))
        assertEquals("Choose for 2 files", cloudLook(Status.Choose(mixed)).words)
    }

    @Test fun `postponing achievements keeps Choose status when named save conflicts remain`() {
        val pending = listOf(AchievementSync.Item("eco-unfriendly", "Eco unfriendly", null))
        val withConflict = CloudSync.Result(
            got = emptyList(),
            sent = emptyList(),
            later = listOf(clash("_autosave1"), clash("base")),
            pendingAchievements = pending,
            postponedAchievements = 1,
            achievementWarning = "note",
        )
        SteamSync.postponeAchievements(withConflict)
        val choose = SteamSync.status
        assertTrue(choose is Status.Choose)
        choose as Status.Choose
        assertTrue(choose.result.pendingAchievements.isEmpty())
        assertEquals(2, choose.result.postponedAchievements)
        assertEquals("note", choose.result.achievementWarning)

        val onlyAutosave = CloudSync.Result(
            got = emptyList(),
            sent = emptyList(),
            later = listOf(clash("_autosave1")),
            pendingAchievements = pending,
            postponedAchievements = 0,
        )
        SteamSync.postponeAchievements(onlyAutosave)
        val synced = SteamSync.status
        assertTrue(synced is Status.Synced)
        synced as Status.Synced
        assertTrue(synced.result.pendingAchievements.isEmpty())
        assertEquals(1, synced.result.postponedAchievements)
    }
}
