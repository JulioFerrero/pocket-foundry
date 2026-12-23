package app.pocketfoundry.core.steam

import app.pocketfoundry.core.steam.SteamSync.Status
import app.pocketfoundry.ui.screens.saves.achievementNote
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
        assertTrue(vanilla.isGameFile)
        assertTrue(modded.isGameFile)
        assertFalse(CloudAchievements.isModded(vanilla.name))
        assertTrue(CloudAchievements.isModded(modded.name))
        assertFalse(vanilla.isBlueprint)
        assertFalse(vanilla.autosave)
    }

    @Test fun `backup paths keep vanilla and modded copies separate, handle uppercase names, and keep preserves bytes and timestamp`() {
        val dir = Files.createTempDirectory("ach-keep").toFile()
        try {
            val saved = Instant.parse("2026-12-23T10:00:00Z").toEpochMilli()
            val vanillaBackup = CloudAchievements.backup(dir, CloudAchievements.FILE, CloudAchievements.STEAM, saved, ZoneOffset.UTC)
            val moddedBackup = CloudAchievements.backup(dir, CloudAchievements.MODDED_FILE, CloudAchievements.STEAM, saved, ZoneOffset.UTC)
            val upperVanilla = CloudAchievements.backup(dir, "ACHIEVEMENTS.DAT", CloudAchievements.STEAM, saved, ZoneOffset.UTC)
            val mixedModded = CloudAchievements.backup(dir, "Achievements-Modded.DAT", CloudAchievements.STEAM, saved, ZoneOffset.UTC)
            assertEquals("achievements-steam-2026-12-23-100000.dat", vanillaBackup.name)
            assertEquals("achievements-modded-steam-2026-12-23-100000.dat", moddedBackup.name)
            assertEquals("achievements-steam-2026-12-23-100000.dat", upperVanilla.name)
            assertEquals("achievements-modded-steam-2026-12-23-100000.dat", mixedModded.name)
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

    @Test fun `resetToCurrent clears queued achievements, reports cleared count, and updates snapshot`() {
        val dir = Files.createTempDirectory("ach-reset").toFile()
        try {
            val current = File(dir, "achievements.dat").apply { writeBytes(byteArrayOf(7, 8, 9)) }
            val snapshot = File(dir, "achievements.before.dat").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val queue = File(dir, "achievements.queue")

            // Empty / missing queue reports 0 cleared.
            val emptyReset = AchievementQueue.resetToCurrent(current, snapshot, queue)
            assertEquals(0, emptyReset.cleared)
            assertNull(emptyReset.warning)
            assertArrayEquals(byteArrayOf(7, 8, 9), snapshot.readBytes())

            // Non-empty queue reports exact cleared count.
            snapshot.writeBytes(byteArrayOf(1, 2, 3))
            AchievementQueue.enqueue(queue, listOf("automate-this", "eco-unfriendly"))
            val reset = AchievementQueue.resetToCurrent(current, snapshot, queue)
            assertEquals(2, reset.cleared)
            assertNull(reset.warning)
            assertTrue(AchievementQueue.read(queue).isEmpty())
            assertFalse(queue.exists())
            assertArrayEquals(byteArrayOf(7, 8, 9), snapshot.readBytes())

            // Non-empty directory blocks deletion/overwrite and produces warnings with 0 cleared.
            val badQueue = File(dir, "bad.queue").apply { mkdirs(); File(this, "keep").writeText("x") }
            val badSnapshot = File(dir, "bad.snap").apply { mkdirs(); File(this, "keep").writeText("x") }
            val badReset = AchievementQueue.resetToCurrent(current, badSnapshot, badQueue)
            assertEquals(0, badReset.cleared)
            assertNotNull(badReset.warning)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `syncSnapshot advances existing snapshot without creating missing baseline or touching queue`() {
        val dir = Files.createTempDirectory("ach-sync-snap").toFile()
        try {
            val current = File(dir, "achievements.dat").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val missingSnapshot = File(dir, "missing.before.dat")
            val queue = File(dir, "achievements.queue")
            AchievementQueue.enqueue(queue, listOf("automate-this"))

            assertNull(AchievementQueue.syncSnapshot(current, missingSnapshot))
            assertFalse(missingSnapshot.exists())
            assertEquals(listOf("automate-this"), AchievementQueue.read(queue))

            val snapshot = File(dir, "achievements.before.dat").apply { writeBytes(byteArrayOf(9)) }
            assertNull(AchievementQueue.syncSnapshot(current, snapshot))
            assertArrayEquals(byteArrayOf(1, 2, 3), snapshot.readBytes())
            assertEquals(listOf("automate-this"), AchievementQueue.read(queue))

            current.delete()
            assertNull(AchievementQueue.syncSnapshot(current, snapshot))
            assertEquals(0L, snapshot.length())
            assertEquals(listOf("automate-this"), AchievementQueue.read(queue))

            val badSnapshot = File(dir, "bad.snap").apply { mkdirs(); File(this, "keep").writeText("x") }
            assertNotNull(AchievementQueue.syncSnapshot(current, badSnapshot))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `achievementPlan gates sync, snapshot advance, cloud reset, and skip correctly`() {
        assertEquals(
            CloudSync.AchievementPlan.SKIP,
            CloudSync.achievementPlan(hasFiles = false, downloadedVanilla = true, conflictedVanilla = false, syncToSteam = true),
        )
        assertEquals(
            CloudSync.AchievementPlan.RESET_FROM_CLOUD,
            CloudSync.achievementPlan(hasFiles = true, downloadedVanilla = true, conflictedVanilla = false, syncToSteam = true),
        )
        assertEquals(
            CloudSync.AchievementPlan.SKIP,
            CloudSync.achievementPlan(hasFiles = true, downloadedVanilla = true, conflictedVanilla = false, syncToSteam = false),
        )
        // Modded-only download leaves downloadedVanilla = false, so queue is not reset.
        assertEquals(
            CloudSync.AchievementPlan.SYNC_TO_STEAM,
            CloudSync.achievementPlan(hasFiles = true, downloadedVanilla = false, conflictedVanilla = false, syncToSteam = true),
        )
        assertEquals(
            CloudSync.AchievementPlan.SKIP,
            CloudSync.achievementPlan(hasFiles = true, downloadedVanilla = false, conflictedVanilla = false, syncToSteam = false),
        )
        assertEquals(
            CloudSync.AchievementPlan.INIT_FROM_CLOUD,
            CloudSync.achievementPlan(
                hasFiles = true,
                downloadedVanilla = false,
                conflictedVanilla = true,
                syncToSteam = true,
                needsInit = true,
            ),
        )
        assertEquals(
            CloudSync.AchievementPlan.SKIP,
            CloudSync.achievementPlan(
                hasFiles = true,
                downloadedVanilla = false,
                conflictedVanilla = false,
                syncToSteam = false,
                needsInit = true,
            ),
        )
        assertEquals(
            CloudSync.AchievementPlan.SKIP,
            CloudSync.achievementPlan(hasFiles = true, downloadedVanilla = false, conflictedVanilla = true, syncToSteam = true),
        )
        assertEquals(
            CloudSync.AchievementPlan.SKIP,
            CloudSync.achievementPlan(hasFiles = true, downloadedVanilla = false, conflictedVanilla = true, syncToSteam = false),
        )
        assertEquals(
            CloudSync.AchievementPlan.DISCARD_FROM_CLOUD,
            CloudSync.achievementPlan(
                hasFiles = true,
                downloadedVanilla = false,
                conflictedVanilla = false,
                syncToSteam = true,
                discarding = true,
            ),
        )
        assertEquals(
            CloudSync.AchievementPlan.SKIP,
            CloudSync.achievementPlan(
                hasFiles = true,
                downloadedVanilla = false,
                conflictedVanilla = false,
                syncToSteam = true,
                postponing = true,
            ),
        )
        // When Steam achievements are disabled, discard/init/sync are all skipped completely.
        assertEquals(
            CloudSync.AchievementPlan.SKIP,
            CloudSync.achievementPlan(
                hasFiles = true,
                downloadedVanilla = false,
                conflictedVanilla = false,
                syncToSteam = false,
                discarding = true,
            ),
        )
        assertEquals(
            CloudSync.AchievementPlan.DISCARD_FROM_CLOUD,
            CloudSync.achievementPlan(
                hasFiles = true,
                downloadedVanilla = false,
                conflictedVanilla = true,
                syncToSteam = true,
                discarding = true,
            ),
        )
        assertEquals(
            CloudSync.AchievementPlan.SKIP,
            CloudSync.achievementPlan(
                hasFiles = true,
                downloadedVanilla = false,
                conflictedVanilla = true,
                syncToSteam = false,
                discarding = true,
            ),
        )
    }

    @Test fun `discardWithoutCloud backs up and deletes local achievements_dat, clears queue, and resets snapshot`() {
        val dir = Files.createTempDirectory("ach-discard-no-cloud").toFile()
        try {
            val saved = Instant.parse("2026-12-23T11:00:00Z").toEpochMilli()
            val current = File(dir, CloudAchievements.FILE).apply {
                writeBytes(byteArrayOf(10, 20, 30))
                setLastModified(saved)
            }
            val snapshot = File(dir, "achievements.before.dat").apply { writeBytes(byteArrayOf(1, 2)) }
            val queue = File(dir, "achievements.queue")
            AchievementQueue.enqueue(queue, listOf("automate-this", "eco-unfriendly"))

            val outcome = CloudSync.discardWithoutCloud(dir, current, snapshot, queue)
            assertFalse(current.exists())
            assertTrue(AchievementQueue.read(queue).isEmpty())
            assertEquals(2, outcome.cleared)
            assertNull(outcome.warning)
            assertEquals("No achievements.dat in Steam Cloud; backed up and removed local copy.", outcome.note)
            assertTrue(snapshot.exists() && snapshot.length() == 0L)

            val backup = CloudAchievements.backup(dir, CloudAchievements.FILE, CloudAchievements.PHONE, saved)
            assertTrue(backup.isFile)
            assertArrayEquals(byteArrayOf(10, 20, 30), backup.readBytes())

            // When deleting the local file fails, report a warning and leave note null.
            current.writeBytes(byteArrayOf(40, 50))
            val failedOutcome = CloudSync.discardWithoutCloud(dir, current, snapshot, queue) { false }
            assertTrue(current.exists())
            assertNull(failedOutcome.note)
            assertEquals("Couldn't remove local achievements.dat after discarding.", failedOutcome.warning)
            assertArrayEquals(byteArrayOf(40, 50), snapshot.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `cloud wording describes achievement file conflicts, transfers, and cleared notes`() {
        val vanillaConflict = CloudSync.Conflict(ach(CloudAchievements.FILE), File(CloudAchievements.FILE))
        val moddedConflict = CloudSync.Conflict(ach(CloudAchievements.MODDED_FILE), File(CloudAchievements.MODDED_FILE))
        assertEquals("Choose achievements", cloudLook(Status.Choose(CloudSync.Result(emptyList(), emptyList(), listOf(vanillaConflict)))).words)
        assertEquals("Choose modded achievements", cloudLook(Status.Choose(CloudSync.Result(emptyList(), emptyList(), listOf(moddedConflict)))).words)
        assertEquals("Choose for 2 files", cloudLook(Status.Choose(CloudSync.Result(emptyList(), emptyList(), listOf(vanillaConflict, moddedConflict)))).words)
        assertEquals("Sent 4 files to Steam.", movedWords(CloudSync.Result(emptyList(), listOf("a", "b", "c", "Achievements"), emptyList())))
        assertEquals("Got Modded achievements from Steam.", movedWords(CloudSync.Result(listOf("Modded achievements"), emptyList(), emptyList())))
        assertEquals(
            "Got Achievements and Blueprints from Steam, sent base and 2 achievements.",
            movedWords(
                CloudSync.Result(
                    got = listOf("Achievements", "Blueprints"),
                    sent = listOf("base"),
                    later = emptyList(),
                    achievements = 2,
                )
            ),
        )
        assertEquals(
            "Cleared 1 queued achievement after updating from Steam Cloud.",
            achievementNote(CloudSync.Result(emptyList(), emptyList(), emptyList(), clearedAchievements = 1)),
        )
        assertEquals(
            "Cleared 3 queued achievements after updating from Steam Cloud. 2 achievements left in queue. Achievement check postponed to the next sync. Heads up.",
            achievementNote(
                CloudSync.Result(
                    emptyList(),
                    emptyList(),
                    emptyList(),
                    postponedAchievements = 2,
                    achievementWarning = "Heads up.",
                    clearedAchievements = 3,
                    achievementNote = "Achievement check postponed to the next sync.",
                )
            ),
        )
    }
}
