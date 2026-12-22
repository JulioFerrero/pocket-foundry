package app.pocketfoundry.core.steam

import app.pocketfoundry.core.steam.CloudSaves.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CloudBlueprintsTest {
    private fun bp(name: String = "blueprint-storage-2.dat", path: String = "$name.zstd", sha: String = "aa") =
        CloudSave(name, path, sha, time = 1, size = 2)

    @Test fun `blueprint library name comes from Steam remote storage path`() {
        assertEquals("blueprint-storage-2.dat", CloudBlueprints.localName("blueprint-storage-2.dat.zstd"))
        assertEquals("blueprint-storage-2.dat", CloudBlueprints.localName("BLUEPRINT-STORAGE-2.DAT.ZSTD"))
        assertEquals("blueprint-storage-2.dat", CloudBlueprints.localName("remote/blueprint-storage-2.dat.zstd"))
        assertEquals("blueprint-storage-2.dat", CloudBlueprints.localName("%GameInstall%remote\\blueprint-storage-2.dat.zstd"))
    }

    @Test fun `other cloud files, legacy 1_1 storage, and backups are ignored`() {
        assertNull(CloudBlueprints.localName("blueprint-storage.dat.zstd"))
        assertNull(CloudBlueprints.localName("blueprint-storage-2.dat"))
        assertNull(CloudBlueprints.localName("blueprint-storage-backup.dat.zstd"))
        assertNull(CloudBlueprints.localName("old/blueprint-storage-2.dat.zstd"))
        assertNull(CloudBlueprints.localName("config.ini"))
        assertNull(CloudBlueprints.localName("%WinAppDataRoaming%Factorio/saves/base.zip"))
    }

    @Test fun `titles and flags match blueprint storage file`() {
        assertTrue(CloudBlueprints.isBlueprint("blueprint-storage-2.dat"))
        assertTrue(CloudBlueprints.isBlueprint("BLUEPRINT-STORAGE-2.DAT"))
        assertFalse(CloudBlueprints.isBlueprint("blueprint-storage.dat"))
        assertFalse(CloudBlueprints.isBlueprint("base.zip"))
        assertEquals("Blueprints", bp().title)
        assertTrue(bp().isBlueprint)
        assertFalse(bp().autosave)
    }

    @Test fun `step compares cloud zstd sha and local dat sha independently`() {
        assertEquals(Step.SAME, CloudBlueprints.step(null, null, null, null))
        assertEquals(Step.SAME, CloudBlueprints.step("z1", "d1", "z1", "d1"))
        assertEquals(Step.GET, CloudBlueprints.step("z1", null, null, null))
        assertEquals(Step.PUT, CloudBlueprints.step(null, "d1", null, null))
        assertEquals(Step.GET, CloudBlueprints.step("z2", "d1", "z1", "d1"))
        assertEquals(Step.PUT, CloudBlueprints.step("z1", "d2", "z1", "d1"))
        assertEquals(Step.BOTH_CHANGED, CloudBlueprints.step("z2", "d2", "z1", "d1"))
        assertEquals(Step.BOTH_CHANGED, CloudBlueprints.step("z1", "d1", null, null))
        assertEquals(Step.DELETED, CloudBlueprints.step(null, "d1", "z1", "d1"))
        assertEquals(Step.DELETED, CloudBlueprints.step("z1", null, "z1", "d1"))
        assertEquals(Step.PUT, CloudBlueprints.step(null, "d2", "z1", "d1"))
        assertEquals(Step.GET, CloudBlueprints.step("z2", null, "z1", "d1"))
    }

    @Test fun `localFile returns blueprint-storage-2_dat only when present`() {
        val dir = Files.createTempDirectory("bp").toFile()
        try {
            assertNull(CloudBlueprints.localFile(dir))
            File(dir, "blueprint-storage.dat").writeBytes(byteArrayOf(4))
            assertNull(CloudBlueprints.localFile(dir))
            val modern = File(dir, "blueprint-storage-2.dat").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            assertEquals(modern, CloudBlueprints.localFile(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    private val vault = object : Vault {
        override fun seal(secret: String) = secret.reversed()
        override fun open(sealed: String): String? = sealed.reversed()
    }

    @Test fun `SteamState keeps syncedCloud across restarts and clears it on sign out`() {
        val file = File(Files.createTempDirectory("steam-bp").toFile(), "steam.json")
        SteamState(file, vault).apply {
            account = SteamState.Account("player", "token-1")
            synced["blueprint-storage-2.dat"] = "local-sha"
            syncedCloud["blueprint-storage-2.dat"] = "cloud-zstd-sha"
            save()
        }
        val again = SteamState(file, vault)
        assertEquals("local-sha", again.synced["blueprint-storage-2.dat"])
        assertEquals("cloud-zstd-sha", again.syncedCloud["blueprint-storage-2.dat"])
        again.signOut()
        with(SteamState(file, vault)) {
            assertEquals(emptyMap<String, String>(), synced)
            assertEquals(emptyMap<String, String>(), syncedCloud)
        }
    }
}
