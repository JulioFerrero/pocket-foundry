package app.pocketfoundry.core.system

import android.system.Os
import android.system.OsConstants
import java.io.File

object KernelFiles {
    private val SPACES = Regex("\\s+")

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
     * X200 Ultra, High sprites showed 644 MB with 408 MB more swapped, and Low 870 MB with none.
     */
    fun inUseKb(status: Map<String, Long>): Long? = status["VmRSS"]?.let { it + (status["VmSwap"] ?: 0) }

    fun cpuCount(): Int = Os.sysconf(OsConstants._SC_NPROCESSORS_CONF).toInt().coerceAtLeast(1)
}
