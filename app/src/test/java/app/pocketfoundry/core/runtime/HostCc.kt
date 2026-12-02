package app.pocketfoundry.core.runtime

import org.junit.Assert.assertEquals
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory

/** CI's Ubuntu and a Mac with Xcode's tools both have cc: a test that needs it fails without it, never skips. */
internal object HostCc {
    fun output(source: String, flags: List<String> = emptyList(), libraries: List<String> = emptyList()): String {
        val dir = createTempDirectory("host-cc").toFile()
        try {
            val file = File(dir, "test.c").apply { writeText(source) }
            return output(file, flags, libraries)
        } finally {
            dir.deleteRecursively()
        }
    }

    fun output(source: File, flags: List<String> = emptyList(), libraries: List<String> = emptyList()): String {
        val dir = createTempDirectory("host-cc").toFile()
        try {
            val binary = File(dir, source.nameWithoutExtension)
            val (built, errors) = run(listOf("cc") + flags + listOf("-o", binary.path, source.path) + libraries)
            assertEquals(errors, 0, built)
            val (exit, output) = run(listOf(binary.path))
            assertEquals(output, 0, exit)
            return output
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun run(command: List<String>): Pair<Int, String> {
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).start()
        } catch (e: IOException) {
            throw AssertionError("${command[0]} can't run (${e.message}): tests build our C with this machine's", e)
        }
        val output = process.inputStream.bufferedReader().readText()
        return process.waitFor() to output
    }
}
