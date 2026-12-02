package app.pocketfoundry.core.system

import android.system.Os
import android.system.OsConstants
import java.io.File

object KernelFiles {
    private val SPACES = Regex("\\s+")
    /**
     * Adreno's GPU memory maps in as /kgsl-3d0 (deleted), /dev/kgsl-3d0 on older kernels; Mali's as /dev/mali0, unlike
     * its library libGLES_mali.so; a DRM driver's as /dev/dri/renderD128; buffers shared with the screen as dmabuf.
     */
    private val GPU_MAPPING = Regex("^(/dev/kgsl-3d|/kgsl-3d|/dev/mali|/dev/dri/|/?dmabuf|anon_inode:dmabuf)")

    fun long(file: File): Long? = file.readOrEmpty().trim().toLongOrNull()

    fun cpuList(file: File): List<Int>? =
        runCatching { file.readText() }.getOrNull()?.trim()?.split(SPACES)?.mapNotNull { it.toIntOrNull() }

    fun policies(cpufreq: File): List<File> =
        cpufreq.listFiles { f -> f.name.startsWith("policy") }.orEmpty().sortedBy { it.name }

    /** The command in /proc's stat may hold spaces. */
    fun statFields(stat: String): List<String> = stat.substringAfterLast(") ", "").split(' ')

    fun keyValues(file: File): Map<String, Long> = runCatching {
        file.readLines().mapNotNull { line ->
            val key = line.substringBefore(':', "").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            line.substringAfter(':').trim().substringBefore(' ').toLongOrNull()?.let { key to it }
        }.toMap()
    }.getOrDefault(emptyMap())

    fun meminfo() = keyValues(File("/proc/meminfo"))

    fun status(pid: Int) = keyValues(File("/proc/$pid/status"))

    /**
     * Android swaps out what a game loaded and left alone, so its RSS alone read less as it used more: on a vivo
     * X200 Ultra, High sprites showed 644 MB with 408 MB more swapped, and Low 870 MB with none. The GPU memory the
     * driver maps into the game is in its RSS only while resident, 358 MB of 644 on one High run and 28 on another,
     * so it makes way for all the GPU memory the game's OpenGL layer counted.
     */
    fun inUseKb(status: Map<String, Long>, gpuMappedKb: Long? = null, gpuCountedKb: Long? = null): Long? {
        val rss = status["VmRSS"] ?: return null
        val swap = status["VmSwap"] ?: 0
        if (gpuMappedKb == null || gpuCountedKb == null) return rss + swap
        return (rss - gpuMappedKb).coerceAtLeast(0) + swap + gpuCountedKb
    }

    fun gpuMappedKb(smaps: Sequence<String>): Long {
        var gpu = false
        var kb = 0L
        for (line in smaps) {
            val space = line.indexOf(' ')
            val dash = line.indexOf('-')
            if (dash in 1 until space) {
                gpu = GPU_MAPPING.containsMatchIn(line.split(SPACES, limit = 6).getOrElse(5) { "" })
            } else if (gpu && line.startsWith("Rss:")) {
                kb += line.substring(4).trim().substringBefore(' ').toLongOrNull() ?: 0
            }
        }
        return kb
    }

    fun gpuMappedKb(pid: Int): Long? =
        runCatching { File("/proc/$pid/smaps").useLines(block = ::gpuMappedKb) }.getOrNull()

    fun cpuCount(): Int = Os.sysconf(OsConstants._SC_NPROCESSORS_CONF).toInt().coerceAtLeast(1)
}
