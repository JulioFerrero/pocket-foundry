package app.pocketfoundry.core.steam

import app.pocketfoundry.core.steam.CloudSaves.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CloudSavesTest {
    @Test fun `a save's name comes from Steam's path on every system`() {
        assertEquals("base.zip", CloudSaves.saveName("%WinAppDataRoaming%Factorio/saves/base.zip"))
        assertEquals("base.zip", CloudSaves.saveName("%WinAppDataRoaming%/Factorio/saves/base.zip"))
        assertEquals("My base.zip", CloudSaves.saveName("%MacAppSupport%factorio/saves/My base.zip"))
        assertEquals("_autosave1.zip", CloudSaves.saveName("%LinuxHome%.factorio/saves/_autosave1.zip"))
        assertEquals("base.zip", CloudSaves.saveName("Factorio\\saves\\base.zip"))
    }

    @Test fun `files the saves list can't show stay in the cloud`() {
        assertNull(CloudSaves.saveName("%WinAppDataRoaming%Factorio/saves/old/base.zip"))
        assertNull(CloudSaves.saveName("%WinAppDataRoaming%Factorio/saves/_autosave1.tmp.zip"))
        assertNull(CloudSaves.saveName("%WinAppDataRoaming%Factorio/config/config.ini"))
        assertNull(CloudSaves.saveName("%WinAppDataRoaming%Factorio/saves/"))
    }

    @Test fun `the newer side wins, and a save changed on both is the player's call`() {
        assertEquals(Step.GET, CloudSaves.step(cloud = "b", phone = null, synced = null))
        assertEquals(Step.SAME, CloudSaves.step(cloud = "b", phone = "b", synced = "a"))
        assertEquals(Step.GET, CloudSaves.step(cloud = "b", phone = "a", synced = "a"))
        assertEquals(Step.PUT, CloudSaves.step(cloud = "a", phone = "b", synced = "a"))
        assertEquals(Step.BOTH_CHANGED, CloudSaves.step(cloud = "b", phone = "c", synced = "a"))
        assertEquals(Step.BOTH_CHANGED, CloudSaves.step(cloud = "b", phone = "c", synced = null))
        assertEquals(Step.PUT, CloudSaves.step(cloud = null, phone = "b", synced = null))
        assertEquals(Step.PUT, CloudSaves.step(cloud = null, phone = "b", synced = "a"))
    }

    @Test fun `a save deleted on one side since the last sync doesn't come back to it`() {
        assertEquals(Step.DELETED, CloudSaves.step(cloud = null, phone = "a", synced = "a"))
        assertEquals(Step.DELETED, CloudSaves.step(cloud = "a", phone = null, synced = "a"))
        assertEquals(Step.GET, CloudSaves.step(cloud = "b", phone = null, synced = "a"))
    }

    private val vault = object : Vault {
        override fun seal(secret: String) = secret.reversed()
        override fun open(sealed: String): String? = sealed.reversed()
    }

    @Test
    fun `only finished zip saves on the phone go up`() {
        assertTrue(CloudSaves.isSave("new.zip"))
        assertTrue(CloudSaves.isSave("_autosave1.ZIP"))
        assertFalse(CloudSaves.isSave("_autosave1.tmp.zip"))
        assertFalse(CloudSaves.isSave(".steam-download"))
        assertFalse(CloudSaves.isSave(".hidden.zip"))
        assertFalse(CloudSaves.isSave("notes.txt"))
    }

    @Test
    fun `a hash turns back into the bytes it came from`() {
        val bytes = byteArrayOf(0, 1, 0x7f, -128, -1, 0x2a)
        assertTrue(bytes.contentEquals(CloudSaves.unhex(CloudSaves.hex(bytes))))
    }

    @Test fun `the sign-in and the last sync survive a restart, and signing out forgets both`() {
        val file = File(Files.createTempDirectory("steam").toFile(), "steam.json")
        SteamState(file, vault).apply {
            account = SteamState.Account("player", "token-1")
            synced["base.zip"] = "abc"
            save()
        }
        assertFalse("token-1" in file.readText())
        val again = SteamState(file, vault)
        assertEquals("player", again.account?.name)
        assertEquals("token-1", again.account?.token)
        assertEquals("abc", again.synced["base.zip"])
        val id = again.loginId
        again.signOut()
        with(SteamState(file, vault)) {
            assertNull(account)
            assertEquals(emptyMap<String, String>(), synced)
            assertEquals(id, loginId)
        }
    }

    @Test fun `a token that can't be opened any more means signing in again`() {
        val file = File(Files.createTempDirectory("steam").toFile(), "steam.json")
        SteamState(file, vault).apply {
            account = SteamState.Account("player", "token-1")
            save()
        }
        val lostKey = object : Vault by vault {
            override fun open(sealed: String): String? = null
        }
        assertNull(SteamState(file, lostKey).account)
    }

    @Test fun `Steam Guard's device stays remembered when Steam signs the phone out, and Sign out forgets it`() {
        val file = File(Files.createTempDirectory("steam").toFile(), "steam.json")
        SteamState(file, vault).apply {
            account = SteamState.Account("Player", "token-1")
            keepGuard("Player", "guard-1")
            save()
        }
        SteamState(file, vault).apply {
            account = null
            save()
        }
        with(SteamState(file, vault)) {
            assertEquals("guard-1", guard("player"))
            signOut()
        }
        assertNull(SteamState(file, vault).guard("player"))
    }

    @Test fun `guard data stored with the account before moves with the account name`() {
        val file = File(Files.createTempDirectory("steam").toFile(), "steam.json")
        file.writeText("""{"loginId":7,"account":{"name":"player","token":"1-nekot","guard":"1-draug"}}""")
        with(SteamState(file, vault)) {
            assertEquals("token-1", account?.token)
            assertEquals("guard-1", guard("Player"))
        }
    }

    @Test fun `a save's last sync is found whatever case either side spells it in`() {
        val file = File(Files.createTempDirectory("steam").toFile(), "steam.json")
        SteamState(file, vault).apply {
            synced["Base.zip"] = "abc"
            hashes["Base.zip"] = "10:20:abc"
            synced["Twin.zip"] = "one"
            synced["twin.zip"] = "two"
            synced["Same.zip"] = "same"
            synced["SAME.zip"] = "same"
            save()
        }
        with(SteamState(file, vault)) {
            assertEquals("abc", synced[CloudSaves.key("BASE.ZIP")])
            assertEquals("10:20:abc", hashes[CloudSaves.key("base.zip")])
            assertNull(synced[CloudSaves.key("twin.zip")])
            assertEquals("same", synced[CloudSaves.key("same.zip")])
        }
    }

    @Test fun `SHA-1s read as Steam writes them`() {
        assertEquals("00ff10", CloudSaves.hex(byteArrayOf(0, -1, 16)))
    }
}
