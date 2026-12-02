package app.pocketfoundry.core.runtime

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DebugEnvTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `only a debuggable build reads debug_env`() {
        val file = temp.newFile().apply { writeText("game.LD_PRELOAD=/data/local/tmp/x.so\n") }
        assertEquals(emptyMap<String, String>(), DebugEnv.read(file, debuggable = false, "game"))
        assertEquals(mapOf("LD_PRELOAD" to "/data/local/tmp/x.so"), DebugEnv.read(file, debuggable = true, "game"))
        assertEquals(emptyMap<String, String>(), DebugEnv.read(File(temp.root, "none"), debuggable = true, "game"))
    }

    @Test fun `only the lines for the process count`() {
        val lines = listOf("game.MESA_DEBUG=1", "x11.FOO=2", "# game.OFF=1", "gamex.A=1", "game.TU_DEBUG=noconform")
        assertEquals(mapOf("MESA_DEBUG" to "1", "TU_DEBUG" to "noconform"), DebugEnv.parse(lines, "game"))
        assertEquals(mapOf("FOO" to "2"), DebugEnv.parse(lines, "x11"))
    }

    @Test fun `the value keeps later equals signs`() {
        assertEquals(mapOf("A" to "b=c"), DebugEnv.parse(listOf("game.A=b=c"), "game"))
    }
}
