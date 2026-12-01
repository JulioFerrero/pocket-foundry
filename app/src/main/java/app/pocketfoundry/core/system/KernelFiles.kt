package app.pocketfoundry.core.system

import android.system.Os
import android.system.OsConstants
import java.io.File

object KernelFiles {
    private val SPACES = Regex("\\s+")

    fun long(file: File): Long? = runCatching { file.readText().trim().toLong() }.getOrNull()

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

    fun cpuCount(): Int = Os.sysconf(OsConstants._SC_NPROCESSORS_CONF).toInt().coerceAtLeast(1)
}
