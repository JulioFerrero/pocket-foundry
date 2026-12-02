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
