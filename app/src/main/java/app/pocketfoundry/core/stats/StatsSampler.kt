package app.pocketfoundry.core.stats

import app.pocketfoundry.core.game.FrameCounter
import app.pocketfoundry.core.game.FrameRate
import app.pocketfoundry.core.logs.MemoryWatch
import java.io.File

/**
 * The overlay's numbers: every [FrameRate.TICK_MS] its [stats] are read, each from its own source, and the last ten
 * seconds of each kept for its graph. Sources that can't say give null: no game yet, or a phone or driver that keeps
 * it to itself; a stat that hasn't said a thing a few seconds in leaves the overlay ([shown]), unless it's a [preview]
 * (the layout editor without a game), which shows them all, empty.
 */
class StatsSampler(
    private val frames: FrameCounter,
    /** The game's process, or null while there's none. */
    private val gamePid: () -> Int?,
    /** The battery's temperature (batteryTemperature), asked only every few seconds. */
    private val temperature: () -> Float?,
    private val gpuLoad: GpuLoad? = GpuLoad.find(),
    private val preview: Boolean = false,
    private val cpu: CpuUse = CpuUse.ofThisPhone(),
) {
    /** Which stats, in the order shown. */
    var stats: List<Stat> = Stat.DEFAULT

    /** A stat as the overlay draws it: [value] null for none yet, [top] its graph's ceiling. */
    class Row(val stat: Stat, val value: Float?, val history: FloatArray, val top: Float, val worrying: Boolean)

    private val rate = FrameRate()
    private val values = HashMap<Stat, Float?>()
    private val histories = HashMap<Stat, ArrayDeque<Float>>()
    private val seen = HashSet<Stat>()
    private var ticks = 0L
    private var phoneTotalMb = 0f
    private var phoneFreeMb: Float? = null
    private var gpuTotalMb = 0f
    private var lastTemperature: Float? = null

    /** Reads every stat shown, at [nowNs] (System.nanoTime, which SDL stamps the frames with). */
    fun tick(nowNs: Long) {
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
        sample?.gpuTotalMb?.takeIf { it > 0 }?.let { gpuTotalMb = it.toFloat() }
        if (Stat.TEMP in stats && ticks % TEMPERATURE_EVERY == 0L) lastTemperature = temperature()
        for (stat in stats) {
            val value = when (stat) {
                Stat.FPS -> if (sample != null) rate.current else null
                Stat.FRAME -> sample?.longestFrameUs?.takeIf { drawing && it > 0 }?.let { it / 1000f }
                Stat.CPU -> cpu.add(pid?.let { readStat(it) }, nowNs)
                Stat.RAM -> status["VmRSS"]?.let { it / 1024f }
                Stat.GPU -> if (pid != null) gpuLoad?.read() else null
                Stat.VRAM -> sample?.gpuUsedMb?.takeIf { it > 0 }?.toFloat()
                Stat.TEMP -> lastTemperature
            }
            values[stat] = value
            if (value != null) {
                seen += stat
                histories.getOrPut(stat) { ArrayDeque() }.apply {
                    addLast(value)
                    while (size > FrameRate.SAMPLES) removeFirst()
                }
            }
        }
        ticks++
    }

    /** Whether [stat] has a place on the overlay: it has said something, or it's early, or it's a preview. */
    fun shown(stat: Stat) = preview || stat in seen || ticks < WAIT_TICKS

    /** The stats shown, as drawn. */
    fun rows(): List<Row> = stats.filter(::shown).map { stat ->
        val value = values[stat]
        val history = if (stat == Stat.FPS) rate.history() else histories[stat]?.toFloatArray() ?: FloatArray(0)
        val total = when (stat) {
            Stat.RAM -> phoneTotalMb
            Stat.VRAM -> gpuTotalMb
            else -> 0f
        }
        Row(stat, value, history, stat.top(history, total), value != null && stat.worrying(value, phoneFreeMb))
    }

    private fun readStat(pid: Int) = runCatching { CpuUse.ticks(File("/proc/$pid/stat").readText()) }.getOrNull()

    private companion object {
        /** A frame older than this: the game isn't drawing, and its last second's longest frame is old news. */
        const val STALE_NS = 1_500_000_000L
        /** About every four seconds: the battery's temperature moves slowly, and asking takes a binder call. */
        const val TEMPERATURE_EVERY = 16L
        /** About three seconds before a stat that hasn't said anything leaves. */
        const val WAIT_TICKS = 12L
    }
}
