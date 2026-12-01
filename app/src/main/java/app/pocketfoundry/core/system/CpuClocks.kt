package app.pocketfoundry.core.system

import java.io.File

/**
 * A phone may keep a game's cores below their top: a vivo X200 Ultra on battery let its fastest two run at 1.4 to 2.44
 * of 4.32 GHz.
 */
class CpuClocks(private val root: File = File(ROOT)) {
    class Group(val cores: String, val peakKhz: Long, val allowedKhz: Long, val mostAllowedKhz: Long,
                val topKhz: Long) {
        val capped get() = allowedKhz in 1 until topKhz
    }

    private class Seen(val cores: String, val topKhz: Long) {
        var peakKhz = 0L
        var allowedKhz = Long.MAX_VALUE
        var mostAllowedKhz = 0L
    }

    private val seen = LinkedHashMap<String, Seen>()

    fun sample() {
        for (policy in KernelFiles.policies(root)) {
            val top = KernelFiles.long(File(policy, TOP)) ?: continue
            val group = seen.getOrPut(policy.name) { Seen(cores(policy), top) }
            KernelFiles.long(File(policy, NOW))?.let { group.peakKhz = maxOf(group.peakKhz, it) }
            KernelFiles.long(File(policy, ALLOWED))?.let {
                group.allowedKhz = minOf(group.allowedKhz, it)
                group.mostAllowedKhz = maxOf(group.mostAllowedKhz, it)
            }
        }
    }

    fun groups(): List<Group> = seen.values.map {
        Group(it.cores, it.peakKhz, it.allowedKhz.takeIf { a -> a != Long.MAX_VALUE } ?: 0, it.mostAllowedKhz,
              it.topKhz)
    }

    private fun cores(policy: File): String =
        KernelFiles.cpuList(File(policy, RELATED_CPUS))?.takeIf { it.isNotEmpty() }?.let(::range) ?: policy.name

    companion object {
        private const val ROOT = "/sys/devices/system/cpu/cpufreq"
        private const val TOP = "cpuinfo_max_freq"
        private const val NOW = "scaling_cur_freq"
        private const val ALLOWED = "scaling_max_freq"
        private const val RELATED_CPUS = "related_cpus"

        fun fastCores(root: File = File(ROOT)): IntArray {
            val groups = KernelFiles.policies(root).mapNotNull { policy ->
                val top = KernelFiles.long(File(policy, TOP))
                val cores = KernelFiles.cpuList(File(policy, RELATED_CPUS))
                if (top != null && !cores.isNullOrEmpty()) top to cores else null
            }
            val slowest = groups.minOfOrNull { it.first } ?: return IntArray(0)
            return groups.filter { it.first > slowest }.flatMap { it.second }.sorted().toIntArray()
        }

        internal fun range(cpus: List<Int>): String {
            val contiguous = cpus.zipWithNext().all { (a, b) -> b == a + 1 }
            return if (contiguous && cpus.size > 1) "${cpus.first()}-${cpus.last()}" else cpus.joinToString(",")
        }
    }
}

object BusyCores {
    init {
        System.loadLibrary("pocketfoundry")
    }

    @JvmStatic external fun start(cores: IntArray): Long
    @JvmStatic external fun stop(handle: Long)
}
