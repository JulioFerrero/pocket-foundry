package app.pocketfoundry.core.game

import app.pocketfoundry.core.system.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LowMemoryTest {
    @Test fun `the mod is made for the game's own major and minor version`() {
        assertEquals("2.0", LowMemory.info("2.0.72").getString("factorio_version"))
        assertEquals("2.1", LowMemory.info("2.1.3").getString("factorio_version"))
    }

    @Test fun `the mod is named as its folder`() {
        assertEquals(LowMemory.MOD, LowMemory.info("2.0.72").getString("name"))
        assertEquals("base", LowMemory.info("2.0.72").getJSONArray("dependencies").getString(0))
    }

    private val paths = Paths(File("/data/user/0/dev.pocketfoundry/files"), File("/lib"))

    @Test fun `the game's cold memory goes out of backups, through the preloaded library`() {
        val environment = LowMemory.coldEnvironment(paths, freeBytes = 4L shl 30)
        assertEquals("/data/user/0/dev.pocketfoundry/files/usr/lib/libpocketfoundry-cold.so", environment["LD_PRELOAD"])
        assertEquals("/data/user/0/dev.pocketfoundry/no_backup/cold", environment[LowMemory.COLD])
    }

    @Test fun `without room on the storage the game's memory stays where it was`() {
        assertTrue(LowMemory.coldEnvironment(paths, freeBytes = LowMemory.COLD_ROOM - 1).isEmpty())
    }
}
