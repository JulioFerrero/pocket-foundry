package app.pocketfoundry.core.steam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

class CloudAchievementsTest {
    private fun progress(vararg version: Int, size: Int = 100): File =
        File.createTempFile("achievements", ".dat").apply {
            deleteOnExit()
            writeBytes(ByteArray(size).also { bytes ->
                version.forEachIndexed { at, part ->
                    bytes[at * 2] = part.toByte()
                    bytes[at * 2 + 1] = (part shr 8).toByte()
                }
            })
        }

    @Test fun `progress from an older Factorio or a smaller file was started over`() {
        val synced = progress(2, 1, 24, 0)
        assertTrue(CloudAchievements.startedOver(progress(2, 1, 23, 0, size = 500), synced))
        assertTrue(CloudAchievements.startedOver(progress(2, 1, 24, 0, size = 60), synced))
        assertTrue(CloudAchievements.startedOver(progress(2, size = 3), synced))
        assertFalse(CloudAchievements.startedOver(progress(2, 1, 24, 0, size = 100), synced))
        assertFalse(CloudAchievements.startedOver(progress(2, 1, 25, 0, size = 140), synced))
        assertFalse(CloudAchievements.startedOver(progress(2, 1, 256, 0), synced))
    }

    @Test fun `achievement file names come from Steam remote storage root or remote folder`() {
        assertEquals("achievements.dat", CloudAchievements.localName("achievements.dat"))
        assertEquals("achievements.dat", CloudAchievements.localName("ACHIEVEMENTS.DAT"))
        assertEquals("achievements.dat", CloudAchievements.localName("remote/achievements.dat"))
        assertEquals("achievements.dat", CloudAchievements.localName("%GameInstall%remote\\achievements.dat"))
        assertEquals("achievements-modded.dat", CloudAchievements.localName("achievements-modded.dat"))
        assertEquals("achievements-modded.dat", CloudAchievements.localName("remote/achievements-modded.dat"))
    }

    @Test fun `other cloud files and nested paths are ignored`() {
        assertNull(CloudAchievements.localName("old/achievements.dat"))
        assertNull(CloudAchievements.localName("achievements.dat.zstd"))
        assertNull(CloudAchievements.localName("blueprint-storage-2.dat.zstd"))
        assertNull(CloudAchievements.localName("%WinAppDataRoaming%Factorio/saves/base.zip"))
    }

    @Test fun `titles, file types, and flags match saves, blueprints, and achievement files`() {
        assertTrue(CloudAchievements.isAchievementFile("achievements.dat"))
        assertTrue(CloudAchievements.isAchievementFile("ACHIEVEMENTS-MODDED.DAT"))
        assertFalse(CloudAchievements.isAchievementFile("base.zip"))
        assertEquals("Achievements", CloudAchievements.titleOrNull("achievements.dat"))
        assertEquals("Modded achievements", CloudAchievements.titleOrNull("achievements-modded.dat"))
        assertNull(CloudAchievements.titleOrNull("base.zip"))

        assertEquals(CloudFileType.SAVE, CloudSaves.fileType("base.zip"))
        assertEquals(CloudFileType.BLUEPRINT, CloudSaves.fileType("blueprint-storage-2.dat"))
        assertEquals(CloudFileType.ACHIEVEMENT, CloudSaves.fileType("achievements.dat"))
        assertEquals(CloudFileType.ACHIEVEMENT, CloudSaves.fileType("ACHIEVEMENTS-MODDED.DAT"))

        val save = CloudSave("base.zip", "Factorio/saves/base.zip", "00", time = 1, size = 2)
        val autosave = CloudSave("_autosave1.zip", "Factorio/saves/_autosave1.zip", "11", time = 1, size = 2)
        val blueprint = CloudSave("blueprint-storage-2.dat", "blueprint-storage-2.dat.zstd", "22", time = 1, size = 2)
        val vanilla = CloudSave("achievements.dat", "achievements.dat", "aa", time = 1, size = 2)
        val modded = CloudSave("achievements-modded.dat", "achievements-modded.dat", "bb", time = 1, size = 2)

        assertEquals(CloudFileType.SAVE, save.type)
        assertNull(save.type.backups)
        assertFalse(save.isGameFile)
        assertFalse(save.autosave)
        assertTrue(autosave.autosave)
        assertEquals(CloudFileType.BLUEPRINT, blueprint.type)
        assertEquals(CloudBlueprints.BACKUPS, blueprint.type.backups)
        assertTrue(blueprint.isBlueprint)
        assertTrue(blueprint.isGameFile)
        assertEquals(CloudFileType.ACHIEVEMENT, vanilla.type)
        assertEquals(CloudAchievements.BACKUPS, vanilla.type.backups)
        assertTrue(vanilla.isGameFile)
        assertFalse(vanilla.isBlueprint)
        assertEquals("Achievements", vanilla.title)
        assertEquals(CloudFileType.ACHIEVEMENT, modded.type)
        assertEquals("Modded achievements", modded.title)
    }

    @Test fun `localFiles returns only existing achievement files`() {
        val dir = Files.createTempDirectory("pf-ach-local").toFile()
        try {
            assertTrue(CloudAchievements.localFiles(dir).isEmpty())
            val vanilla = File(dir, CloudAchievements.FILE).apply { writeBytes(byteArrayOf(1)) }
            assertEquals(listOf(vanilla), CloudAchievements.localFiles(dir))
            val modded = File(dir, CloudAchievements.MODDED_FILE).apply { writeBytes(byteArrayOf(2)) }
            assertEquals(listOf(vanilla, modded), CloudAchievements.localFiles(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `case folding uses Locale ROOT under Turkish locale`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("achievements.dat", CloudAchievements.localName("ACHIEVEMENTS.DAT"))
            assertEquals("achievements-modded.dat", CloudAchievements.localName("ACHIEVEMENTS-MODDED.DAT"))
            assertEquals("blueprint-storage-2.dat", CloudBlueprints.localName("BLUEPRINT-STORAGE-2.DAT.ZSTD"))
            assertEquals("MAIN.ZIP", CloudSaves.saveName("%WinAppDataRoaming%FACTORIO/SAVES/MAIN.ZIP"))
            assertEquals("main.zip", CloudSaves.key("MAIN.ZIP"))
            assertEquals("item.zip", CloudSaves.key("ITEM.ZIP"))
            val saved = Instant.parse("2026-12-22T21:54:22Z").toEpochMilli()
            assertEquals(
                "achievements-steam-2026-12-22-215422.dat",
                CloudAchievements.backup(File("/tmp"), "ACHIEVEMENTS.DAT", CloudSaves.STEAM, saved, ZoneOffset.UTC).name,
            )
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test fun `backups keep file stem, owner, timestamp, and contents`() {
        val dir = Files.createTempDirectory("pf-ach-keep").toFile()
        try {
            val saved = Instant.parse("2026-12-22T21:54:22Z").toEpochMilli()
            assertEquals(
                "achievements-steam-2026-12-22-215422.dat",
                CloudAchievements.backup(dir, CloudAchievements.FILE, CloudSaves.STEAM, saved, ZoneOffset.UTC).name,
            )
            assertEquals(
                "achievements-modded-phone-2026-12-22-215422.dat",
                CloudAchievements.backup(dir, CloudAchievements.MODDED_FILE, CloudSaves.PHONE, saved, ZoneOffset.UTC).name,
            )
            val file = File(dir, CloudAchievements.FILE).apply {
                writeBytes(byteArrayOf(4, 5, 6))
                setLastModified(saved)
            }
            CloudAchievements.keep(dir, file)
            val kept = File(dir, CloudAchievements.BACKUPS).listFiles().orEmpty()
            assertEquals(1, kept.size)
            assertEquals(listOf<Byte>(4, 5, 6), kept.single().readBytes().toList())
            assertEquals(saved, kept.single().lastModified())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `SteamState persists lastAccount across SignInAgain, resets sync history on account switch, and clears on signOut`() {
        val dir = Files.createTempDirectory("pf-steam-state").toFile()
        try {
            val file = File(dir, "steam.json")
            val vault = object : Vault {
                override fun seal(secret: String): String = "enc:$secret"
                override fun open(sealed: String): String? = sealed.removePrefix("enc:").takeIf { sealed.startsWith("enc:") }
            }
            val state = SteamState(file, vault)
            assertFalse(state.signIn(SteamState.Account("alice", "tok"), guard = "g1"))
            state.lastSync = 1234L
            state.synced["base.zip"] = "sha-a"
            state.syncedCloud["blueprint-storage-2.dat"] = "sha-bp"
            state.save()
            assertEquals("alice", state.lastAccount)

            // Simulate Status.SignInAgain clearing active account while keeping lastAccount and sync history.
            state.account = null
            state.save()
            val reloaded = SteamState(file, vault)
            assertNull(reloaded.account)
            assertEquals("alice", reloaded.lastAccount)

            // Re-signing into the SAME account (case-insensitive) preserves sync history.
            assertFalse(reloaded.signIn(SteamState.Account("Alice", "tok2")))
            assertEquals(1234L, reloaded.lastSync)
            assertEquals("sha-a", reloaded.synced["base.zip"])

            // Switching to a DIFFERENT account after SignInAgain clears previous sync history, guards, and invokes onSwitch before publishing the new account.
            reloaded.account = null
            reloaded.save()
            var accountDuringSwitch: String? = "unset"
            assertTrue(
                reloaded.signIn(SteamState.Account("bob", "tok3"), guard = "g2") {
                    accountDuringSwitch = reloaded.account?.name
                }
            )
            assertNull(accountDuringSwitch)
            assertEquals("bob", reloaded.lastAccount)
            assertEquals(0L, reloaded.lastSync)
            assertTrue(reloaded.synced.isEmpty())
            assertTrue(reloaded.syncedCloud.isEmpty())
            assertNull(reloaded.guard("alice"))
            assertEquals("g2", reloaded.guard("bob"))

            // Steam Guard lookup/storage is locale-independent (Turkish 'I' -> 'i', not dotless 'ı').
            val prevLocale = Locale.getDefault()
            try {
                Locale.setDefault(Locale.forLanguageTag("tr-TR"))
                reloaded.keepGuard("Ivan", "guard-ivan")
                assertEquals("guard-ivan", reloaded.guard("ivan"))
                assertEquals("guard-ivan", reloaded.guard("IVAN"))
                reloaded.save()
                val trReloaded = SteamState(file, vault)
                assertEquals("guard-ivan", trReloaded.guard("Ivan"))
            } finally {
                Locale.setDefault(prevLocale)
            }

            reloaded.signOut()
            assertNull(reloaded.lastAccount)
            assertNull(SteamState(file, vault).lastAccount)

            // Active account.name takes precedence over a stale lastAccount field.
            file.writeText("""{"loginId":1,"lastAccount":"stale","account":{"name":"carol","token":"enc:tok"}}""")
            assertEquals("carol", SteamState(file, vault).lastAccount)

            // Legacy steam.json lacking "lastAccount" still preserves account name when vault decryption fails.
            file.writeText("""{"loginId":1,"account":{"name":"bob","token":"unreadable"}}""")
            val failingVault = object : Vault {
                override fun seal(secret: String): String = secret
                override fun open(sealed: String): String? = null
            }
            val legacy = SteamState(file, failingVault)
            assertNull(legacy.account)
            assertEquals("bob", legacy.lastAccount)
        } finally {
            dir.deleteRecursively()
        }
    }
}
