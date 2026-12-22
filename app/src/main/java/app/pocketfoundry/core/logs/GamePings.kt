package app.pocketfoundry.core.logs

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import app.pocketfoundry.core.drivers.Gpu
import app.pocketfoundry.core.system.Http
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.Settings.Consent
import app.pocketfoundry.core.system.TAG
import org.json.JSONObject
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.math.roundToInt

object GamePings {
    private const val URL = "https://pings.pocketfoundry.dev/ping"
    private const val EVERY_MS = 5 * 60_000L
    private const val GAME = "pingGame"

    private class Running(val ping: JSONObject, val clock: PlayClock, var sender: Thread?)

    private var running: Running? = null

    @Synchronized
    fun start(context: Context, install: String, driver: String) {
        running?.sender?.interrupt()
        val app = context.applicationContext
        val game = UUID.randomUUID().toString()
        // Kept for the next time the app opens, if Android kills it first.
        Settings.prefs(app).edit(commit = true) { putString(GAME, game) }
        val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
        val ping = ping(install, game, Phone.name ?: Build.MODEL, Gpu.name, driver, version)
        val clock = PlayClock(SystemClock.elapsedRealtime())
        running = Running(ping, clock, sender(ping, clock))
    }

    @Synchronized
    fun pause() {
        val run = running ?: return
        run.sender?.interrupt()
        run.sender = null
        run.clock.pause(SystemClock.elapsedRealtime())
        val ping = with(run.ping, played(run.clock), null, late = false).put("paused", true)
        thread(name = "pocketfoundry-pings-pause", isDaemon = true) { send(ping) }
    }

    @Synchronized
    fun resume() {
        val run = running ?: return
        run.clock.resume(SystemClock.elapsedRealtime())
        run.sender = sender(run.ping, run.clock)
    }

    private fun sender(ping: JSONObject, clock: PlayClock) = thread(name = "pocketfoundry-pings", isDaemon = true) {
        try {
            while (synchronized(this) { running?.sender } === Thread.currentThread()) {
                send(with(ping, played(clock), null, late = false))
                Thread.sleep(EVERY_MS)
            }
        } catch (_: InterruptedException) {
        }
    }

    private fun played(clock: PlayClock) = minutes(clock.played(SystemClock.elapsedRealtime()))

    /** Also when the app opens again after Android killed it in a game, [install] asked only then. */
    fun end(context: Context, outcome: String, install: () -> String) {
        val app = context.applicationContext
        val prefs = Settings.prefs(app)
        val game = prefs.getString(GAME, null) ?: return
        prefs.edit(commit = true) { remove(GAME) }
        val run = synchronized(this) { running.also { running = null } }?.takeIf { it.ping.optString("game") == game }
        run?.sender?.interrupt()
        if (Settings(app).shareResults != Consent.ON) return
        val ping = if (run != null) with(run.ping, played(run.clock), outcome, late = false)
                   else with(JSONObject().put("install", install()).put("game", game), null, outcome, late = true)
        thread(name = "pocketfoundry-pings-end", isDaemon = true) { send(ping) }
    }

    /** The server refuses longer ones. */
    internal fun ping(install: String, game: String, phone: String, gpu: String?, driver: String, version: String) =
        JSONObject().put("install", install).put("game", game).put("phone", phone.take(64)).put("gpu", gpu?.take(96))
            .put("driver", driver.take(64)).put("version", version.take(32))

    internal fun with(ping: JSONObject, minutes: Double?, end: String?, late: Boolean): JSONObject =
        JSONObject(ping.toString()).apply {
            minutes?.let { put("minutes", it) }
            end?.let { put("end", it.take(32)) }
            if (late) put("late", true)
        }

    internal fun minutes(ms: Long) = (ms / 6_000.0).roundToInt() / 10.0

    private fun send(ping: JSONObject) {
        runCatching { Http.post(URL, ping.toString().toByteArray(), "application/json", timeoutMs = 10_000) }
            .onFailure { Log.w(TAG, "Ping not sent", it) }
    }
}

internal class PlayClock(private var since: Long) {
    private var before = 0L
    private var paused = false

    @Synchronized
    fun pause(now: Long) {
        if (paused) return
        before += now - since
        paused = true
    }

    @Synchronized
    fun resume(now: Long) {
        if (!paused) return
        since = now
        paused = false
    }

    @Synchronized
    fun played(now: Long) = if (paused) before else before + now - since
}
