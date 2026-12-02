package app.pocketfoundry.core.runtime

import org.junit.Assert.assertEquals
import org.junit.Test

class DebugEnvTest {
    @Test fun `only the lines for the process count`() {
        val lines = listOf("game.MESA_DEBUG=1", "x11.FOO=2", "# game.OFF=1", "gamex.A=1", "game.TU_DEBUG=noconform")
        assertEquals(mapOf("MESA_DEBUG" to "1", "TU_DEBUG" to "noconform"), DebugEnv.parse(lines, "game"))
        assertEquals(mapOf("FOO" to "2"), DebugEnv.parse(lines, "x11"))
    }

    @Test fun `the value keeps later equals signs`() {
        assertEquals(mapOf("A" to "b=c"), DebugEnv.parse(listOf("game.A=b=c"), "game"))
    }
}
