package app.pocketfoundry.core.steam

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.runtime.Sdl
import app.pocketfoundry.core.system.Cancel
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.TAG
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Receives length-framed binary unlock events from `libpocketfoundry-steam.so` (which already filters out modded
 * sessions using Factorio's own `achievements.dat` vs `achievements-modded.dat` startup `stat()`), persists vanilla
 * IDs to [Paths.achievementsQueue], and flushes them to Steam on a debounced background thread without blocking Factorio.
 */
object SteamAchievementBridge {
    internal const val SOCKET_ENV = "POCKETFOUNDRY_STEAM"
    internal const val HEADER_SIZE = 2
    internal const val MAX_BODY_LEN = 256
    internal const val MAX_ID_LEN = 128
    internal const val UNLOCK_PREFIX_SIZE = 1
    internal const val EVENT_UNLOCK = 1
    internal const val DEBOUNCE_MS = 1_500L
    internal const val FAILURE_COOLDOWN_MS = 30_000L

    internal val ID_PATTERN = Regex("[A-Za-z0-9_.-]{1,$MAX_ID_LEN}")

    private class ActiveFlush(val cancel: Cancel, val finished: CountDownLatch = CountDownLatch(1)) {
        var cancelled = false
    }

    private const val FLUSH_THREAD_NAME = "pocketfoundry-achievements"

    // Lock order: ingestLock -> lock (never reversed).
    private val ingestLock = Any()
    private val lock = Any()
    private val flushExecutor = ScheduledThreadPoolExecutor(1) { r ->
        Thread(r, FLUSH_THREAD_NAME).apply { isDaemon = true }
    }.apply {
        setKeepAliveTime(5, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
        removeOnCancelPolicy = true
    }
    private var generation = 0L
    private var scheduled: ScheduledFuture<*>? = null
    private var activeFlush: ActiveFlush? = null
    private var deferredWhileSyncing = false
    private var refusedToken: String? = null
    private var cooldownUntilMs = 0L

    fun environment(context: Context, paths: Paths): Map<String, String> =
        environment(paths, Settings(context).steamAchievements)

    internal fun environment(paths: Paths, enabled: Boolean): Map<String, String> =
        if (enabled && paths.steamAchievements.exists()) {
            mapOf(
                "LD_PRELOAD" to paths.steamAchievements.path,
                SOCKET_ENV to paths.steamSocket.path,
            )
        } else {
            emptyMap()
        }

    fun start(context: Context) {
        val app = context.applicationContext
        val paths = Paths(app)
        Sdl.serve(paths.steamSocket) { client ->
            val input = client.inputStream
            while (true) {
                val frame = readFrame(input) ?: break
                // Persist directly on Sdl.serve's socket thread: LocalServerSocket's kernel backlog absorbs bursts
                // of <=131-byte frames while avoiding an extra ingest thread and keeping writes durable immediately.
                synchronized(ingestLock) {
                    try {
                        onFrame(app, frame)
                    } catch (e: Exception) {
                        Log.w(TAG, "Steam achievements: failed to process frame", e)
                    }
                }
            }
        }
    }

    /** Reads one 2-byte LE length-prefixed binary frame, returning null on clean EOF at a frame boundary. */
    internal fun readFrame(input: InputStream): ByteArray? {
        val first = input.read()
        if (first < 0) return null
        val second = input.read()
        if (second < 0) throw EOFException("Truncated achievement frame header")
        val bodyLen = (first and 0xFF) or ((second and 0xFF) shl 8)
        if (bodyLen < 2 || bodyLen > MAX_BODY_LEN) {
            throw IOException("Invalid achievement frame length: $bodyLen")
        }
        val body = ByteArray(bodyLen)
        DataInputStream(input).readFully(body)
        return body
    }

    /** Parses a validated unlock achievement ID from a binary frame body, or null if invalid/unknown. */
    internal fun parseFrame(body: ByteArray): String? {
        if (body.size <= UNLOCK_PREFIX_SIZE || (body[0].toInt() and 0xFF) != EVENT_UNLOCK) return null
        val id = String(body, UNLOCK_PREFIX_SIZE, body.size - UNLOCK_PREFIX_SIZE, Charsets.UTF_8)
        return id.takeIf { it.matches(ID_PATTERN) }
    }

    internal fun onFrame(context: Context, body: ByteArray) {
        val app = context.applicationContext
        onFrame(
            body = body,
            paths = Paths(app),
            enabled = Settings(app).steamAchievements,
            log = { message ->
                Log.i(TAG, message)
                ScreenLog.add(message)
            },
            scheduleFlush = { scheduleFlush(app) },
        )
    }

    internal fun onFrame(
        body: ByteArray,
        paths: Paths,
        enabled: Boolean,
        log: (String) -> Unit = { Log.i(TAG, it) },
        scheduleFlush: () -> Unit = {},
    ): Boolean {
        val id = parseFrame(body) ?: return false
        if (!enabled) return false
        if (!AchievementQueue.enqueue(paths.achievementsQueue, id)) return false
        log("Steam achievements: queued $id")
        scheduleFlush()
        return true
    }

    internal fun logOutcome(outcome: AchievementSync.Outcome) {
        if (outcome.unlocked.isNotEmpty()) {
            val message = "Steam: unlocked ${outcome.unlocked.joinToString(", ")}"
            Log.i(TAG, message)
            ScreenLog.add(message)
        }
        outcome.warning?.let { warning ->
            Log.w(TAG, warning)
            ScreenLog.add(warning)
        }
    }

    /** Cancels queued and active live flushes without blocking the caller (safe from the UI thread). */
    fun cancelPending() {
        val toCancel = synchronized(lock) { cancelLocked()?.cancel }
        // Cancel::ask runs SteamConnection.close(); keep network teardown off the UI thread.
        if (toCancel != null) {
            thread(name = "pocketfoundry-ach-cancel", isDaemon = true) { toCancel.ask() }
        }
    }

    /**
     * Waits for any in-progress incoming frame to finish persisting, then cancels any pending or active live flush
     * and waits up to [ms] ms for it to finish.
     */
    fun stopWithin(ms: Long) {
        val active = synchronized(ingestLock) {
            synchronized(lock) { cancelLocked() }
        }
        if (active != null) {
            active.cancel.ask()
            try {
                active.finished.await(ms, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun cancelLocked(): ActiveFlush? {
        generation++
        deferredWhileSyncing = false
        refusedToken = null
        cooldownUntilMs = 0L
        scheduled?.cancel(false)
        scheduled = null
        activeFlush?.cancelled = true
        return activeFlush
    }

    /** Schedules a flush if an earlier live flush was deferred because [SteamSync] was running (no disk I/O). */
    fun resumeDeferred(context: Context) {
        if (consumeDeferred()) scheduleFlush(context.applicationContext)
    }

    internal fun consumeDeferred(): Boolean = synchronized(lock) {
        if (!deferredWhileSyncing) false
        else {
            deferredWhileSyncing = false
            true
        }
    }

    internal fun scheduleWith(task: (Long) -> Unit, delayMs: Long = DEBOUNCE_MS): Long = synchronized(lock) {
        scheduleLocked(task, delayMs)
    }

    internal fun scheduleIfCurrent(expectedGen: Long, task: (Long) -> Unit, delayMs: Long = DEBOUNCE_MS): Long? =
        synchronized(lock) {
            if (generation != expectedGen) null else scheduleLocked(task, delayMs)
        }

    private fun scheduleLocked(task: (Long) -> Unit, delayMs: Long): Long {
        val gen = ++generation
        scheduled?.cancel(false)
        scheduled = flushExecutor.schedule({
            synchronized(lock) {
                if (generation != gen) return@schedule
                scheduled = null
            }
            try {
                task(gen)
            } catch (e: Exception) {
                Log.w(TAG, "Steam achievement flush task failed", e)
            }
        }, delayMs, TimeUnit.MILLISECONDS)
        return gen
    }

    internal fun pendingScheduled(): Boolean = synchronized(lock) { scheduled != null }

    internal fun currentGeneration(): Long = synchronized(lock) { generation }

    internal fun runUnderIngestLockForTest(task: () -> Unit) {
        synchronized(ingestLock) { task() }
    }

    private fun scheduleFlush(app: Context, delayMs: Long = DEBOUNCE_MS) {
        scheduleWith({ gen -> flushLive(app, gen) }, delayMs)
    }

    /**
     * Runs on the `pocketfoundry-achievements` daemon thread after the debounce delay, never blocking Factorio,
     * the Unix socket acceptor thread, or the UI thread. Does not renew or mutate [SteamState].
     */
    private fun flushLive(context: Context, gen: Long) {
        if (!Settings(context).steamAchievements) return
        val paths = Paths(context)
        val state = SteamState.of(context)
        flushLive(
            gen = gen,
            queueFile = paths.achievementsQueue,
            account = state.account,
            enabled = { Settings(context).steamAchievements },
            clockMs = { SystemClock.elapsedRealtime() },
            isSyncRunning = { SteamSync.running },
            runFlush = { account, cancel ->
                SteamConnection(cancel).use { steam ->
                    steam.logOn(account, state.loginId, renew = false)
                    AchievementSync.flushQueue(paths.achievementsQueue, steam, cancel)
                }
            },
            onOutcome = ::logOutcome,
            onReschedule = { expectedGen, delayMs ->
                scheduleIfCurrent(expectedGen, { nextGen -> flushLive(context, nextGen) }, delayMs)
            },
            onResumeDeferred = { resumeDeferred(context) },
            onScreenLog = ScreenLog::add,
        )
    }

    internal fun flushLive(
        gen: Long,
        queueFile: File,
        account: SteamState.Account?,
        enabled: () -> Boolean,
        clockMs: () -> Long,
        isSyncRunning: () -> Boolean,
        runFlush: (SteamState.Account, Cancel) -> AchievementSync.Outcome,
        onOutcome: (AchievementSync.Outcome) -> Unit,
        onReschedule: (Long, Long) -> Unit,
        onResumeDeferred: () -> Unit,
        onScreenLog: (String) -> Unit,
        log: (warn: Boolean, message: String, error: Throwable?) -> Unit = { warn, msg, err ->
            if (warn) Log.w(TAG, msg, err) else Log.i(TAG, msg)
        },
    ) {
        if (!enabled()) return
        val pending = AchievementQueue.read(queueFile)
        if (pending.isEmpty()) return
        if (account == null) {
            log(false, "Steam achievements: ${pending.size} queued, waiting for Steam sign-in", null)
            return
        }

        val nowMs = clockMs()
        val active = ActiveFlush(Cancel())
        var skippedByRefusal = false
        var cooldownRemainingMs = 0L
        val deferBeforeConnect = synchronized(lock) {
            if (generation != gen) return
            if (refusedToken == account.token) {
                skippedByRefusal = true
                false
            } else if (nowMs < cooldownUntilMs) {
                cooldownRemainingMs = cooldownUntilMs - nowMs
                false
            } else if (isSyncRunning()) {
                deferredWhileSyncing = true
                true
            } else {
                deferredWhileSyncing = false
                activeFlush = active
                false
            }
        }
        if (skippedByRefusal) {
            log(false, "Steam achievements: skipping live flush until Steam sign-in is refreshed", null)
            return
        }
        if (cooldownRemainingMs > 0L) {
            val retryDelayMs = cooldownRemainingMs.coerceAtLeast(DEBOUNCE_MS)
            log(false, "Steam achievements: deferring live flush for ${retryDelayMs}ms (${pending.size} unlock(s))", null)
            onReschedule(gen, retryDelayMs)
            return
        }
        if (deferBeforeConnect) {
            log(false, "Steam achievements: deferring live flush while Steam Cloud sync is running", null)
            if (!isSyncRunning()) onResumeDeferred()
            return
        }
        try {
            if (active.cancel.asked || !enabled()) return
            log(false, "Steam achievements: flushing ${pending.size} unlock(s)", null)
            val outcome = runFlush(account, active.cancel)
            onOutcome(outcome)
            if (outcome.warning != null && outcome.unlocked.isEmpty()) {
                synchronized(lock) {
                    if (!active.cancelled && !active.cancel.asked) {
                        cooldownUntilMs = clockMs() + FAILURE_COOLDOWN_MS
                    }
                }
            }
        } catch (e: SteamRefused) {
            if (e.again) {
                val firstForToken = synchronized(lock) {
                    if (active.cancelled || active.cancel.asked) return@synchronized false
                    val first = refusedToken != account.token
                    refusedToken = account.token
                    first
                }
                if (firstForToken) {
                    log(true, "Steam achievement unlock refused: ${e.result}", null)
                    onScreenLog("Steam achievements waiting: sign in to Steam again")
                }
            } else {
                val armed = synchronized(lock) {
                    if (active.cancelled || active.cancel.asked) return@synchronized false
                    cooldownUntilMs = clockMs() + FAILURE_COOLDOWN_MS
                    true
                }
                if (armed) log(true, "Steam achievement unlock refused: ${e.result}", null)
            }
        } catch (e: Exception) {
            val armed = synchronized(lock) {
                if (active.cancelled || active.cancel.asked) return@synchronized false
                cooldownUntilMs = clockMs() + FAILURE_COOLDOWN_MS
                true
            }
            if (armed) log(true, "Steam achievement unlock deferred to next sync", e)
        } finally {
            synchronized(lock) {
                if (activeFlush === active) activeFlush = null
            }
            active.finished.countDown()
        }
    }
}
