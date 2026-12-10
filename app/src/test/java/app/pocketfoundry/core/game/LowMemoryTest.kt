package app.pocketfoundry.core.game

import org.junit.Assert.assertEquals
import org.junit.Test

class LowMemoryTest {
    @Test fun `the mod is made for the game's own major and minor version`() {
        assertEquals("2.0", LowMemory.info("2.0.72").getString("factorio_version"))
        assertEquals("2.1", LowMemory.info("2.1.3").getString("factorio_version"))
    }

    @Test fun `the mod is named as its folder`() {
        assertEquals(LowMemory.MOD, LowMemory.info("2.0.72").getString("name"))
        assertEquals("base", LowMemory.info("2.0.72").getJSONArray("dependencies").getString(0))
    }
}
