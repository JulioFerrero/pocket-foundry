package app.pocketfoundry.core.logs

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.view.Display
import app.pocketfoundry.core.system.MIB
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Phone
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.jsonOrNull
import app.pocketfoundry.core.system.objects
import app.pocketfoundry.core.system.readOrEmpty
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import kotlin.concurrent.thread
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal object GameExtras {
    private const val HOURS_PER_PART = 3
    private const val TIMELINE_POINTS = 60
    private const val TABLET_DP = 600
    private const val MM_PER_INCH = 25.4f

    fun atStart(context: Context): JSONObject {
        val settings = Settings(context)
        return JSONObject()
            .put("when", whenPlayed(LocalDateTime.now()))
            .put("settings", JSONObject()
                .put("overlay", settings.overlayStyle.id)
                .put("vibration", settings.vibration)
                .put("border", settings.border)
                .put("fastStart", settings.fastStart)
                .put("pauseInBackground", settings.pauseInBackground)
                .put("smoothScaling", settings.smoothScaling))
    }

    fun atEnd(context: Context, paths: Paths, start: JSONObject, log: String, drawn: List<Float>, power: JSONObject?): JSONObject =
        JSONObject(start.toString())
            .put("phone", phone(context))
            .put("installedFrom", installer(context))
            .put("factorioFrom", Settings(context).factorioFrom)
            .put("mods", mods(File(paths.gameData, "mods/mod-list.json").readOrEmpty()) { File(paths.gameReadData, it).isDirectory })
            .put("loading", loading(log))
            .put("mapMb", mapMb(log) ?: JSONObject.NULL)
            .put("multiplayer", multiplayer(log))
            .put("language", LANGUAGE.find(log)?.groupValues?.get(1).orEmpty())
            .put("uiScale", UI_SCALE.find(log)?.groupValues?.get(1)?.toDouble()?.roundToInt() ?: JSONObject.NULL)
            .put("fpsTimeline", JSONArray(timeline(drawn)))
            .put("power", power ?: JSONObject.NULL)

    internal fun whenPlayed(now: LocalDateTime): JSONObject = JSONObject()
        .put("weekday", now.dayOfWeek.value)
        .put("fromHour", now.hour / HOURS_PER_PART * HOURS_PER_PART)

    internal fun timeline(drawn: List<Float>): List<Int> {
        if (drawn.isEmpty()) return emptyList()
        val points = minOf(TIMELINE_POINTS, drawn.size)
        return List(points) { point ->
            val part = drawn.subList(point * drawn.size / points, (point + 1) * drawn.size / points).sorted()
            part[part.size / 2].roundToInt()
        }
    }

    internal fun loading(log: String): JSONObject {
        val mapFrom = secondsAt(log, LOADING_MAP)
        val mapTo = secondsAt(log, LOADED_MAP)
        return JSONObject()
            .put("sprites", secondsAt(log, SPRITES_LOADED)?.roundToInt() ?: JSONObject.NULL)
            .put("menu", secondsAt(log, INITIALISED)?.roundToInt() ?: JSONObject.NULL)
            .put("map", if (mapFrom != null && mapTo != null && mapTo >= mapFrom) tenths(mapTo - mapFrom) else JSONObject.NULL)
    }

    private fun secondsAt(log: String, line: Regex): Double? = line.findAll(log).lastOrNull()?.groupValues?.get(1)?.toDouble()

    private fun tenths(value: Double) = (value * 10).roundToLong() / 10.0

    internal fun mapMb(log: String): Long? = LEVEL_BYTES.findAll(log).lastOrNull()?.groupValues?.get(1)?.toLong()?.div(MIB)

    internal fun mods(list: String, official: (String) -> Boolean): JSONObject {
        val on = jsonOrNull(list)?.optJSONArray("mods")?.objects().orEmpty().filter { it.optBoolean("enabled", true) }
            .map { it.optString("name") }
        return JSONObject()
            .put("added", on.count { !official(it) })
            .put("official", JSONArray(on.filter { it != "base" && official(it) }.sorted()))
    }

    internal fun multiplayer(log: String) = when {
        "ClientMultiplayerManager" in log -> "joined"
        "ServerMultiplayerManager" in log -> "hosted"
        else -> "no"
    }

    private fun phone(context: Context): JSONObject {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val mode = display?.mode
        val metrics = context.resources.displayMetrics
        return JSONObject()
            .put("ramGb", Phone.of(context).ramGb)
            .put("chip", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else "")
            .put("screen", mode?.let { "${maxOf(it.physicalWidth, it.physicalHeight)}x${minOf(it.physicalWidth, it.physicalHeight)}" }.orEmpty())
            .put("screenMm", mode?.let { screenMm(it.physicalWidth, it.physicalHeight, metrics.xdpi, metrics.ydpi) } ?: JSONObject.NULL)
            .put("hz", display?.supportedModes?.maxOfOrNull { it.refreshRate }?.roundToInt() ?: JSONObject.NULL)
            .put("tablet", context.resources.configuration.smallestScreenWidthDp >= TABLET_DP)
    }

    internal fun screenMm(width: Int, height: Int, xdpi: Float, ydpi: Float): String? {
        if (xdpi <= 0 || ydpi <= 0) return null
        val across = (width / xdpi * MM_PER_INCH).roundToInt()
        val down = (height / ydpi * MM_PER_INCH).roundToInt()
        return "${maxOf(across, down)}x${minOf(across, down)}"
    }

    private fun installer(context: Context): String = runCatching {
        val packages = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) packages.getInstallSourceInfo(context.packageName).installingPackageName
        else @Suppress("DEPRECATION") packages.getInstallerPackageName(context.packageName)
    }.getOrNull().orEmpty()

    private val SPRITES_LOADED = Regex("""(?m)^\s*(\d+\.\d+) Sprites loaded""")
    private val INITIALISED = Regex("""(?m)^\s*(\d+\.\d+) Factorio initialised""")
    private val LOADING_MAP = Regex("""(?m)^\s*(\d+\.\d+) Loading map """)
    private val LOADED_MAP = Regex("""(?m)^\s*(\d+\.\d+) Loading script\.dat""")
    private val LEVEL_BYTES = Regex("""(?m)^\s*\d+\.\d+ Loading level\.dat: (\d+) bytes""")
    private val LANGUAGE = Regex("""\[Lang: ([A-Za-z-]{2,10})]""")
    private val UI_SCALE = Regex("""\[UIScale: [^\]]*\((\d+(?:\.\d+)?)%\)""")
}

internal class PowerUse {
    class Reading(val percent: Int, val pluggedIn: Boolean, val celsius: Double, val throttling: Int)

    private var first: Reading? = null
    private var last: Reading? = null
    private var hottest = Double.NEGATIVE_INFINITY
    private var throttling = 0
    private var charged = false
    private var readings = 0

    @Synchronized
    fun add(reading: Reading) {
        if (first == null) first = reading
        last = reading
        hottest = maxOf(hottest, reading.celsius)
        throttling = maxOf(throttling, reading.throttling)
        charged = charged || reading.pluggedIn
        readings++
    }

    @Synchronized
    fun toJson(): JSONObject? {
        val from = first ?: return null
        val to = last ?: return null
        return JSONObject()
            .put("startPercent", from.percent)
            .put("endPercent", to.percent)
            .put("charged", charged)
            .put("startCelsius", from.celsius)
            .put("maxCelsius", hottest)
            .put("maxThrottling", throttling)
            .put("minutes", (readings - 1) * PowerSampler.EVERY_MS / 60_000)
    }
}

internal class PowerSampler(private val context: Context) {
    private val use = PowerUse()
    private val sampling = thread(name = "pocketfoundry-power", isDaemon = true) {
        try {
            while (true) {
                read()?.let(use::add)
                Thread.sleep(EVERY_MS)
            }
        } catch (_: InterruptedException) {
        }
    }

    fun toJson() = use.toJson()

    fun stop() = sampling.interrupt()

    private fun read(): PowerUse.Reading? {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 0).takeIf { it > 0 } ?: return null
        return PowerUse.Reading(
            percent = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / scale,
            pluggedIn = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
            celsius = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0,
            throttling = context.getSystemService(PowerManager::class.java).currentThermalStatus,
        )
    }

    companion object {
        const val EVERY_MS = 60_000L
    }
}
