package app.pocketfoundry.core.steam

import app.pocketfoundry.core.steam.SteamSync.Status
import app.pocketfoundry.ui.screens.saves.cloudLook
import app.pocketfoundry.ui.screens.saves.movedWords
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset

class CloudAchievementsTest {
    private fun ach(name: String = CloudAchievements.FILE, path: String = name, sha: String = "aa") =
        CloudSave(name, path, sha, time = 1, size = 2)

    @Test fun `localName matches Factorio achievement files in root or remote folder`() {
        assertEquals("achievements.dat", CloudAchievements.localName("achievements.dat"))
        assertEquals("achievements.dat", CloudAchievements.localName("remote/achievements.dat"))
        assertEquals("achievements.dat", CloudAchievements.localName("%GameInstall%remote\\ACHIEVEMENTS.DAT"))
        assertEquals("achievements-modded.dat", CloudAchievements.localName("achievements-modded.dat"))
        assertEquals("achievements-modded.dat", CloudAchievements.localName("remote/achievements-modded.dat"))
        assertEquals("achievements-modded.dat", CloudAchievements.localName("%GameInstall%remote\\ACHIEVEMENTS-MODDED.DAT"))
    }

    @Test fun `unrelated cloud files are ignored`() {
        assertNull(CloudAchievements.localName("achievements.dat.zstd"))
        assertNull(CloudAchievements.localName("achievements-modded.dat.zstd"))
        assertNull(CloudAchievements.localName("old/achievements.dat"))
        assertNull(CloudAchievements.localName("blueprint-storage-2.dat.zstd"))
        assertNull(CloudAchievements.localName("%WinAppDataRoaming%Factorio/saves/base.zip"))
    }

    @Test fun `titles and flags match vanilla and modded achievement files`() {
        val vanilla = ach(CloudAchievements.FILE)
        val modded = ach(CloudAchievements.MODDED_FILE)
        assertEquals("Achievements", vanilla.title)
        assertEquals("Modded achievements", modded.title)
        assertTrue(vanilla.isAchievement)
        assertTrue(modded.isAchievement)
        assertFalse(CloudAchievements.isModded(vanilla.name))
        assertTrue(CloudAchievements.isModded(modded.name))
        assertFalse(vanilla.isBlueprint)
        assertFalse(vanilla.autosave)
    }

    @Test fun `backup paths keep vanilla and modded copies separate and keep preserves bytes and timestamp`() {
        val dir = Files.createTempDirectory("ach-keep").toFile()
        try {
            val saved = Instant.parse("2026-12-23T10:00:00Z").toEpochMilli()
            val vanillaBackup = CloudAchievements.backup(dir, CloudAchievements.FILE, CloudAchievements.STEAM, saved, ZoneOffset.UTC)
            val moddedBackup = CloudAchievements.backup(dir, CloudAchievements.MODDED_FILE, CloudAchievements.STEAM, saved, ZoneOffset.UTC)
            assertEquals("achievements-steam-2026-12-23-100000.dat", vanillaBackup.name)
            assertEquals("achievements-modded-steam-2026-12-23-100000.dat", moddedBackup.name)
            assertNotEquals(vanillaBackup, moddedBackup)

            val local = File(dir, CloudAchievements.FILE).apply { writeBytes(byteArrayOf(1, 2, 3)); setLastModified(saved) }
            val localModded = File(dir, CloudAchievements.MODDED_FILE).apply { writeBytes(byteArrayOf(4, 5)); setLastModified(saved) }
            CloudAchievements.keep(dir, local)
            CloudAchievements.keep(dir, localModded)
            assertEquals(listOf(local, localModded), CloudAchievements.localFiles(dir))

            val keptVanilla = CloudAchievements.backup(dir, CloudAchievements.FILE, CloudAchievements.PHONE, saved)
            val keptModded = CloudAchievements.backup(dir, CloudAchievements.MODDED_FILE, CloudAchievements.PHONE, saved)
            assertArrayEquals(byteArrayOf(1, 2, 3), keptVanilla.readBytes())
            assertArrayEquals(byteArrayOf(4, 5), keptModded.readBytes())
            assertEquals(saved, keptVanilla.lastModified())
            assertEquals(saved, keptModded.lastModified())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `resetToCurrent clears queued achievements and updates snapshot to downloaded cloud file`() {
        val dir = Files.createTempDirectory("ach-reset").toFile()
        try {
            val current = File(dir, "achievements.dat").apply { writeBytes(byteArrayOf(7, 8, 9)) }
            val snapshot = File(dir, "achievements.before.dat").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val queue = File(dir, "achievements.queue")
            AchievementQueue.enqueue(queue, listOf("automate-this", "eco-unfriendly"))

            assertNull(AchievementQueue.resetToCurrent(current, snapshot, queue))
            assertTrue(AchievementQueue.read(queue).isEmpty())
            assertFalse(queue.exists())
            assertArrayEquals(byteArrayOf(7, 8, 9), snapshot.readBytes())

            // Non-empty directory blocks deletion/overwrite and produces warnings.
            val badQueue = File(dir, "bad.queue").apply { mkdirs(); File(this, "keep").writeText("x") }
            val badSnapshot = File(dir, "bad.snap").apply { mkdirs(); File(this, "keep").writeText("x") }
            assertNotNull(AchievementQueue.resetToCurrent(current, badSnapshot, badQueue))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `cloud wording describes achievement file conflicts and transfers`() {
        val vanillaConflict = CloudSync.Conflict(ach(CloudAchievements.FILE), File(CloudAchievements.FILE))
        val moddedConflict = CloudSync.Conflict(ach(CloudAchievements.MODDED_FILE), File(CloudAchievements.MODDED_FILE))
        assertEquals("Choose achievements", cloudLook(Status.Choose(CloudSync.Result(emptyList(), emptyList(), listOf(vanillaConflict)))).words)
        assertEquals("Choose modded achievements", cloudLook(Status.Choose(CloudSync.Result(emptyList(), emptyList(), listOf(moddedConflict)))).words)
        assertEquals("Choose for 2 files", cloudLook(Status.Choose(CloudSync.Result(emptyList(), emptyList(), listOf(vanillaConflict, moddedConflict)))).words)
        assertEquals("Sent 4 files to Steam.", movedWords(CloudSync.Result(emptyList(), listOf("a", "b", "c", "Achievements"), emptyList())))
        assertEquals("Got Modded achievements from Steam.", movedWords(CloudSync.Result(listOf("Modded achievements"), emptyList(), emptyList())))
    }
}
