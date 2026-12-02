package app.pocketfoundry.core.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KernelFilesTest {
    @get:Rule val folder = TemporaryFolder()

    private fun file(text: String) = folder.newFile().apply { writeText(text) }

    @Test fun `a number reads past its newline, and anything else is none`() {
        assertEquals(2_850_000L, KernelFiles.long(file("2850000\n")))
        assertNull(KernelFiles.long(file("<unsupported>\n")))
        assertNull(KernelFiles.long(File(folder.root, "missing")))
    }

    @Test fun `a game's memory in use counts what Android swapped out with what it holds`() {
        assertEquals(1_077_248L, KernelFiles.inUseKb(mapOf("VmRSS" to 659_456L, "VmSwap" to 417_792L)))
        assertEquals(890_880L, KernelFiles.inUseKb(mapOf("VmRSS" to 890_880L)))
        assertNull(KernelFiles.inUseKb(mapOf("VmSwap" to 417_792L)))
    }

    @Test fun `a game's memory in use counts the GPU memory its layer counted instead of what the driver mapped in`() {
        val status = mapOf("VmRSS" to 659_456L, "VmSwap" to 417_792L)
        assertEquals(659_456L - 366_592 + 417_792 + 925_696, KernelFiles.inUseKb(status, 366_592L, 925_696L))
        assertEquals(1_077_248L, KernelFiles.inUseKb(status, 366_592L, gpuCountedKb = null))
        assertEquals(1_077_248L, KernelFiles.inUseKb(status, gpuMappedKb = null, gpuCountedKb = 925_696L))
        assertEquals(417_792L + 925_696, KernelFiles.inUseKb(status, 700_000L, 925_696L))
    }

    @Test fun `the GPU memory mapped into a game is its GPU mappings' resident pages, not its libraries'`() {
        val smaps = """
            5500000000-5500021000 r-xp 00001000 fd:01 1234                       /vendor/lib64/egl/libGLES_mali.so
            Size:                132 kB
            Rss:                  96 kB
            Anonymous:             0 kB
            7a00000000-7a10000000 rw-s 00000000 00:01 77                         /kgsl-3d0 (deleted)
            Size:             262144 kB
            KernelPageSize:        4 kB
            Rss:              131072 kB
            Pss:              131072 kB
            VmFlags: rd wr sh mr mw me ms
            7a10000000-7a10100000 rw-s 00000000 00:06 501                        /dev/kgsl-3d0
            Rss:                1024 kB
            7b00000000-7b00400000 rw-s 00000000 00:06 502                        /dev/mali0
            Rss:                4096 kB
            7c00000000-7c00100000 rw-s 1000000 00:06 503                         /dev/dri/renderD128
            Rss:                 512 kB
            7d00000000-7d00200000 rw-s 00000000 00:0d 504                        /dmabuf:qcom,system
            Rss:                2048 kB
            7d10000000-7d10010000 rw-s 00000000 00:0d 505                        anon_inode:dmabuf
            Rss:                  64 kB
            7f00000000-7f00400000 rw-p 00000000 00:00 0
            Rss:                4096 kB
            Swap:                  0 kB
            7f10000000-7f10001000 rw-p 00000000 00:00 0                          [anon:scudo:primary]
            Rss:                   4 kB
        """.trimIndent().lineSequence()
        assertEquals(131_072L + 1024 + 4096 + 512 + 2048 + 64, KernelFiles.gpuMappedKb(smaps))
        assertEquals(0L, KernelFiles.gpuMappedKb(emptySequence()))
    }

    @Test fun `a list of cores reads as its numbers, a missing one as none`() {
        assertEquals(listOf(4, 5, 6), KernelFiles.cpuList(file("4 5 6 \n")))
        assertEquals(emptyList<Int>(), KernelFiles.cpuList(file("\n")))
        assertNull(KernelFiles.cpuList(File(folder.root, "missing")))
    }

    @Test fun `only the policy folders are listed, by name`() {
        val cpufreq = folder.newFolder("cpufreq")
        kernelFolder(cpufreq, "policy7")
        kernelFolder(cpufreq, "policy0")
        kernelFolder(cpufreq, "boost")
        assertEquals(listOf("policy0", "policy7"), KernelFiles.policies(cpufreq).map { it.name })
        assertEquals(emptyList<File>(), KernelFiles.policies(File(folder.root, "missing")))
    }

    @Test fun `a stat's fields start after the command, whatever it holds`() {
        val fields = KernelFiles.statFields("1498 (libld-linux.so (x)) S 1 1498 0")
        assertEquals(listOf("S", "1", "1498", "0"), fields)
        assertEquals(listOf(""), KernelFiles.statFields("garbage"))
    }

    @Test fun `proc's key and value lines read as numbers, the rest left out`() {
        val meminfo = file("MemTotal:        7354320 kB\nMemAvailable:     412000 kB\nName:\tfactorio\nHugePages_Total:       0\n")
        assertEquals(mapOf("MemTotal" to 7354320L, "MemAvailable" to 412000L, "HugePages_Total" to 0L),
                     KernelFiles.keyValues(meminfo))
        assertEquals(emptyMap<String, Long>(), KernelFiles.keyValues(File(folder.root, "missing")))
    }
}

internal fun kernelFolder(parent: File, name: String, vararg files: Pair<String, Any?>): File =
    File(parent, name).apply {
        mkdirs()
        for ((file, text) in files) if (text != null) File(this, file).writeText("$text\n")
    }
