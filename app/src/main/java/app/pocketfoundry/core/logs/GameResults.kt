package app.pocketfoundry.core.logs

import android.content.Context
import android.os.Build
import android.util.Log
import app.pocketfoundry.core.controller.Input
import app.pocketfoundry.core.controller.InputUse
import app.pocketfoundry.core.controller.SavedLayout
import app.pocketfoundry.core.drivers.DriverCheck
import app.pocketfoundry.core.drivers.DriverRecords
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Gpu
import app.pocketfoundry.core.drivers.SpeedTest
import app.pocketfoundry.core.game.FrameCounter
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.X11Prefs
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * How a game ran, sent after it to Pocket Foundry's report server, only once the player said yes to it
 * (Settings.shareResults): the phone, its GPU and driver, who chose the driver and why, what every driver's check and
 * speed test found, the game's settings, the controls (their mode, every button's place and size, the gamepads,
 * keyboards and mice connected, and what the game was played with), its frames a second while it drew and how it
 * ended, and the game's logs when it didn't end well. No saves and nothing personal; before that yes, nothing is
 * measured or sent. Acrarium groups them by driver, outcome and GPU. What's kept and for how long: Reports.PRIVACY.
 */
object GameResults {
    /** Acrarium's reporter for its "Pocket Foundry results" app: it can send and nothing else. */
    private const val REPORTER = "vcrMPQzmdNUKoUDP:tPDxgYHxxSPRT0TI"
    private const val EVERY_MS = 5_000L

    /** How a game ended, for Acrarium to group by: the words stay as they are, or its groups split. */
    enum class Outcome(val words: String) {
        PLAYED("played"), STOPPED("stopped"), DIDNT_START("didn't start"), FAILED("failed"),
        /** Played, but no map drew long enough to measure: the player left from Factorio's menu, or loading a save. */
        NO_MAP("no map"),
        /** The player quit after a long wait for the game to be ready (GameEnding.quitLoading). */
        QUIT_LOADING("quit while loading"),
        /** Android closed the app, and the game went with it: sent at the app's next start (LastRun). */
        APP_CLOSED("app closed");

        /** Anything but a game played comes with the logs that say why. */
        val withLogs get() = this != PLAYED && this != NO_MAP

        companion object {
            fun of(outcome: Drivers.Outcome) = when (outcome) {
                Drivers.Outcome.RAN -> PLAYED
                Drivers.Outcome.STOPPED -> STOPPED
                Drivers.Outcome.DIDNT_START -> DIDNT_START
                Drivers.Outcome.FAILED -> FAILED
            }
        }
    }

    private var sampler: Thread? = null
    private val rates = mutableListOf<Float>()

    /**
     * As a game on [driver] starts, if the player shares results: why it's on that driver and its controls, [input]
     * and the devices connected, kept for the result (the layout is read as it ends: the player may change it); what
     * it's played with is counted from now (InputUse), and its frames a second every few seconds while it draws.
     */
    @Synchronized
    fun start(context: Context, paths: Paths, driver: String, input: Input) {
        stop()
        synchronized(rates) { rates.clear() }
        InputUse.reset()
        val settings = Settings(context)
        if (settings.shareResults != Settings.ON) return
        val why = Drivers.why(context)
        val controls = JSONObject().put("input", input.name).put("mode", modeWords(input)).put("touch", settings.touch)
            .put("connected", InputUse.connected(context))
        Settings.prefs(context).edit().putString(WHY, JSONObject().put("driver", driver).put("byPlayer", why.byPlayer)
            .put("words", why.words).toString()).putString(CONTROLS, controls.toString()).apply()
        sampler = thread(name = "pocketfoundry-game-results", isDaemon = true) {
            val counter = FrameCounter(paths.frames)
            var last: FrameCounter.Sample? = null
            var playing = false
            try {
                while (true) {
                    Thread.sleep(EVERY_MS)
                    // From the map on: the loading screen's few frames a second aren't the game's.
                    if (!playing) {
                        val log = runCatching { paths.gameLog.readText() }.getOrDefault("")
                        playing = MAP_LOADED.any { it in log }
                        continue
                    }
                    val now = counter.sample() ?: continue
                    val before = last
                    last = now
                    // Paused, in the background or loading: no frames, no rate.
                    if (before == null || now.frames <= before.frames || now.swappedNs <= before.swappedNs) continue
                    val rate = (now.frames - before.frames) * 1e9f / (now.swappedNs - before.swappedNs)
                    synchronized(rates) { rates += rate }
                }
            } catch (_: InterruptedException) {
            }
        }
    }

    @Synchronized
    private fun stop() {
        sampler?.interrupt()
        sampler = null
    }

    /**
     * As the game exits, or at the app's next start for one Android closed the app in: [ending] how it ended in words
     * when it didn't end well. Sent in the background; a phone without a connection just doesn't send it.
     */
    fun finish(context: Context, paths: Paths, driverId: String, outcome: Outcome, ending: String?) {
        stop()
        Settings.prefs(context).edit().remove(KEPT).apply()
        if (Settings(context).shareResults != Settings.ON) return
        val drawn = synchronized(rates) { rates.sorted().also { rates.clear() } }
        // Read now: a next game, started straight away, writes over them.
        val log = runCatching { paths.gameLog.readText() }.getOrDefault("")
        val logs = if (outcome.withLogs) logs(paths) else null
        val app = context.applicationContext
        thread(name = "pocketfoundry-game-results-send", isDaemon = true) {
            // Sent at the next start for a game Android closed: what it was played with went with the app.
            val used = if (outcome == Outcome.APP_CLOSED) null else InputUse.snapshot()
            runCatching { send(app, driverId, outcome, ending, drawn, log, logs, used) }
                .onFailure { Log.w(TAG, "Game results not sent", it) }
        }
    }

    /**
     * A game played and swiped away (Session.quitBySwipe): its result so far, written at once, as the app may be killed
     * a second later. [finish] drops it when the game ends with the app still here; otherwise the next start sends it.
     */
    fun keep(context: Context, driverId: String) {
        if (Settings(context).shareResults != Settings.ON) return
        val drawn = synchronized(rates) { rates.toList() }
        Settings.prefs(context).edit()
            .putString(KEPT, JSONObject().put("driver", driverId).put("drawn", JSONArray(drawn.map { it.toDouble() }))
                .put("used", InputUse.snapshot()).toString())
            .commit()
    }

    /** At the app's start, off the main thread: a result [keep] wrote for a game the app went down with. */
    fun sendKept(context: Context) {
        val prefs = Settings.prefs(context)
        val kept = prefs.getString(KEPT, null) ?: return
        prefs.edit().remove(KEPT).apply()
        if (Settings(context).shareResults != Settings.ON) return
        runCatching {
            val json = JSONObject(kept)
            val rates = json.getJSONArray("drawn")
            val drawn = List(rates.length()) { rates.getDouble(it).toFloat() }.sorted()
            val log = runCatching { Paths(context).gameLog.readText() }.getOrDefault("")
            send(context, json.getString("driver"), Outcome.PLAYED, null, drawn, log, null, json.optJSONObject("used"))
        }.onFailure { Log.w(TAG, "Kept game results not sent", it) }
    }

    /**
     * [outcome], unless it says played with nothing [drawn]: a game left in Factorio's menu, which said "played" with 0
     * FPS (23 of the first 92 played), as often right after a real game as not.
     */
    internal fun outcome(outcome: Outcome, drawn: List<Float>) =
        if (outcome == Outcome.PLAYED && drawn.isEmpty()) Outcome.NO_MAP else outcome

    /** [used]: what the game was played with (InputUse), null when that isn't known. */
    private fun send(context: Context, driverId: String, played: Outcome, ending: String?, drawn: List<Float>,
                     log: String, logs: String?, used: JSONObject?) {
        val outcome = outcome(played, drawn)
        val settings = Settings(context)
        val driver = Drivers.find(context, driverId)
        val name = driver?.name ?: driverId
        val gpu = Gpu.name ?: "GPU unknown"
        val (width, height) = X11Prefs(context).let { it.gameSize(it.resolutionScale) }
        val choice = choice(context, driverId)
        val drivers = drivers(context)
        val controls = runCatching { JSONObject(Settings.prefs(context).getString(CONTROLS, null) ?: "{}") }
            .getOrDefault(JSONObject())
        val layout = Input.entries.firstOrNull { it.name == controls.optString("input") }
            ?.let { SavedLayout.snapshot(context, it) }
        val custom = JSONObject()
            .put("outcome", outcome.words)
            .put("ending", ending.orEmpty())
            .put("driver", name)
            .put("driverVersion", driver?.let { Drivers.version(context, it) }.orEmpty())
            .put("chosenBy", when (choice?.optBoolean("byPlayer")) { true -> "player"; false -> "app"; null -> "" })
            .put("chosenWhy", choice?.optString("words").orEmpty())
            .put("drivers", JSONArray(drivers.map { it.toJson() }))
            .put("gpu", gpu)
            .put("factorio", FACTORIO.find(log)?.groupValues?.get(1).orEmpty())
            .put("resolution", "${width}x$height")
            .put("frameRate", settings.frameRate)
            .put("sprites", settings.spriteQuality)
            .put("graphics", if (settings.lightGraphics) "light" else "full")
            .put("fastCpu", settings.fastCpu)
            .put("fps", percentile(drawn, 0.5))
            .put("fpsLow", percentile(drawn, 0.1))
            .put("minutesDrawn", (drawn.size * EVERY_MS / 60_000.0 * 10).roundToInt() / 10.0)
            .put("android", Build.VERSION.RELEASE)
            .put("controls", controls.optString("mode"))
            .put("touch", controls.optString("touch"))
            .put("layout", layout ?: JSONObject.NULL)
            .put("connected", controls.optJSONArray("connected") ?: JSONArray())
            .put("used", used ?: JSONObject.NULL)
        val details = listOfNotNull(
            ending,
            ("FPS ${custom.optString("fps")} (lowest tenth ${custom.optString("fpsLow")}) over " +
                "${custom.optString("minutesDrawn")} minutes drawn").takeIf { drawn.isNotEmpty() },
            choice?.let {
                if (it.optBoolean("byPlayer")) "Driver: the player's pick"
                else "Driver: the app's pick, ${it.optString("words")}"
            },
            controls.optString("mode").takeIf { it.isNotEmpty() }?.let { mode ->
                "Controls: $mode, touch ${controls.optString("touch")}"
            },
            controls.optJSONArray("connected")?.takeIf { it.length() > 0 }?.let(::connectedWords),
            used?.let { "Played with: " + InputUse.words(it) },
        ) + drivers.map { it.line() } + layout?.let(::layoutLines).orEmpty()
        Reports.post(context, REPORTER, id(context), "$name (${outcome.words}): $gpu", details.joinToString("\n"),
                     "", "", custom, logs)
    }

    /**
     * This install's random results id, which Settings shows so a player can ask for theirs to be deleted. 0.9.4-beta.1
     * sent reports and results under one; results keep it, so the ones sent already stay findable by it.
     */
    private fun id(context: Context): String {
        val prefs = Settings.prefs(context)
        prefs.getString(SHARED_ID, null)?.takeIf { !prefs.contains(ID) }?.let {
            prefs.edit().putString(ID, it).remove(SHARED_ID).apply()
        }
        return Reports.installation(context, ID)
    }

    /** As Settings shows it: the id's start, enough to find its results; none before the first one is sent. */
    fun shownId(context: Context): String? {
        val prefs = Settings.prefs(context)
        return (prefs.getString(ID, null) ?: prefs.getString(SHARED_ID, null))?.take(8)
    }

    /** Why [driverId] played, as [start] found it; null when it started on another, or before results were shared. */
    private fun choice(context: Context, driverId: String): JSONObject? =
        runCatching { JSONObject(Settings.prefs(context).getString(WHY, null) ?: return null) }.getOrNull()
            ?.takeIf { it.optString("driver") == driverId }

    /** A driver as a result tells it: what its check found, how fast it drew the speed test and its last game. */
    internal class Tried(val name: String, val version: String, val check: String?, val speed: List<SpeedTest.Measured>,
                         val lastGame: String?) {
        fun toJson(): JSONObject = JSONObject().put("name", name).put("version", version).put("check", check.orEmpty())
            .put("speed", SpeedTest.toJson(speed))
            .put("speedMs", speed.maxByOrNull { it.pixels }?.ms ?: JSONObject.NULL)
            .put("lastGame", lastGame.orEmpty())

        /** "Phone's Vulkan: Passed · speed test 4.2 ms a frame at 1721x771, 2.0 at 860x385 · last game played". */
        fun line() = "$name: " + listOfNotNull(
            check ?: "not checked",
            speed.takeIf { it.isNotEmpty() }?.let { "speed test " + SpeedTest.summary(it) },
            lastGame?.let { "last game $it" },
        ).joinToString(" · ")
    }

    /** Every driver this phone has checked, timed or played, as this version of each found. */
    private fun drivers(context: Context): List<Tried> = Drivers.all(context).mapNotNull { driver ->
        val check = DriverCheck.brief(context, driver.id)
        val speed = DriverCheck.speed(context, driver.id)
        val last = DriverRecords.outcome(context, driver.id)?.let { Outcome.of(it).words }
        if (check == null && speed.isEmpty() && last == null) null
        else Tried(driver.name, Drivers.version(context, driver), check, speed, last)
    }

    internal fun modeWords(input: Input) = when (input) {
        Input.PAD -> "pad"
        Input.KEYS -> "mouse & keys"
        Input.KEYBOARD -> "keyboard"
    }

    /** "Connected: 8BitDo Ultimate 2C Wireless (2dc8:301a), gamepad · Logitech K380 (046d:b342), keyboard, built in". */
    internal fun connectedWords(connected: JSONArray) = "Connected: " + List(connected.length()) { connected.getJSONObject(it) }
        .joinToString(" · ") { d ->
            d.optString("name") + ", " + d.optString("kinds") + if (d.optBoolean("external", true)) "" else ", built in"
        }

    /**
     * Every button of a layout snapshot (SavedLayout.snapshot), a line each: "A: 0.885, 0.895, size 0.122 · 2112,967
     * 146x146 px", x and y of the layout's frame, size of its height, then its middle and size on the player's screen.
     */
    internal fun layoutLines(layout: JSONObject): List<String> {
        val screen = layout.optJSONArray("screen")
        val head = "Layout on ${screen?.optInt(0)}x${screen?.optInt(1)} px, opacity " +
            "${(layout.optDouble("opacity", 1.0) * 100).roundToInt()}%" + (if (layout.optBoolean("hidden")) ", hidden" else "") +
            " (x, y of the frame, size of its height; middle and size in px):"
        val sets = layout.optJSONObject("sets")
        val each = if (sets == null) listOf(null to layout)
                   else sets.keys().asSequence().map { it to sets.getJSONObject(it) }.toList()
        return listOf(head) + each.flatMap { (key, set) ->
            val controls = set.optJSONArray("controls") ?: JSONArray()
            val removed = set.optJSONArray("removed")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
            listOfNotNull(key?.let { "Set ${set.optString("title", it)}:" }) +
                List(controls.length()) { controls.getJSONObject(it) }.map(::buttonLine) +
                listOfNotNull(removed.takeIf { it.isNotEmpty() }?.let { "  removed: " + it.joinToString(", ") })
        } + listOfNotNull(layout.optJSONObject("gestures")?.let { g ->
            "Gestures: " + g.keys().asSequence().joinToString(" · ") { "$it ${g.optString(it).ifEmpty { "nothing" }}" }
        })
    }

    private fun buttonLine(c: JSONObject): String {
        val px = c.optJSONArray("px")
        val place = if (px != null) " · ${px.optInt(0)},${px.optInt(1)} ${px.optInt(2)}x${px.optInt(3)} px"
                    else " · in ${c.optString("drawer")}"
        val extra = listOfNotNull(
            c.optString("sends").takeIf { it.isNotEmpty() }?.let { "sends $it" },
            c.optString("shows").takeIf { it.isNotEmpty() }?.let { "brings $it" },
            "latched".takeIf { c.optBoolean("latch") },
            c.optInt("longPressMs").takeIf { it > 0 }?.let { "long press $it ms" },
        )
        val units = c.optDouble("units", 1.0).takeIf { it != 1.0 }?.let { ", $it keys wide" }.orEmpty()
        return "  ${c.optString("id")}: ${c.optDouble("x")}, ${c.optDouble("y")}, size ${c.optDouble("size")}$units$place" +
            extra.joinToString("") { " · $it" }
    }

    /** The [share] lowest of the rates: 0.5 the middle, 0.1 the slowest tenth. 0 without any. */
    internal fun percentile(sorted: List<Float>, share: Double): Int =
        if (sorted.isEmpty()) 0 else sorted[((sorted.size - 1) * share).roundToInt()].roundToInt()

    /**
     * What a game that didn't end well needs: the screen's, the game's and the driver check's logs, whole. Its first
     * error can be anywhere: on a Pixel 10 it was 28,000 lines before the end (#65).
     */
    private fun logs(paths: Paths) = listOf(paths.screenLog, paths.gameLog, paths.driverCheckLog).joinToString("\n") {
        "── ${it.name} ──\n" + runCatching { it.readText().trimEnd() }.getOrDefault("(none)")
    }

    private const val ID = "resultsId"
    private const val WHY = "resultDriverWhy"
    private const val KEPT = "keptResult"
    private const val CONTROLS = "resultControls"
    private const val SHARED_ID = "reportInstallation"

    private val FACTORIO = Regex("""Factorio (\d+\.\d+\.\d+ \(build \d+, [^)]*\))""")
    /** What Factorio's log says as a save's map is in: a new map's script, or a save's. */
    private val MAP_LOADED = listOf("Loading script.dat", "Checksum for script __level__")
}
