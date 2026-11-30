package app.pocketfoundry.core.stats

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.system.Os
import android.system.OsConstants
import java.io.File

/** An app may read its own processes' files, but not the phone's /proc/stat. */
class CpuUse(private val clockTicks: Long, private val cores: Int) {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    fun add(ticks: Long?, nowNs: Long): Float? {
        if (ticks == null) {
            samples.clear()
            return null
        }
        if (samples.isNotEmpty() && ticks < samples.last().first) samples.clear()   // another game
        samples.addLast(ticks to nowNs)
        while (samples.size > 2 && nowNs - samples[1].second >= WINDOW_NS) samples.removeFirst()
        val (firstTicks, firstNs) = samples.first()
        return if (nowNs - firstNs < MIN_NS) null else percent(ticks - firstTicks, nowNs - firstNs, clockTicks, cores)
    }

    companion object {
        fun ofThisPhone() = CpuUse(clockTicks(), Os.sysconf(OsConstants._SC_NPROCESSORS_CONF).toInt().coerceAtLeast(1))

        fun clockTicks() = Os.sysconf(OsConstants._SC_CLK_TCK).coerceAtLeast(1)

        private const val WINDOW_NS = 1_000_000_000L
        /** A tick is 10 ms. */
        private const val MIN_NS = 400_000_000L

        /** The command in /proc's stat may hold spaces. */
        fun ticks(stat: String): Long? {
            val fields = stat.substringAfterLast(") ", "").split(' ')
            val user = fields.getOrNull(11)?.toLongOrNull() ?: return null
            val system = fields.getOrNull(12)?.toLongOrNull() ?: return null
            return user + system
        }

        fun percent(ticks: Long, ns: Long, clockTicks: Long, cores: Int) =
            (ticks * 1e9 / clockTicks / ns / cores * 100).toFloat().coerceIn(0f, 100f)
    }
}

class Cores(val clusters: IntArray, val maxKhz: LongArray) {
    val count get() = clusters.size

    fun clocks() = LongArray(count) { number(file(it, "scaling_cur_freq")) ?: 0L }

    companion object {
        fun ofThisPhone(): Cores {
            val count = Os.sysconf(OsConstants._SC_NPROCESSORS_CONF).toInt().coerceAtLeast(1)
            // A core may not say its related_cpus.
            val first = IntArray(count) { core ->
                runCatching { file(core, "related_cpus").readText() }.getOrNull()?.trim()?.split(' ')?.firstOrNull()
                    ?.toIntOrNull() ?: core
            }
            val max = LongArray(count) { number(file(it, "cpuinfo_max_freq")) ?: 0L }
            val order = first.distinct().sortedWith(compareBy({ max[it] }, { it }))
            return Cores(IntArray(count) { order.indexOf(first[it]) }, max)
        }

        private fun file(core: Int, name: String) = File("/sys/devices/system/cpu/cpu$core/cpufreq/$name")
        private fun number(file: File) = runCatching { file.readText().trim().toLong() }.getOrNull()
    }
}

/** An app can't read the phone's own per-core load (/proc/stat). */
class CoreLoad(private val cores: Int, private val clockTicks: Long) {
    private var last = emptyMap<Int, Long>()
    private var lastNs: Long? = null

    fun add(threads: Map<Int, Pair<Long, Int>>, nowNs: Long): FloatArray? {
        val since = lastNs
        val loads = if (since == null || nowNs <= since) null else {
            val ticks = LongArray(cores)
            for ((tid, thread) in threads) {
                val before = last[tid] ?: continue
                val (now, core) = thread
                if (core in 0 until cores && now >= before) ticks[core] += now - before
            }
            val seconds = (nowNs - since) / 1e9
            FloatArray(cores) { (ticks[it] / (seconds * clockTicks) * 100).toFloat().coerceIn(0f, 100f) }
        }
        last = threads.mapValues { it.value.first }
        lastNs = nowNs
        return loads
    }

    companion object {
        fun thread(stat: String): Pair<Long, Int>? {
            val fields = stat.substringAfterLast(") ", "").split(' ')
            val user = fields.getOrNull(11)?.toLongOrNull() ?: return null
            val system = fields.getOrNull(12)?.toLongOrNull() ?: return null
            val core = fields.getOrNull(36)?.toIntOrNull() ?: return null
            return user + system to core
        }

        fun read(pid: Int): Map<Int, Pair<Long, Int>> = File("/proc/$pid/task").listFiles().orEmpty().mapNotNull { dir ->
            val tid = dir.name.toIntOrNull() ?: return@mapNotNull null
            runCatching { thread(File(dir, "stat").readText()) }.getOrNull()?.let { tid to it }
        }.toMap()
    }
}

/**
 * Phones keep the GPU's load in different files, Qualcomm's kgsl mostly, and an app may not read some of them.
 * MediaTek's block them all (a Xiaomi 12T).
 */
class GpuLoad private constructor(private val file: File, private val parse: (String) -> Float?) {
    fun read(): Float? = runCatching { parse(file.readText()) }.getOrNull()

    companion object {
        private fun files(): List<Pair<File, (String) -> Float?>> = listOf(
            File("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage") to ::percent,
            File("/sys/class/kgsl/kgsl-3d0/gpubusy") to ::busyOfTotal,
            File("/sys/class/misc/mali0/device/utilization") to ::percent,
            File("/sys/kernel/gpu/gpu_busy") to ::percent,
        ) + (File("/sys/class/devfreq").listFiles().orEmpty()
            .filter { GPU_DEVICE.containsMatchIn(it.name) }
            .map { File(it, "load") to ::percent })

        fun find(): GpuLoad? = files().firstNotNullOfOrNull { (file, parse) -> GpuLoad(file, parse).takeIf { it.read() != null } }

        private val GPU_DEVICE = Regex("kgsl|mali|gpu", RegexOption.IGNORE_CASE)
        private val LEADING = Regex("""^\s*(\d+(?:\.\d+)?)""")

        /** The files say "55 %", "55", or devfreq's "55@600000000Hz". */
        internal fun percent(text: String): Float? =
            LEADING.find(text)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it in 0f..100f }

        internal fun busyOfTotal(text: String): Float? {
            val numbers = text.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
            if (numbers.size < 2) return null
            return if (numbers[1] > 0) (numbers[0] * 100f / numbers[1]).coerceIn(0f, 100f) else 0f
        }
    }
}

internal fun batteryTemperature(context: Context): Float? {
    val status = runCatching {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }.getOrNull() ?: return null
    val tenths = status.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
    return if (tenths == Int.MIN_VALUE || tenths <= 0) null else tenths / 10f
}
