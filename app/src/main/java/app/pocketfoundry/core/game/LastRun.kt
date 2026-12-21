package app.pocketfoundry.core.game

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings.Global as GlobalSettings
import androidx.core.content.edit
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.runtime.Program
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.Settings.SpriteQuality
import app.pocketfoundry.core.system.readOrEmpty

/**
 * Short of memory, Android's low-memory killer closes the app, the only process of the two it knows, and the game goes
 * with it: neither can log a word.
 */
object LastRun {
    private const val OPENED = "gameOpened"
    private const val DRIVER = "gameDriver"
    private const val LAUNCHED = "gameLaunched"
    private const val QUIT = "gameQuit"
    private const val BOOT = "gameBoot"

    fun opened(context: Context, paths: Paths, driver: String) {
        paths.lastMemory.delete()
        Settings.prefs(context).edit(commit = true) {
            putLong(OPENED, System.currentTimeMillis())
            putString(DRIVER, driver)
            putBoolean(LAUNCHED, false)
            putInt(BOOT, bootCount(context))
            remove(QUIT)
        }
    }

    private fun bootCount(context: Context) =
        GlobalSettings.getInt(context.contentResolver, GlobalSettings.BOOT_COUNT, -1)

    fun quit(context: Context) = Settings.prefs(context).edit(commit = true) { putBoolean(QUIT, true) }

    fun launched(context: Context, driver: String) = Settings.prefs(context).edit(commit = true) {
        putString(DRIVER, driver)
        putBoolean(LAUNCHED, true)
    }

    fun closed(context: Context) = Settings.prefs(context).edit {
        remove(OPENED)
        remove(DRIVER)
        remove(LAUNCHED)
        remove(QUIT)
        remove(BOOT)
    }

    /** Some phones' cleaners kill the app after a game is swiped away. */
    fun check(context: Context): GameEnding.Ending? {
        val prefs = Settings.prefs(context)
        val opened = prefs.getLong(OPENED, 0L).takeIf { it > 0 } ?: return null
        val driver = prefs.getString(DRIVER, null).orEmpty()
        val launched = prefs.getBoolean(LAUNCHED, false)
        val quit = prefs.getBoolean(QUIT, false)
        val boot = prefs.getInt(BOOT, -1)
        closed(context)
        val paths = Paths(context)
        val exit = lastExit(context, opened)
        val restarted = exit == null && boot >= 0 && bootCount(context).let { it >= 0 && it != boot }
        if (restarted) forgetCaches(paths)
        val stage = if (launched) GameEnding.stage(paths.gameLog) else null
        val memory = paths.lastMemory.readOrEmpty().takeIf { it.isNotBlank() }
        val ended = sentence(exit, Build.VERSION.SDK_INT, stage, restarted)?.takeIf { !quit }
        val settings = Settings(context)
        val lowered = if (ended != null && !restarted) lowerSprites(exit, stage, settings.spriteQuality) else null
        if (lowered != null) AutoChanges.around(context, { ended }) { settings.spriteQuality = lowered }
        ScreenLog.addAfterDeath(paths, exit?.let { (it.timestamp - opened) / 1000.0 },
                           line(exit, Build.VERSION.SDK_INT, memory) + (if (quit) " · after the game was swiped away" else "") +
                               (if (restarted) " · the phone restarted: the ASTC blocks and the atlas cache are made again" else "") +
                               (lowered?.let { " · the next game loads ${it.label} sprites on the same driver" } ?: "") +
                               traceLines(exit))
        return ended?.let {
            GameEnding.Ending(driver, null, false, closedBy = lowered?.let { to -> GameEnding.spritesLowered(it, to) } ?: it,
                           closedForMemory = exit?.reason == ApplicationExitInfo.REASON_LOW_MEMORY,
                           spritesLoweredTo = lowered)
        }
    }

    private fun forgetCaches(paths: Paths) {
        paths.astcCache.deleteRecursively()
        paths.atlasCache.delete()
        paths.atlasCacheNames.delete()
    }

    /**
     * A phone that doesn't report its memory kills, or its maker's own killer, closes the app without saying it was for
     * memory.
     */
    internal fun lowerSprites(exit: Exit?, stage: GameEnding.Stage?, sprites: SpriteQuality) =
        GameEnding.lowerSprites(sprites, stage, forMemory = exit?.reason == ApplicationExitInfo.REASON_LOW_MEMORY,
                                maybeMemory = exit == null || exit.reason in MAYBE_MEMORY)

    internal class Exit(val reason: Int, val status: Int, val description: String?, val rssKb: Long,
                        val importance: Int, val timestamp: Long, val lowMemoryKillsReported: Boolean,
                        val trace: List<String> = emptyList())

    internal fun traceLines(exit: Exit?): String {
        if (exit == null || exit.trace.isEmpty()) return ""
        val what = if (exit.reason == ApplicationExitInfo.REASON_ANR) "the app's threads when it stopped responding"
                   else "where the app crashed"
        return "\n          $what:" + exit.trace.joinToString("") { "\n          $it" }
    }

    /** The main thread is the one that didn't answer; another holding the lock it waits on is why. */
    internal fun anrThreads(trace: Sequence<String>): List<String> {
        val threads = mutableListOf<MutableList<String>>()
        var current: MutableList<String>? = null
        for (line in trace) {
            current = when {
                line.startsWith("\"") -> mutableListOf(line).also { threads += it }
                line.isBlank() -> null
                else -> current?.apply { add(line.trim()) }
            }
        }
        val main = threads.firstOrNull { it[0].startsWith("\"main\"") } ?: return emptyList()
        val holder = main.firstNotNullOfOrNull { HELD_BY.find(it)?.groupValues?.get(1) }
            ?.let { tid -> threads.firstOrNull { it !== main && " tid=$tid " in it[0] } }
        return listOfNotNull(main, holder).flatMap { thread ->
            listOf(thread[0]) + thread.drop(1).filter { FRAME.containsMatchIn(it) }.take(TRACE_FRAMES)
                .map { it.replace(BUILD_ID, "") }
        }
    }

    private val HELD_BY = Regex("""held by thread (\d+)""")
    private val FRAME = Regex("""^(native: #|at |- )""")
    private val BUILD_ID = Regex(""" \(BuildId: [0-9a-f]+\)""")
    private const val TRACE_FRAMES = 40

    /**
     * Android writes an exit as UNKNOWN when the process goes and fills in the signal a moment later, by which time it
     * may have started the app again (a vivo X200 Ultra, within a second).
     */
    private fun lastExit(context: Context, since: Long): Exit? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val manager = context.getSystemService(ActivityManager::class.java) ?: return null
        val deadline = SystemClock.elapsedRealtime() + SETTLE_MS
        while (true) {
            val info = runCatching { manager.getHistoricalProcessExitReasons(null, 0, RECORDS) }.getOrNull()
                ?.filter { it.timestamp >= since && it.processName == context.packageName }
                ?.maxByOrNull { it.timestamp }
            if (info?.reason != ApplicationExitInfo.REASON_UNKNOWN || SystemClock.elapsedRealtime() >= deadline) {
                return info?.let {
                    val trace = runCatching {
                        when (it.reason) {
                            ApplicationExitInfo.REASON_ANR ->
                                it.traceInputStream?.bufferedReader()?.useLines(::anrThreads)
                            ApplicationExitInfo.REASON_CRASH_NATIVE ->
                                it.traceInputStream?.use { Tombstone.crash(it.readBytes(), TRACE_FRAMES) }
                            else -> null
                        }
                    }.getOrNull().orEmpty()
                    Exit(it.reason, it.status, it.description, it.rss, it.importance, it.timestamp,
                         ActivityManager.isLowMemoryKillReportSupported(), trace)
                }
            }
            Thread.sleep(SETTLE_POLL_MS)
        }
    }

    internal fun line(exit: Exit?, sdk: Int, memory: String?): String {
        val what = when {
            exit != null -> {
                val status = exit.status.takeIf { it != 0 }?.let { ", status $it" } ?: ""
                val note = exit.description?.takeIf { it.isNotBlank() }?.let { ", \"$it\"" } ?: ""
                val unreported = if (!exit.lowMemoryKillsReported && exit.reason in MAYBE_MEMORY)
                    "; this phone doesn't report low-memory kills" else ""
                // Android doesn't always fill in the app's memory.
                val app = exit.rssKb.takeIf { it > 0 }?.let { "app ${it / 1024} MB, " } ?: ""
                "the app ended (Android: ${REASONS[exit.reason] ?: "reason ${exit.reason}"}$status$note; " +
                    "${app}importance ${exit.importance}$unreported)"
            }
            sdk < Build.VERSION_CODES.R -> "the app ended during this game: Android 10 doesn't record why"
            else -> "the app ended during this game: Android kept no reason"
        }
        return what + (memory?.let { " · last memory: $it" } ?: "")
    }

    internal fun sentence(exit: Exit?, sdk: Int, stage: GameEnding.Stage?, restarted: Boolean = false): String? {
        val time = stage?.words ?: "before the game started"
        if (restarted) return "The phone restarted $time."
        if (exit == null) return "The app closed $time" +
            (if (sdk < Build.VERSION_CODES.R) " (Android 10 doesn't say why)." else ".")
        return when (exit.reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY -> "The phone ran out of memory $time: Android closed the app."
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "The app crashed $time."
            ApplicationExitInfo.REASON_ANR -> "The app stopped responding $time."
            ApplicationExitInfo.REASON_SIGNALED -> "The app was killed (${Program.signalName(exit.status)}) $time."
            ApplicationExitInfo.REASON_EXIT_SELF -> "The app closed itself $time."
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ->
                "Android closed the app $time: it used too much of the phone."
            ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED, ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> null
            else -> "Android closed the app $time."
        }
    }

    private const val RECORDS = 8
    private const val SETTLE_MS = 5_000L
    private const val SETTLE_POLL_MS = 250L
    /** Where the phone doesn't report low-memory kills, they show as one of these. */
    private val MAYBE_MEMORY = setOf(ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_OTHER,
                                     ApplicationExitInfo.REASON_UNKNOWN)
    private val REASONS = mapOf(
        ApplicationExitInfo.REASON_UNKNOWN to "UNKNOWN",
        ApplicationExitInfo.REASON_EXIT_SELF to "EXIT_SELF",
        ApplicationExitInfo.REASON_SIGNALED to "SIGNALED",
        ApplicationExitInfo.REASON_LOW_MEMORY to "LOW_MEMORY",
        ApplicationExitInfo.REASON_CRASH to "CRASH",
        ApplicationExitInfo.REASON_CRASH_NATIVE to "CRASH_NATIVE",
        ApplicationExitInfo.REASON_ANR to "ANR",
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE to "INITIALIZATION_FAILURE",
        ApplicationExitInfo.REASON_PERMISSION_CHANGE to "PERMISSION_CHANGE",
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE to "EXCESSIVE_RESOURCE_USAGE",
        ApplicationExitInfo.REASON_USER_REQUESTED to "USER_REQUESTED",
        ApplicationExitInfo.REASON_USER_STOPPED to "USER_STOPPED",
        ApplicationExitInfo.REASON_DEPENDENCY_DIED to "DEPENDENCY_DIED",
        ApplicationExitInfo.REASON_OTHER to "OTHER",
        ApplicationExitInfo.REASON_FREEZER to "FREEZER",
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE to "PACKAGE_STATE_CHANGE",
        ApplicationExitInfo.REASON_PACKAGE_UPDATED to "PACKAGE_UPDATED")
}
