package app.pocketfoundry.core.steam

import android.content.Context
import android.util.Log
import app.pocketfoundry.core.steam.CloudSaves.FACTORIO
import app.pocketfoundry.core.system.Cancel
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.TAG
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOffCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.PlayingSessionStateCallback
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps Steam showing "In-Game: Factorio" while playing on the phone, without kicking a PC session.
 */
internal class PresenceController(
    private val enabled: () -> Boolean,
    private val hasAccount: () -> Boolean,
    private val scheduler: Scheduler,
    private val pauseClearMs: Long = SteamPresence.PAUSE_CLEAR_MS,
    private val retryMs: List<Long> = SteamPresence.RETRY_MS,
    private val connect: (cancel: Cancel, events: Events) -> Link?,
) {
    interface Link {
        /** Sends Online + playing [appId]. */
        fun showPlaying(appId: Int)

        /** Closes the Steam session; sends an empty games list first when [clearGame] is true. */
        fun close(clearGame: Boolean)
    }

    interface Events {
        fun onPlayingSessionState(blocked: Boolean)
        fun onDisconnected(reason: String)
    }

    interface Scheduler {
        fun schedule(delayMs: Long, task: () -> Unit): () -> Unit
        fun runAsync(task: () -> Unit)
    }

    private val lock = Any()
    private var inGame = false
    private var paused = false
    private var blocked = false
    private var connecting = false
    private var shown = false
    private var generation = 0L
    private var pauseToken = 0L
    private var activeCancel: Cancel? = null
    private var activeLink: Link? = null
    private var cancelPauseClear: (() -> Unit)? = null
    private var retries = 0
    private var cancelRetry: (() -> Unit)? = null

    fun start() {
        synchronized(lock) {
            inGame = true
            paused = false
            blocked = false
            retries = 0
            cancelPauseTimer()
            beginIfNeeded()
        }
    }

    fun pause() {
        synchronized(lock) {
            if (!inGame || paused) return
            paused = true
            cancelPauseTimer()
            val token = pauseToken
            cancelPauseClear = scheduler.schedule(pauseClearMs) { onPauseTimeout(token) }
        }
    }

    fun resume() {
        synchronized(lock) {
            if (!inGame) return
            paused = false
            retries = 0
            cancelPauseTimer()
            beginIfNeeded()
        }
    }

    fun stop() {
        val toClose = synchronized(lock) {
            inGame = false
            paused = false
            blocked = false
            cancelPauseTimer()
            teardown(clearGame = true)
        }
        closeAsync(toClose)
    }

    fun onSettingChanged(isEnabled: Boolean) {
        val toClose = synchronized(lock) {
            if (!inGame) return
            if (!isEnabled) {
                teardown(clearGame = true)
            } else {
                retries = 0
                if (!paused) beginIfNeeded()
                null
            }
        }
        closeAsync(toClose)
    }

    private fun onPauseTimeout(expectedPause: Long) {
        val toClose = synchronized(lock) {
            if (!inGame || !paused || expectedPause != pauseToken) return
            cancelPauseClear = null
            // After a long pause, check again on resume in case a PC session has since ended.
            blocked = false
            teardown(clearGame = true)
        }
        closeAsync(toClose)
    }

    private fun beginIfNeeded() {
        if (!inGame || paused || blocked || connecting || activeLink != null) return
        if (!enabled() || !hasAccount()) return
        dropRetry()
        val gen = ++generation
        val cancel = Cancel()
        connecting = true
        activeCancel = cancel
        val events = object : Events {
            override fun onPlayingSessionState(blocked: Boolean) {
                val toClose = synchronized(lock) {
                    if (gen != generation) return
                    if (blocked) {
                        this@PresenceController.blocked = true
                        // Never send ClientGamesPlayed while blocked: Steam would log this session off.
                        teardown(clearGame = false)
                    } else null
                }
                closeAsync(toClose)
            }

            override fun onDisconnected(reason: String) {
                val toClose = synchronized(lock) {
                    if (gen != generation) return
                    teardown(clearGame = false).also { retryLater() }
                }
                closeAsync(toClose)
            }
        }
        scheduler.runAsync {
            val link = runCatching { connect(cancel, events) }.getOrNull()
            val showNow = synchronized(lock) {
                if (gen != generation || cancel.asked || !inGame || blocked || !enabled()) {
                    false
                } else if (link == null) {
                    connecting = false
                    activeCancel = null
                    retryLater()
                    false
                } else {
                    connecting = false
                    activeLink = link
                    shown = true
                    true
                }
            }
            if (showNow && link != null) {
                val ok = runCatching { link.showPlaying(FACTORIO) }.isSuccess
                if (!ok) {
                    val toClose = synchronized(lock) {
                        if (gen == generation) teardown(clearGame = false).also { retryLater() } else null
                    }
                    closeAsync(toClose)
                }
            } else if (link != null) {
                runCatching { link.close(clearGame = false) }
            }
        }
    }

    private fun retryLater() {
        if (!inGame || paused || blocked || !enabled() || !hasAccount()) return
        val delay = retryMs[retries.coerceAtMost(retryMs.lastIndex)]
        retries++
        val gen = generation
        cancelRetry = scheduler.schedule(delay) {
            synchronized(lock) { if (gen == generation) beginIfNeeded() }
        }
    }

    private fun dropRetry() {
        cancelRetry?.invoke()
        cancelRetry = null
    }

    private fun cancelPauseTimer() {
        pauseToken++
        cancelPauseClear?.invoke()
        cancelPauseClear = null
    }

    private fun teardown(clearGame: Boolean): Pair<Link, Boolean>? {
        generation++
        connecting = false
        dropRetry()
        val clear = clearGame && shown && !blocked
        shown = false
        val cancel = activeCancel
        activeCancel = null
        val link = activeLink
        activeLink = null
        if (link == null) cancel?.ask()
        return link?.let { it to clear }
    }

    private fun closeAsync(target: Pair<Link, Boolean>?) {
        val (link, clearGame) = target ?: return
        scheduler.runAsync { runCatching { link.close(clearGame) } }
    }
}

object SteamPresence {
    const val PAUSE_CLEAR_MS = 5 * 60_000L
    val RETRY_MS = listOf(15_000L, 30_000L, 60_000L, 2 * 60_000L, 5 * 60_000L)
    private const val SESSION_STATE_WAIT_SECONDS = 5L

    private val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "pocketfoundry-steam-presence").apply { isDaemon = true }
    }
    private val worker = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "pocketfoundry-steam-presence-io").apply { isDaemon = true }
    }

    private val scheduler = object : PresenceController.Scheduler {
        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            val future = executor.schedule(task, delayMs, TimeUnit.MILLISECONDS)
            return { future.cancel(false) }
        }

        override fun runAsync(task: () -> Unit) {
            worker.execute(task)
        }
    }

    @Volatile private var controller: PresenceController? = null

    fun start(context: Context) {
        val app = context.applicationContext
        controller(app).start()
    }

    fun pause() {
        controller?.pause()
    }

    fun resume() {
        controller?.resume()
    }

    fun stop() {
        controller?.stop()
    }

    fun onSettingChanged(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        if (enabled) controller(app).onSettingChanged(true)
        else controller?.onSettingChanged(false)
    }

    private fun controller(app: Context): PresenceController = controller ?: synchronized(this) {
        controller ?: PresenceController(
            enabled = { Settings(app).showPlayingOnSteam },
            // Never trigger Android Keystore / disk I/O under locks or on the main thread:
            // if SteamState is not yet loaded, let open() load and verify it on the IO worker.
            hasAccount = { SteamState.loaded?.let { it.account != null } ?: true },
            scheduler = scheduler,
            connect = { cancel, events -> open(app, cancel, events) },
        ).also { controller = it }
    }

    private fun open(app: Context, cancel: Cancel, events: PresenceController.Events): PresenceController.Link? {
        val state = SteamState.of(app)
        val account = state.account ?: return null
        var steam: SteamConnection? = null
        return try {
            val conn = SteamConnection(cancel).also { steam = it }
            val sessionState = CompletableFuture<Boolean>()
            val latestBlocked = AtomicBoolean(false)
            val active = AtomicBoolean(false)
            val disconnected = AtomicBoolean(false)
            conn.on(PlayingSessionStateCallback::class.java) { cb ->
                latestBlocked.set(cb.isPlayingBlocked)
                sessionState.complete(cb.isPlayingBlocked)
                if (active.get()) events.onPlayingSessionState(cb.isPlayingBlocked)
            }
            conn.on(LoggedOffCallback::class.java) { cb ->
                disconnected.set(true)
                sessionState.complete(true)
                if (active.get()) {
                    Log.i(TAG, "Steam presence logged off: ${cb.result}")
                    if (cb.result == EResult.LoggedInElsewhere) events.onPlayingSessionState(true)
                    else events.onDisconnected("Steam logged off (${cb.result})")
                }
            }
            conn.on(DisconnectedCallback::class.java) {
                disconnected.set(true)
                sessionState.complete(true)
                if (active.get()) events.onDisconnected("Steam closed the connection")
            }
            val renewed = conn.logOn(account, state.presenceLoginId)
            if (renewed !== account && !cancel.asked) {
                state.account = renewed
                state.save()
            }
            cancel.check()
            try {
                CompletableFuture.anyOf(sessionState, conn.closed).get(SESSION_STATE_WAIT_SECONDS, TimeUnit.SECONDS)
            } catch (e: TimeoutException) {
                // Proceeding is still safe: Steam refuses with LoggedInElsewhere rather than kicking the PC.
            }
            cancel.check()
            if (disconnected.get() || conn.closed.isDone) {
                Log.i(TAG, "Steam presence disconnected before starting")
                conn.close()
                return null
            }
            if (latestBlocked.get()) {
                Log.i(TAG, "Steam presence skipped: another client is already playing")
                events.onPlayingSessionState(true)
                conn.logOff()
                conn.close()
                return null
            }
            cancel.check()
            active.set(true)
            if (disconnected.get() || conn.closed.isDone) {
                conn.close()
                return null
            }
            if (latestBlocked.get()) {
                Log.i(TAG, "Steam presence skipped: another client started playing")
                events.onPlayingSessionState(true)
                conn.logOff()
                conn.close()
                return null
            }
            SteamLink(conn)
        } catch (e: SteamRefused) {
            Log.w(TAG, "Steam presence refused sign-in: ${e.result}")
            if (e.again && !cancel.asked) {
                state.account = null
                state.save()
            }
            runCatching { steam?.close() }
            null
        } catch (e: IOException) {
            Log.i(TAG, "Steam presence offline: ${e.message}")
            runCatching { steam?.close() }
            null
        } catch (e: Exception) {
            Log.w(TAG, "Steam presence failed", e)
            runCatching { steam?.close() }
            null
        }
    }

    private class SteamLink(private val conn: SteamConnection) : PresenceController.Link {
        private var closed = false

        override fun showPlaying(appId: Int) {
            synchronized(this) {
                if (closed) return
                conn.setOnline()
                conn.setGamePlaying(appId)
            }
            Log.i(TAG, "Steam presence active for app $appId")
        }

        override fun close(clearGame: Boolean) {
            synchronized(this) {
                if (closed) return
                closed = true
                if (clearGame) runCatching { conn.setGamePlaying(null) }
            }
            conn.logOff()
            conn.close()
        }
    }
}
