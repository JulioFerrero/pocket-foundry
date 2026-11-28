package app.pocketfoundry.core.stats

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.system.Os
import android.system.OsConstants
import java.io.File

/**
 * The game's share of all the phone's cores over about the last second, from the user and system time in its
 * /proc/<pid>/stat: every thread of it, the drivers' included. An app may read its own processes' files, but not the
 * phone's /proc/stat, so it's the game's share and not the phone's load.
 */
class CpuUse(private val clockTicks: Long, private val cores: Int) {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    /** Its [ticks] so far at [nowNs]; null for no game. The share over about the last second, null before one. */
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
        /** With this phone's clock tick and cores, all of them, asleep or not. */
        fun ofThisPhone() = CpuUse(clockTicks(), Os.sysconf(OsConstants._SC_NPROCESSORS_CONF).toInt().coerceAtLeast(1))

        /** The ticks a second /proc counts CPU time in. */
        fun clockTicks() = Os.sysconf(OsConstants._SC_CLK_TCK).coerceAtLeast(1)

        private const val WINDOW_NS = 1_000_000_000L
        /** Less than this between two readings says little: a tick is 10 ms. */
        private const val MIN_NS = 400_000_000L

        /** User and system time, the 14th and 15th fields: counted after the command, which may hold spaces. */
        fun ticks(stat: String): Long? {
            val fields = stat.substringAfterLast(") ", "").split(' ')
            val user = fields.getOrNull(11)?.toLongOrNull() ?: return null
            val system = fields.getOrNull(12)?.toLongOrNull() ?: return null
            return user + system
        }

        /** [ticks] of CPU time over [ns], as a share of [cores] cores. */
        fun percent(ticks: Long, ns: Long, clockTicks: Long, cores: Int) =
            (ticks * 1e9 / clockTicks / ns / cores * 100).toFloat().coerceIn(0f, 100f)
    }
}

/**
 * The phone's cores: which cluster each is in (the cores that share a clock, from the slowest cluster to the fastest),
 * and each one's highest clock. Read once from cpufreq, which apps may read.
 */
class Cores(val clusters: IntArray, val maxKhz: LongArray) {
    val count get() = clusters.size

    /** Each core's clock now, in kHz; 0 where it can't be read. */
    fun clocks() = LongArray(count) { number(file(it, "scaling_cur_freq")) ?: 0L }

    companion object {
        fun ofThisPhone(): Cores {
            val count = Os.sysconf(OsConstants._SC_NPROCESSORS_CONF).toInt().coerceAtLeast(1)
            // A cluster by its first core, as related_cpus lists it; a core that doesn't say is a cluster of its own.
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

/**
 * The game's load on each core since the last look: each of its threads' time since then, put on the core it last ran
 * on (/proc/<pid>/task/<tid>/stat). An app can't read the phone's own per-core load (/proc/stat), so it's the game's.
 */
class CoreLoad(private val cores: Int, private val clockTicks: Long) {
    private var last = emptyMap<Int, Long>()
    private var lastNs: Long? = null

    /** [threads]' time and core by thread id, at [nowNs]: each core's load in percent, null on the first look. */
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
        /** A thread's user and system time and the core it last ran on: the 14th, 15th and 39th fields. */
        fun thread(stat: String): Pair<Long, Int>? {
            val fields = stat.substringAfterLast(") ", "").split(' ')
            val user = fields.getOrNull(11)?.toLongOrNull() ?: return null
            val system = fields.getOrNull(12)?.toLongOrNull() ?: return null
            val core = fields.getOrNull(36)?.toIntOrNull() ?: return null
            return user + system to core
        }

        /** Every thread of [pid]'s, by id. */
        fun read(pid: Int): Map<Int, Pair<Long, Int>> = File("/proc/$pid/task").listFiles().orEmpty().mapNotNull { dir ->
            val tid = dir.name.toIntOrNull() ?: return@mapNotNull null
            runCatching { thread(File(dir, "stat").readText()) }.getOrNull()?.let { tid to it }
        }.toMap()
    }
}

/**
 * The GPU's load, in percent, from the first of the files that phones keep it in which this app may read: Qualcomm's
 * kgsl mostly. None on a phone that blocks them all, as MediaTek's do (a Xiaomi 12T): the overlay leaves GPU out.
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

        /** The first file that reads, or null. */
        fun find(): GpuLoad? = files().firstNotNullOfOrNull { (file, parse) -> GpuLoad(file, parse).takeIf { it.read() != null } }

        private val GPU_DEVICE = Regex("kgsl|mali|gpu", RegexOption.IGNORE_CASE)
        private val LEADING = Regex("""^\s*(\d+(?:\.\d+)?)""")

        /** "55 %", "55", or devfreq's "55@600000000Hz". */
        internal fun percent(text: String): Float? =
            LEADING.find(text)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it in 0f..100f }

        /** kgsl's gpubusy: its busy and total time over the kernel's last window. */
        internal fun busyOfTotal(text: String): Float? {
            val numbers = text.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
            if (numbers.size < 2) return null
            return if (numbers[1] > 0) (numbers[0] * 100f / numbers[1]).coerceIn(0f, 100f) else 0f
        }
    }
}

/** The battery's temperature in °C, from the broadcast every app may read: null where the phone gives none. */
internal fun batteryTemperature(context: Context): Float? {
    val status = runCatching {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }.getOrNull() ?: return null
    val tenths = status.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
    return if (tenths == Int.MIN_VALUE || tenths <= 0) null else tenths / 10f
}
