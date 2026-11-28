package app.pocketfoundry.core.stats

import java.util.Locale
import kotlin.math.roundToInt

/**
 * What the game screen's overlay can show, each a module the player turns on (Settings -> Interface): read from its own
 * source (StatsSampler) and kept for a graph of the last ten seconds. [id]: its name in the settings. [label]: what's
 * written by its number.
 */
enum class Stat(val id: String, val label: String) {
    /** The game's frames a second, as our SDL counts them. */
    FPS("fps", "FPS"),
    /** The longest frame of the last second, in milliseconds: what a stutter is. */
    FRAME("ms", "ms"),
    /** The game's share of all the phone's cores, in percent. */
    CPU("cpu", "CPU"),
    /** The game's load on each core (bars, CoreLoad); the number is the busiest's, in percent. */
    CORES("cores", "cores"),
    /** Each core's clock (bars, against its highest); the number is the fastest's, in GHz. */
    CLOCK("clock", "GHz"),
    /** The game's memory, in MB, and the phone's left. */
    RAM("ram", "RAM"),
    /** The GPU's load, in percent, where the phone lets an app read it (GpuLoad). */
    GPU("gpu", "GPU"),
    /** The battery's temperature, in °C: the one every phone gives an app. */
    TEMP("temp", "°C");

    /** The number as it's shown: 60, 17, 34%, 2.9, 2.1G, 850M, 41. */
    fun number(value: Float): String = when (this) {
        FPS, FRAME, TEMP -> value.roundToInt().toString()
        CPU, CORES, GPU -> "${value.roundToInt()}%"
        CLOCK -> String.format(Locale.ROOT, "%.1f", value)
        RAM -> megabytes(value)
    }

    /**
     * The graph's top for [history]: what the stat runs up to, or the highest value in it where that's higher. [outOf]:
     * what it's out of where that's the phone's, 0 where unknown: RAM's memory, CLOCK's fastest clock.
     */
    fun top(history: FloatArray, outOf: Float): Float {
        val usual = when (this) {
            FPS -> 60f
            FRAME -> 50f
            CPU, CORES, GPU -> 100f
            CLOCK, RAM -> outOf
            TEMP -> 50f
        }
        return maxOf(usual, history.maxOrNull() ?: 0f, 1f)
    }

    /** A number that points to trouble, shown amber. [phoneFreeMb]: the phone's memory left, which RAM is about. */
    fun worrying(value: Float, phoneFreeMb: Float?): Boolean = when (this) {
        FPS -> value >= 1f && value < 29.5f
        FRAME -> value > 50f
        RAM -> phoneFreeMb != null && phoneFreeMb < LOW_FREE_MB
        TEMP -> value >= 45f
        CPU, CORES, CLOCK, GPU -> false
    }

    companion object {
        /** What the overlay shows once it's turned on, before the player picks. */
        val DEFAULT = listOf(FPS, CPU, RAM, GPU)
        /** Under this much free, Android is about to close apps for memory. */
        private const val LOW_FREE_MB = 500f

        fun of(id: String) = entries.firstOrNull { it.id == id }

        /** "2.1G" from 1000 MB up, "850M" under it. */
        fun megabytes(mb: Float) = if (mb >= 1000f) String.format(Locale.ROOT, "%.1fG", mb / 1024f) else "${mb.roundToInt()}M"
    }
}
