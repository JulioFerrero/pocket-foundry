package app.pocketfoundry.core.logs

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.content.edit
import app.pocketfoundry.core.controller.Input
import app.pocketfoundry.core.controller.InputUse
import app.pocketfoundry.core.controller.SavedLayout
import app.pocketfoundry.core.drivers.DriverCheck
import app.pocketfoundry.core.drivers.DriverRecords
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Gpu
import app.pocketfoundry.core.drivers.Recommender
import app.pocketfoundry.core.game.FrameCounter
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.Settings.Consent
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.X11Prefs
import app.pocketfoundry.core.system.floats
import app.pocketfoundry.core.system.jsonOrNull
import app.pocketfoundry.core.system.readOrEmpty
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

object GameResults {
    /** An Acrarium reporter can send and nothing else. */
    private const val REPORTER = "vcrMPQzmdNUKoUDP:tPDxgYHxxSPRT0TI"

    /** Acrarium groups by these words: changed, its groups split. */
    enum class Outcome(val words: String) {
        PLAYED("played"), STOPPED("stopped"), DIDNT_START("didn't start"), FAILED("failed"),
        NO_MAP("no map"),
        QUIT_LOADING("quit while loading"),
        APP_CLOSED("app closed");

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

    internal class Kept(val driver: String, val drawn: List<Float>, val used: JSONObject?, val power: JSONObject? = null) {
        fun toJson(): JSONObject =
            JSONObject().put("driver", driver).put("drawn", JSONArray(drawn.map { it.toDouble() })).put("used", used)
                .put("power", power)

        companion object {
            fun fromJson(text: String): Kept {
                val json = JSONObject(text)
                return Kept(json.getString("driver"), json.getJSONArray("drawn").floats().toList(),
                            json.optJSONObject("used"), json.optJSONObject("power"))
            }
        }
    }

    private var sampler: FrameRateSampler? = null
    private var power: PowerSampler? = null

    @Synchronized
    fun start(context: Context, paths: Paths, driver: String, input: Input) {
        stopSampler()
        stopPower()
        InputUse.reset()
        val settings = Settings(context)
        val prefs = Settings.prefs(context)
        prefs.edit { for (key in listOf(WHY, CONTROLS, SETUP, MORE)) remove(key) }
        paths.unsentResult.delete()
        if (settings.shareResults == Consent.ON) {
            GamePings.start(context, id(context), Drivers.find(context, driver)?.name ?: driver)
        }
        // Kept on the phone for every game: a player who doesn't share may still send one that ended badly.
        val why = Recommender.why(context)
        prefs.edit {
            putString(WHY, DriverChoice(driver, why.byPlayer, why.words).toJson().toString())
            putString(CONTROLS, Controls.of(input, settings.touch, InputUse.connected(context)).toJson().toString())
            putString(SETUP, setupNow(context).toJson().toString())
            if (sharesMore(settings)) putString(MORE, GameExtras.atStart(context).toString())
        }
        sampler = FrameRateSampler(paths)
        if (sharesMore(settings)) power = PowerSampler(context.applicationContext)
    }

    @Synchronized
    private fun stopSampler(): FrameRateSampler? = sampler?.also {
        it.stop()
        sampler = null
    }

    @Synchronized
    private fun stopPower(): JSONObject? = power?.let {
        it.stop()
        power = null
        it.toJson()
    }

    @Synchronized
    private fun powerSoFar(): JSONObject? = power?.toJson()

    private fun sharesMore(settings: Settings) = settings.shareResults == Consent.ON && settings.shareMore == Consent.ON

    @Synchronized
    private fun rates(): List<Float> = sampler?.rates().orEmpty()

    fun end(context: Context, outcome: Outcome) {
        stopSampler()
        stopPower()
        GamePings.end(context, outcome.words) { id(context) }
    }

    fun finish(context: Context, paths: Paths, driverId: String, outcome: Outcome, ending: String?) {
        val drawn = stopSampler()?.rates().orEmpty()
        val power = stopPower()
        GamePings.end(context, outcome(outcome, drawn).words) { id(context) }
        Settings.prefs(context).edit { remove(KEPT) }
        val sharing = Settings(context).shareResults == Consent.ON
        if (!sharing && !outcome.withLogs) return
        // A next game, started straight away, writes over them.
        val log = paths.gameLog.readOrEmpty()
        val logs = if (outcome.withLogs) logs(paths) else null
        val app = context.applicationContext
        thread(name = "pocketfoundry-game-results-send", isDaemon = true) {
            // What a game Android closed was played with went with the app.
            val used = if (outcome == Outcome.APP_CLOSED) null else InputUse.snapshot()
            runCatching {
                val played = collect(app, driverId, outcome, ending, drawn, log, used, power)
                if (sharing) send(app, played, logs) else keepUnsent(paths, played, logs)
            }.onFailure { Log.w(TAG, "Game results not sent", it) }
        }
    }

    fun unsentEnding(context: Context): String? =
        unsentEnding(runCatching { Paths(context).unsentResult.readText() }.getOrNull(),
                     Settings.prefs(context).getLong(UNSENT_DECLINED, 0L), System.currentTimeMillis())

    internal fun unsentEnding(kept: String?, declinedAt: Long, now: Long): String? =
        if (now - declinedAt < UNSENT_QUIET_MS) null
        else kept?.let { runCatching { JSONObject(it).getString("ending") }.getOrNull() }

    fun sendUnsent(context: Context) {
        val app = context.applicationContext
        val file = Paths(app).unsentResult
        val text = runCatching { file.readText() }.getOrNull() ?: return
        file.delete()
        thread(name = "pocketfoundry-game-result-send-one", isDaemon = true) {
            runCatching {
                val unsent = JSONObject(text)
                Reports.post(app, REPORTER, id(app), unsent.getString("group"), unsent.getString("details"), "", "",
                             unsent.getJSONObject("custom").put("sent", "this game only"),
                             unsent.optString("logs").ifEmpty { null })
            }.onFailure { Log.w(TAG, "Game result not sent", it) }
        }
    }

    /** Several games in a row may end badly on a phone; asking after each would be asking again and again. */
    fun declineUnsent(context: Context) {
        Paths(context).unsentResult.delete()
        Settings.prefs(context).edit { putLong(UNSENT_DECLINED, System.currentTimeMillis()) }
    }

    private fun keepUnsent(paths: Paths, played: Played, logs: String?) =
        paths.unsentResult.writeText(unsent(played.ending, played.group, played.details(), played.toJson(), logs).toString())

    internal fun unsent(ending: String?, group: String, details: String, custom: JSONObject, logs: String?): JSONObject =
        JSONObject().put("ending", ending ?: "The last game didn't end well.").put("group", group)
            .put("details", details).put("custom", custom).put("logs", logs.orEmpty())

    /** After a game is swiped away, the app may be killed a second later. */
    fun keep(context: Context, driverId: String) {
        if (Settings(context).shareResults != Consent.ON) return
        val kept = Kept(driverId, rates(), InputUse.snapshot(), powerSoFar())
        Settings.prefs(context).edit(commit = true) { putString(KEPT, kept.toJson().toString()) }
    }

    fun sendKept(context: Context) {
        val prefs = Settings.prefs(context)
        val text = prefs.getString(KEPT, null) ?: return
        prefs.edit { remove(KEPT) }
        if (Settings(context).shareResults != Consent.ON) return
        runCatching {
            val kept = Kept.fromJson(text)
            GamePings.end(context, outcome(Outcome.PLAYED, kept.drawn).words) { id(context) }
            val log = Paths(context).gameLog.readOrEmpty()
            send(context, collect(context, kept.driver, Outcome.PLAYED, null, kept.drawn, log, kept.used, kept.power),
                 null)
        }.onFailure { Log.w(TAG, "Kept game results not sent", it) }
    }

    /** A game left in Factorio's menu said "played" with 0 FPS (23 of the first 92 played). */
    internal fun outcome(outcome: Outcome, drawn: List<Float>) =
        if (outcome == Outcome.PLAYED && drawn.isEmpty()) Outcome.NO_MAP else outcome

    private fun collect(context: Context, driverId: String, said: Outcome, ending: String?, drawn: List<Float>,
                        log: String, used: JSONObject?, power: JSONObject?): Played {
        val prefs = Settings.prefs(context)
        val driver = Drivers.find(context, driverId)
        val controls = Controls.fromJson(prefs.getString(CONTROLS, null))
        return Played(
            outcome = outcome(said, drawn),
            ending = ending,
            driver = driver?.name ?: driverId,
            driverVersion = driver?.let { Drivers.version(context, it) }.orEmpty(),
            choice = choice(context, driverId),
            drivers = drivers(context),
            gpu = Gpu.name ?: "GPU unknown",
            factorio = FACTORIO.find(log)?.groupValues?.get(1).orEmpty(),
            setup = setup(prefs.getString(SETUP, null)) { setupNow(context) },
            drawn = drawn,
            android = Build.VERSION.RELEASE,
            controls = controls,
            layout = controls.input?.let { SavedLayout.snapshot(context, it) },
            used = used,
            beta = Drivers.playingBeta(context, driverId) != null,
            more = jsonOrNull(prefs.getString(MORE, null))?.takeIf { sharesMore(Settings(context)) }
                ?.let { GameExtras.atEnd(context, Paths(context), it, log, drawn, power) },
        )
    }

    internal fun setup(kept: String?, now: () -> Setup) = Setup.fromJson(kept) ?: now()

    private fun setupNow(context: Context): Setup {
        val settings = Settings(context)
        val (width, height) = X11Prefs(context).let { it.gameSize(it.resolutionScale) }
        return Setup("${width}x$height", settings.frameRate, settings.spriteQuality, settings.lightGraphics,
                     settings.keepCoresAwake)
    }

    private fun send(context: Context, played: Played, logs: String?) {
        Reports.post(context, REPORTER, id(context), played.group, played.details(), "", "", played.toJson(), logs)
    }

    /** 0.9.4-beta.1 sent reports and results under one id. */
    private fun id(context: Context): String {
        val prefs = Settings.prefs(context)
        prefs.getString(SHARED_ID, null)?.takeIf { !prefs.contains(ID) }?.let {
            prefs.edit {
                putString(ID, it)
                remove(SHARED_ID)
            }
        }
        return Reports.installation(context, ID)
    }

    fun shownId(context: Context): String? {
        val prefs = Settings.prefs(context)
        return (prefs.getString(ID, null) ?: prefs.getString(SHARED_ID, null))?.take(8)
    }

    private fun choice(context: Context, driverId: String): DriverChoice? =
        Settings.prefs(context).getString(WHY, null)?.let(DriverChoice::fromJson)?.takeIf { it.driver == driverId }

    private fun drivers(context: Context): List<TriedDriver> = Drivers.all(context).mapNotNull { driver ->
        val kept = DriverCheck.kept(context, driver.id)
        val check = kept?.brief
        val speed = kept?.speed.orEmpty()
        val last = DriverRecords(context).outcome(driver.id)?.let { Outcome.of(it).words }
        if (check == null && speed.isEmpty() && last == null) null
        else TriedDriver(driver.name, Drivers.version(context, driver), check, speed, last)
    }

    /** A game's first error can be anywhere: on a Pixel 10 it was 28,000 lines before the end (#65). */
    private fun logs(paths: Paths) = listOf(paths.screenLog, paths.gameLog, paths.driverCheckLog).joinToString("\n") {
        "── ${it.name} ──\n" + runCatching { it.readText().trimEnd() }.getOrDefault("(none)")
    }

    private const val ID = "resultsId"
    private const val WHY = "resultDriverWhy"
    private const val KEPT = "keptResult"
    private const val CONTROLS = "resultControls"
    private const val SETUP = "resultSetup"
    private const val MORE = "resultMore"
    private const val SHARED_ID = "reportInstallation"
    private const val UNSENT_DECLINED = "unsentResultDeclined"
    internal const val UNSENT_QUIET_MS = 14 * 24 * 3600_000L

    private val FACTORIO = Regex("""Factorio (\d+\.\d+\.\d+ \(build \d+, [^)]*\))""")
}

internal class FrameRateSampler(private val paths: Paths) {
    private val rates = mutableListOf<Float>()
    private val sampling = thread(name = "pocketfoundry-game-results", isDaemon = true) {
        try {
            waitForMap()
            sample()
        } catch (_: InterruptedException) {
        }
    }

    fun rates(): List<Float> = synchronized(rates) { rates.toList() }

    fun stop() = sampling.interrupt()

    // The loading screen's few frames a second aren't the game's.
    private fun waitForMap() {
        do {
            Thread.sleep(EVERY_MS)
            val log = paths.gameLog.readOrEmpty()
        } while (MAP_LOADED.none { it in log })
    }

    private fun sample() {
        val counter = FrameCounter(paths.frames)
        var last: FrameCounter.Sample? = null
        while (true) {
            Thread.sleep(EVERY_MS)
            val now = counter.sample() ?: continue
            val rate = rate(last, now)
            last = now
            if (rate != null) synchronized(rates) { rates += rate }
        }
    }

    companion object {
        const val EVERY_MS = 5_000L
        private val MAP_LOADED = listOf("Loading script.dat", "Checksum for script __level__")

        internal fun rate(before: FrameCounter.Sample?, now: FrameCounter.Sample): Float? {
            if (before == null || now.frames <= before.frames || now.swappedNs <= before.swappedNs) return null
            return (now.frames - before.frames) * 1e9f / (now.swappedNs - before.swappedNs)
        }
    }
}
