package app.pocketfoundry.core.runtime

import org.junit.Test
import java.io.File

class ProgramHeadersTest {
    @Test fun `the programs' BC codec, shader rewriting, crash maps and GPU memory sizes pass their C tests on this machine`() {
        HostCc.output(File("../runtime/programs/headers-test.c"),
                      flags = listOf("-O1", "-Wall", "-Wextra", "-Wno-unused-function"), libraries = listOf("-lm"))
    }
}
