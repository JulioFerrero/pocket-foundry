package app.pocketfoundry.core.stats

import app.pocketfoundry.core.game.FrameCounter
import app.pocketfoundry.core.game.FrameRate
import app.pocketfoundry.core.logs.MemoryWatch
import java.io.File

interface StatsSource {
    var stats: List<Stat>

    fun tick(nowNs: Long)

    fun rows(): List<StatsSampler.Row>
}

class StatsSampler(
    private val frames: FrameCounter,
    private val gamePid: () -> Int?,
    private val temperature: () -> Float?,
    private val gpuLoad: GpuLoad? = GpuLoad.find(),
    private val cpu: CpuUse = CpuUse.ofThisPhone(),
    private val cores: Cores = Cores.ofThisPhone(),
    clockTicks: Long = CpuUse.clockTicks(),
) : StatsSource {
    override var stats: List<Stat> = Stat.DEFAULT

    class Row(val stat: Stat, val value: Float?, val history: FloatArray, val top: Float, val worrying: Boolean,
              val detail: String? = null, val bars: FloatArray? = null, val groups: IntArray? = null,
              val clusters: List<Cluster>? = null)

    class Cluster(val cores: Int, val ghz: Float, val maxGhz: Float)

    private val rate = FrameRate()
    private val coreLoad = CoreLoad(cores.count, clockTicks)
    private val values = HashMap<Stat, Float?>()
    private val histories = HashMap<Stat, ArrayDeque<Float>>()
    private var ticks = 0L
    private var phoneTotalMb = 0f
    private var phoneFreeMb: Float? = null
    private var lastTemperature: Float? = null
    private var loads: FloatArray? = null
    private var clocks: LongArray? = null

    override fun tick(nowNs: Long) {
        val sample = frames.sample()
        rate.add(sample, nowNs)
        val drawing = sample != null && nowNs - sample.swappedNs < STALE_NS
        val pid = gamePid()
        val status = if (Stat.RAM in stats && pid != null) MemoryWatch.read(File("/proc/$pid/status")) else emptyMap()
        if (Stat.RAM in stats) {
            val phone = MemoryWatch.read(File("/proc/meminfo"))
            phone["MemTotal"]?.let { phoneTotalMb = it / 1024f }
            phoneFreeMb = phone["MemAvailable"]?.let { it / 1024f }
        }
        if (Stat.TEMP in stats && ticks % EVERY_FOUR_SECONDS == 0L) lastTemperature = temperature()
        // Reading every thread's file takes a few milliseconds for a game's hundred threads.
        if (Stat.CORES in stats && ticks % EVERY_SECOND == 0L) loads = pid?.let { coreLoad.add(CoreLoad.read(it), nowNs) }
        if (Stat.CLOCK in stats) clocks = cores.clocks()
        for (stat in stats) {
            val value = when (stat) {
                Stat.FPS -> if (sample != null) rate.current else null
                Stat.FRAME -> sample?.longestFrameUs?.takeIf { drawing && it > 0 }?.let { it / 1000f }
                Stat.CPU -> cpu.add(pid?.let { readStat(it) }, nowNs)
                Stat.CORES -> loads?.maxOrNull()
                Stat.CLOCK -> clocks?.maxOrNull()?.takeIf { it > 0 }?.let { it / 1e6f }
                Stat.RAM -> status["VmRSS"]?.let { it / 1024f }
                Stat.GPU -> if (pid != null) gpuLoad?.read() else null
                Stat.TEMP -> lastTemperature
            }
            values[stat] = value
            if (value != null) {
                histories.getOrPut(stat) { ArrayDeque() }.apply {
                    addLast(value)
                    while (size > FrameRate.SAMPLES) removeFirst()
                }
            }
        }
        ticks++
    }

    override fun rows(): List<Row> = stats.map { stat ->
        val value = values[stat]
        val history = if (stat == Stat.FPS) rate.history() else histories[stat]?.toFloatArray() ?: FloatArray(0)
        val outOf = when (stat) {
            Stat.RAM -> phoneTotalMb
            Stat.CLOCK -> (cores.maxKhz.maxOrNull() ?: 0L) / 1e6f
            else -> 0f
        }
        val bars = bars(stat)
        Row(stat, value, history, stat.top(history, outOf), value != null && stat.worrying(value, phoneFreeMb),
            detail = if (stat == Stat.RAM) phoneFreeMb?.let { "${Stat.megabytes(it)} free" } else null, bars = bars,
            groups = cores.clusters.takeIf { stat == Stat.CORES || stat == Stat.CLOCK },
            clusters = if (stat == Stat.CLOCK) clusters() else null)
    }

    private fun clusters(): List<Cluster>? {
        val now = clocks ?: return null
        return (0..(cores.clusters.maxOrNull() ?: -1)).map { cluster ->
            val members = cores.clusters.indices.filter { cores.clusters[it] == cluster }
            Cluster(members.size, members.maxOf { now[it] } / 1e6f, members.maxOf { cores.maxKhz[it] } / 1e6f)
        }
    }

    private fun bars(stat: Stat): FloatArray? = when (stat) {
        Stat.CORES -> loads?.let { load -> FloatArray(load.size) { load[it] / 100f } }
        Stat.CLOCK -> clocks?.let { now ->
            FloatArray(now.size) { core -> cores.maxKhz[core].takeIf { it > 0 }?.let { now[core] / it.toFloat() } ?: 0f }
        }
        else -> null
    }

    private fun readStat(pid: Int) = runCatching { CpuUse.ticks(File("/proc/$pid/stat").readText()) }.getOrNull()

    private companion object {
        const val STALE_NS = 1_500_000_000L
        const val EVERY_SECOND = 4L
        /** The battery's temperature moves slowly, and asking takes a binder call. */
        const val EVERY_FOUR_SECONDS = 16L
    }
}
