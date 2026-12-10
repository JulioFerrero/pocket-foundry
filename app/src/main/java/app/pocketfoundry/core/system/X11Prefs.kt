package app.pocketfoundry.core.system

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.core.content.edit
import kotlin.math.abs
import kotlin.math.roundToInt

/** Termux:X11's X server and game screen read its own prefs. */
class X11Prefs(private val context: Context) {
    private val prefs = context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)
    /** The app's activities draw at a lower density (UI_SCALE). */
    private val dpi get() = context.applicationContext.resources.displayMetrics.densityDpi

    val defaultResolutionScale get() = ResolutionScale.default(dpi)
    val resolutionScales get() = ResolutionScale.options(defaultResolutionScale)
    fun startingResolutionScale(cpu: Boolean) = defaultResolutionScale.let { if (cpu) ResolutionScale.cpu(it) else it }

    var resolutionScale: Int
        get() = if (prefs.contains(SCALE)) prefs.getInt(SCALE, 0) else defaultResolutionScale
        set(scale) = prefs.edit {
            putString("displayResolutionMode", "scaled")
            putInt(SCALE, scale)
            putString(FILTERING, ResolutionScale.filtering(scale, Settings(context).smoothScaling))
        }

    val uiScale get() = ResolutionScale.uiScale(dpi, resolutionScale)

    /** A Galaxy S10 set to FHD+ runs its 3040 × 1440 panel at 2280 × 1080. */
    fun gameSize(scale: Int): Pair<Int, Int> {
        val size = Point()
        @Suppress("DEPRECATION")   // its replacement, WindowManager's metrics, needs Android 11
        context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(size)
        return maxOf(size.x, size.y) * 100 / scale to minOf(size.x, size.y) * 100 / scale
    }

    val hasResolutionScale get() = prefs.contains(SCALE)

    /** Installs from before the filtering followed the scale. */
    fun setFiltering() {
        val filtering = ResolutionScale.filtering(resolutionScale, Settings(context).smoothScaling)
        if (prefs.getString(FILTERING, null) != filtering) prefs.edit { putString(FILTERING, filtering) }
    }

    fun setUp() {
        val scales = resolutionScales
        val saved = resolutionScale
        if (saved !in scales) resolutionScale = ResolutionScale.nearest(scales, saved)
        setFiltering()
        // A keyboard app that sees a hardware keyboard's keys before the game turns them into text, and the game
        // doesn't see them held (WASD). Char-based input hides the game from keyboard apps as a text field, and Chinese
        // or Japanese ones then can't compose.
        if (!prefs.getBoolean("pocketFoundryKeys", false)) {
            prefs.edit {
                putBoolean("hardwareKbdScancodesWorkaround", false)
                putBoolean("enforceCharBasedInput", false)
                putBoolean("pocketFoundryKeys", true)
                remove("pocketFoundryCharInput")
            }
        }
        if (!prefs.getBoolean("pocketFoundryDefaults", false)) {
            prefs.edit {
                putString("forceOrientation", "landscape")
                putBoolean("fullscreen", true)
                putBoolean("hideCutout", true)
                putBoolean("showAdditionalKbd", false)
                putBoolean("additionalKbdVisible", false)
                putString("touchMode", DIRECT_TOUCH)
                putString("screenIdleTimeout", "never")
                putBoolean("pocketFoundryDefaults", true)
            }
        }
    }

    private companion object {
        const val SCALE = "displayScale"
        const val FILTERING = "displayFilteringMode"
        const val DIRECT_TOUCH = "3"
    }
}

object ResolutionScale {
    const val NATIVE = 100
    private const val MIN_ABOVE_NATIVE = 115
    private const val MIN_GAP = 15
    /** Our SDL accepts no lower UI scale (runtime/sdl/patches/0003). */
    internal const val MIN_UI_SCALE = 0.25f

    /** The scale that gives the game 720 lines per 384 dp, on any phone. */
    fun natural(dpi: Int) = dpi / 3f

    fun default(dpi: Int) = natural(dpi).roundToInt().let { if (it < MIN_ABOVE_NATIVE) NATIVE else it }

    const val HALF = 200

    fun options(default: Int): List<Int> {
        val coarser = (default * 3 / 2).takeIf { abs(it - HALF) >= MIN_GAP }
        return (listOf(NATIVE, 125, 150).filter { it <= default - MIN_GAP } + default + listOfNotNull(coarser) + HALF +
            cpu(default)).distinct().sorted()
    }

    /**
     * The game screen draws into buffers the X screen's size only when bilinear: smooth takes Android's bilinear
     * scaling over the screen's size four times (18 MB at 1600 × 720).
     */
    fun filtering(scale: Int, smooth: Boolean = false) =
        if (scale % NATIVE == 0 && !(smooth && scale > NATIVE)) "nearest" else "bilinear"

    /** Sharp or smooth is a choice only at whole multiples: other scales are always smooth. */
    fun canBeSharp(scale: Int) = scale % NATIVE == 0 && scale > NATIVE

    fun cpu(default: Int) = default * 2

    fun nearest(options: List<Int>, scale: Int) = options.minBy { abs(it - scale) }

    fun uiScale(dpi: Int, scale: Int) = (natural(dpi) / scale).coerceAtLeast(MIN_UI_SCALE)
}
