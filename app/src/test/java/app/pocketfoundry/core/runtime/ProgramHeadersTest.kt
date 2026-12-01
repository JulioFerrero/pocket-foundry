package app.pocketfoundry.core.runtime

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory

class ProgramHeadersTest {
    @Test fun `the programs' BC codec, shader rewriting and crash maps pass their C tests on this machine`() {
        val dir = createTempDirectory("headers-test").toFile()
        try {
            val binary = File(dir, "headers-test")
            val (built, errors) = run("cc", "-O1", "-Wall", "-Wextra", "-Wno-unused-function", "-o", binary.path,
                                      "../runtime/programs/headers-test.c", "-lm")
            assertEquals(errors, 0, built)
            val (exit, output) = run(binary.path)
            assertEquals(output, 0, exit)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun run(vararg command: String): Pair<Int, String> {
        val process = try {
            ProcessBuilder(*command).redirectErrorStream(true).start()
        } catch (e: IOException) {
            assumeTrue("${command[0]} can't run: ${e.message}", false)
            throw e
        }
        val output = process.inputStream.bufferedReader().readText()
        return process.waitFor() to output
    }
}
