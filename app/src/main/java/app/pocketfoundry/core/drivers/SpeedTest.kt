package app.pocketfoundry.core.drivers

import android.content.Context
import app.pocketfoundry.core.runtime.Program
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.X11Prefs
import app.pocketfoundry.core.system.objects
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

object SpeedTest {
    private const val TIMEOUT_S = 40L
    /**
     * At their default resolutions a Galaxy S10 with PanVK drew 86 test frames a second and 17 to 24 of Factorio's
     * (0.23); a Galaxy S20 with PanVK-kbase 121 and 37 to 45 (0.34).
     */
    private const val GAME_SHARE = 0.28
    /** Below half the game's frame rate, a coarser resolution is worth its blur. */
    private const val ENOUGH = 0.5
    private const val PART = "speed test"
    private val ANSWERS = setOf(0)

    data class Measured(val width: Int, val height: Int, val ms: Double) {
        val pixels get() = width.toLong() * height
        fun toJson(): JSONObject = JSONObject().put("width", width).put("height", height).put("ms", ms)
    }

    /**
     * A driver that crashes the speed test crashes the game the same way: a Pixel 11's and a Galaxy S24's ANGLE did
     * both, and the game was started on it all the same (#65). One that draws nothing, with no OpenGL 3.3 context or
     * stuck, gives the game nothing to draw with either.
     */
    class Run(val measured: List<Measured>, private val exit: Program.Exit?) {
        val drewNothing get() = exit?.signal == null && measured.isEmpty()

        val failure: String? get() = when {
            exit?.signal != null -> "the speed test crashed (${exit.signal})"
            !drewNothing -> null
            exit == null -> "the speed test drew nothing in $TIMEOUT_S s"
            else -> "the speed test drew nothing (exit ${exit.status})"
        }
    }

    class Model(val fixedMs: Double, val msPerMegapixel: Double) {
        fun fps(pixels: Long) = 1000 / (fixedMs + msPerMegapixel * pixels / 1e6)
    }

    class Fit(val scale: Int, val light: Boolean)

    fun scales(x11: X11Prefs) = x11.resolutionScales.filter { it >= x11.defaultResolutionScale }

    fun measure(context: Context, paths: Paths, driver: String, environment: Map<String, String>): Run {
        val x11 = X11Prefs(context)
        val sizes = scales(x11).let { listOf(it.first(), it.last()).distinct() }.map(x11::gameSize)
        CheckLog.note(paths, PART)
        // MobileGlues has no GLX, and the SDL build is slower: on a Xiaomi 12T the phone's Vulkan drew 9.7 ms a frame
        // through it against 5.0 straight on GLX.
        val test = if (Route.of(paths, driver) == Route.MOBILEGLUES) paths.speedTestSdl else paths.speedTest
        val command = listOf(test.path) + sizes.map { (width, height) -> "${width}x$height" }
        // Frames would wait for the display.
        val ran = CheckLog.runLogged(paths, driver, command, environment + ("vblank_mode" to "0"), TIMEOUT_S, ANSWERS)
        return Run(parse(ran.output), ran.exit)
    }

    private val LINE = Regex("""speedtest: (\d+)x(\d+) (\d+) frames in (\d+) ms""")

    internal fun parse(log: String): List<Measured> =
        LINE.findAll(log.substringAfterLast(CheckLog.MARK + PART)).map { line ->
            val (width, height, frames, ms) = line.destructured
            Measured(width.toInt(), height.toInt(), ms.toDouble() / frames.toInt())
        }.toList()

    fun toJson(measured: List<Measured>) = JSONArray(measured.map { it.toJson() })

    fun fromJson(json: JSONArray): List<Measured> =
        json.objects().map { Measured(it.getInt("width"), it.getInt("height"), it.getDouble("ms")) }

    internal fun model(measured: List<Measured>): Model? {
        val fine = measured.maxByOrNull { it.pixels } ?: return null
        val coarse = measured.minBy { it.pixels }
        if (fine.pixels == coarse.pixels) return Model(0.0, fine.ms / (fine.pixels / 1e6))
        // A coarser frame can take longer (a hiccup).
        val perMegapixel = ((fine.ms - coarse.ms) / ((fine.pixels - coarse.pixels) / 1e6)).coerceAtLeast(0.0)
        return Model((fine.ms - perMegapixel * fine.pixels / 1e6).coerceAtLeast(0.0), perMegapixel)
    }

    internal fun fit(model: Model, sizes: List<Pair<Int, Long>>, target: Double): Fit {
        val scale = sizes.firstOrNull { (_, pixels) -> model.fps(pixels) >= target }?.first
        return if (scale != null) Fit(scale, light = false) else Fit(sizes.last().first, light = true)
    }

    fun fit(context: Context, measured: List<Measured>, frameRate: Int): Fit? {
        val model = model(measured) ?: return null
        val x11 = X11Prefs(context)
        val sizes = scales(x11).map { scale ->
            x11.gameSize(scale).let { (width, height) -> scale to width.toLong() * height }
        }
        return fit(model, sizes, target = frameRate * ENOUGH / GAME_SHARE)
    }

    fun summary(measured: List<Measured>) = measured.mapIndexed { i, m ->
        "%.1f%s at %dx%d".format(Locale.ROOT, m.ms, if (i == 0) " ms a frame" else "", m.width, m.height)
    }.joinToString(", ")
}
