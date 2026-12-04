package app.pocketfoundry.core.system

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.file.Files

class ArchivesTest {
    @get:Rule val temp = TemporaryFolder()

    private val root by lazy { temp.newFolder("root").canonicalFile }

    private fun assertEscapes(name: String, strip: Int = 0) {
        assertThrows(name, IOException::class.java) { entryTarget(root, name, strip) }
    }

    @Test fun `an entry lands under root`() {
        assertEquals(File(root, "a/b.txt"), entryTarget(root, "a/b.txt", 0))
    }

    @Test fun `strip drops the top folders`() {
        assertEquals(File(root, "bin/x64/factorio"), entryTarget(root, "factorio/bin/x64/factorio", 1))
        assertEquals(File(root, "x64/factorio"), entryTarget(root, "factorio/bin/x64/factorio", 2))
    }

    @Test fun `the stripped folders themselves are skipped`() {
        assertNull(entryTarget(root, "factorio/", 1))
        assertNull(entryTarget(root, "factorio", 1))
        assertNull(entryTarget(root, "", 0))
        assertNull(entryTarget(root, "./", 0))
    }

    @Test fun `dot and empty parts don't count`() {
        assertEquals(File(root, "data/base"), entryTarget(root, "./factorio//data/./base", 1))
    }

    @Test fun `an absolute name stays under root`() {
        assertEquals(File(root, "etc/passwd"), entryTarget(root, "/etc/passwd", 0))
    }

    @Test fun `dot dot that stays inside root is allowed`() {
        assertEquals(File(root, "a/../b"), entryTarget(root, "a/../b", 0))
        assertEquals(File(root, "a/.."), entryTarget(root, "a/..", 0))
    }

    @Test fun `dot dot out of root throws`() {
        assertEscapes("../evil")
        assertEscapes("..")
        assertEscapes("a/../../evil")
        assertEscapes("factorio/../../evil", strip = 1)
        assertEscapes("factorio/..", strip = 1)
    }

    @Test fun `a sibling folder whose name starts like root's is outside`() {
        assertEscapes("../root-other/x")
    }

    @Test fun `a symlink out of root is caught`() {
        Files.createSymbolicLink(File(root, "link").toPath(), temp.newFolder("outside").toPath())
        assertEscapes("link/passwd")
    }

    @Test fun `a link that points out of root throws`() {
        val link = File(root, "factorio/s")
        assertThrows(IOException::class.java) { linkTarget(root, link, "../../saves", "factorio/s") }
        assertThrows(IOException::class.java) { linkTarget(root, link, temp.root.path, "factorio/s") }
    }

    @Test fun `a link that stays inside root is allowed`() {
        val link = File(root, "lib/libGL.so.1")
        linkTarget(root, link, "libGL.so.1.7.0", "lib/libGL.so.1")
        linkTarget(root, link, "../share/x", "lib/libGL.so.1")
        linkTarget(root, link, File(root, "lib/x").path, "lib/libGL.so.1")
    }

    @Test fun `a root that isn't canonical refuses every entry`() {
        val link = File(temp.root, "via-link").apply { Files.createSymbolicLink(toPath(), root.toPath()) }
        assertThrows(IOException::class.java) { entryTarget(link, "a", 0) }
    }

    private fun result(consumed: Long, produced: Long, end: Boolean = false) =
        (consumed shl 32) or produced or (if (end) 1L shl 62 else 0L)

    @Test fun `full buffers on both sides and the end bit come apart again`() {
        val r = result(MIB.toLong(), Int.MAX_VALUE.toLong(), end = true)
        assertEquals(MIB, NativeXzInputStream.consumed(r))
        assertEquals(Int.MAX_VALUE, NativeXzInputStream.produced(r))
        assertTrue(NativeXzInputStream.atEnd(r))
    }

    private class Failing : InputStream() {
        override fun read(): Int = throw IOException("disk gone")
    }

    private class Endless : InputStream() {
        @Volatile var closed = false

        override fun read() = 0
        override fun read(b: ByteArray, off: Int, len: Int) = len
        override fun close() {
            closed = true
        }
    }

    @Test fun `exactly two chunks' worth is read whole, then ends`() {
        val bytes = ByteArray(2 * MIB) { it.toByte() }
        PrefetchInputStream(ByteArrayInputStream(bytes)).use { input ->
            assertArrayEquals(bytes, input.readBytes())
            assertEquals(-1, input.read())
        }
    }

    @Test fun `what was read before the source failed comes first, then its error`() {
        PrefetchInputStream(SequenceInputStream(ByteArrayInputStream(ByteArray(MIB)), Failing())).use { input ->
            assertEquals(MIB, input.readNBytes(MIB).size)
            val error = assertThrows(IOException::class.java) { input.read() }
            assertEquals("disk gone", error.message)
        }
    }

    @Test(timeout = 10_000) fun `closed before the end, it stops reading and closes its source`() {
        val source = Endless()
        val input = PrefetchInputStream(source)
        input.read()
        input.close()
        assertTrue(source.closed)
    }
}
