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
    private fun bp(name: String, path: String = "$name.zstd", sha: String = "aa") =
        CloudSave(name, path, sha, time = 1, size = 2)

    @Test fun `blueprint library names come from Steam remote storage paths`() {
        assertEquals("blueprint-storage-2.dat", CloudBlueprints.localName("blueprint-storage-2.dat.zstd"))
        assertEquals("blueprint-storage-2.dat", CloudBlueprints.localName("BLUEPRINT-STORAGE-2.DAT.ZSTD"))
        assertEquals("blueprint-storage-2.dat", CloudBlueprints.localName("remote/blueprint-storage-2.dat.zstd"))
        assertEquals("blueprint-storage-2.dat", CloudBlueprints.localName("%GameInstall%remote\\blueprint-storage-2.dat.zstd"))
        assertEquals("blueprint-storage.dat", CloudBlueprints.localName("blueprint-storage.dat.zstd"))
        assertEquals("blueprint-storage.dat", CloudBlueprints.localName("remote/blueprint-storage.dat.zstd"))
    }

    @Test fun `other cloud files and backups are ignored`() {
        assertNull(CloudBlueprints.localName("blueprint-storage-2.dat"))
        assertNull(CloudBlueprints.localName("blueprint-storage-backup.dat.zstd"))
        assertNull(CloudBlueprints.localName("old/blueprint-storage-2.dat.zstd"))
        assertNull(CloudBlueprints.localName("config.ini"))
        assertNull(CloudBlueprints.localName("%WinAppDataRoaming%Factorio/saves/base.zip"))
    }

    @Test fun `titles and flags match blueprint storage files`() {
        assertTrue(CloudBlueprints.isBlueprint("blueprint-storage-2.dat"))
        assertTrue(CloudBlueprints.isBlueprint("BLUEPRINT-STORAGE.DAT"))
        assertFalse(CloudBlueprints.isBlueprint("base.zip"))
        assertEquals("Blueprints", bp("blueprint-storage-2.dat").title)
        assertEquals("Blueprints (1.1)", bp("blueprint-storage.dat").title)
        assertTrue(bp("blueprint-storage-2.dat").isBlueprint)
        assertFalse(bp("blueprint-storage-2.dat").autosave)
    }

    @Test fun `Factorio 2 prefers blueprint-storage-2 and falls back to 1_1 only when missing`() {
        val modern = bp("blueprint-storage-2.dat")
        val legacy = bp("blueprint-storage.dat")
        assertEquals(listOf("blueprint-storage-2.dat"), CloudBlueprints.active("2.0.28", listOf(modern, legacy)) { false })
        assertEquals(listOf("blueprint-storage-2.dat"), CloudBlueprints.active("2.1.0", listOf(legacy)) { it == "blueprint-storage-2.dat" })
        assertEquals(listOf("blueprint-storage.dat"), CloudBlueprints.active("2.0.28", listOf(legacy)) { false })
        assertEquals(emptyList<String>(), CloudBlueprints.active("2.0.28", emptyList()) { false })
        assertEquals(listOf("blueprint-storage.dat"), CloudBlueprints.active("1.1.110", listOf(modern, legacy)) { true })
        assertEquals(listOf("blueprint-storage-2.dat"), CloudBlueprints.active(null, listOf(modern)) { false })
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

    @Test fun `localFiles lists only existing blueprint storage files`() {
        val dir = Files.createTempDirectory("bp").toFile()
        try {
            assertEquals(emptyList<File>(), CloudBlueprints.localFiles(dir))
            val modern = File(dir, "blueprint-storage-2.dat").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            File(dir, "other.dat").writeBytes(byteArrayOf(4))
            assertEquals(listOf(modern), CloudBlueprints.localFiles(dir))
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
