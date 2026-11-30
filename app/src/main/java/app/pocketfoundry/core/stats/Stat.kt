package app.pocketfoundry.core.stats

import java.util.Locale
import kotlin.math.roundToInt

enum class Stat(val id: String, val label: String) {
    FPS("fps", "FPS"),
    FRAME("ms", "ms"),
    CPU("cpu", "CPU"),
    CORES("cores", "cores"),
    CLOCK("clock", "GHz"),
    RAM("ram", "RAM"),
    GPU("gpu", "GPU"),
    /** The battery's is the only temperature every phone gives an app. */
    TEMP("temp", "°C");

    fun number(value: Float): String = when (this) {
        FPS, FRAME, TEMP -> value.roundToInt().toString()
        CPU, CORES, GPU -> "${value.roundToInt()}%"
        CLOCK -> String.format(Locale.ROOT, "%.1f", value)
        RAM -> megabytes(value)
    }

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

    fun worrying(value: Float, phoneFreeMb: Float?): Boolean = when (this) {
        FPS -> value >= 1f && value < 29.5f
        FRAME -> value > 50f
        RAM -> phoneFreeMb != null && phoneFreeMb < LOW_FREE_MB
        TEMP -> value >= 45f
        CPU, CORES, CLOCK, GPU -> false
    }

    companion object {
        val DEFAULT = listOf(FPS, CPU, RAM, GPU)
        /** Under this much free, Android is about to close apps for memory. */
        private const val LOW_FREE_MB = 500f

        fun of(id: String) = entries.firstOrNull { it.id == id }

        fun megabytes(mb: Float) = if (mb >= 1000f) String.format(Locale.ROOT, "%.1fG", mb / 1024f) else "${mb.roundToInt()}M"
    }
}
