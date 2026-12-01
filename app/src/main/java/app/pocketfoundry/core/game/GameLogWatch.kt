package app.pocketfoundry.core.game

import android.os.SystemClock
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.runtime.Program
import java.io.File
import java.io.RandomAccessFile
import kotlin.concurrent.thread

/**
 * Without a window or GL context Factorio doesn't exit: it spins with nothing on screen, deaf to SIGTERM.
 * Crashing before it has one (a driver failing as it starts), it symbolizes its stack trace for a minute or more,
 * in the dark.
 *
 * Once Zink has lost the GPU, Factorio goes on with nothing to draw with: a black or frozen screen, and memory
 * growing by gigabytes (a Mali-G52 on PanVK-kbase went from 2 to 5.6 GB in 20 s). Once Factorio has crashed, it
 * writes its stack trace, then waits on a small desktop dialog over a black screen ("Unexpected error occurred
 * ... open the folder containing the log file?") that players can't make sense of. Quit from its own menu, Factorio
 * can hang instead of exiting (a Redmi Note 12 Pro on Turnip, still there 48 s after "Quitting: user-quit.").
 */
internal class GameLogWatch(private val startedAt: Long) {
    enum class Stop { NO_WINDOW, LOST_GPU, CRASHED, QUIT_HUNG }

    @Volatile var windowOpened = false
        private set
    @Volatile var stopped: Stop? = null
        private set
    private var tail = ""
    private var crashedAt = 0L
    private var quittingAt = 0L
    val crashed get() = crashedAt > 0

    fun watchingWindow(now: Long) = !windowOpened && now - startedAt < WINDOW_TIMEOUT_MS

    fun waited(now: Long, quitting: Boolean): Stop? = when {
        quittingAt > 0 && !quitting && now - quittingAt > QUIT_HANG_MS -> Stop.QUIT_HUNG
        crashed && now - crashedAt > CRASH_TRACE_MS -> Stop.CRASHED
        else -> null
    }

    fun read(new: String, now: Long): Stop? {
        // A line can be written across two polls.
        val text = tail + new
        tail = text.takeLast(MARKER_LENGTH)
        if (!crashed && GameEnding.CRASHED in text) crashedAt = now
        if (quittingAt == 0L && QUITTING in text) quittingAt = now
        if (watchingWindow(now)) {
            if (WINDOW_OPENED in text) windowOpened = true
            else if (NO_WINDOW.any { it in text }) return Stop.NO_WINDOW
        }
        if (DEVICE_LOST in text) return Stop.LOST_GPU
        if (crashed && CRASH_DIALOG in text) return Stop.CRASHED
        return null
    }

    fun start(game: Program, log: File, quitting: () -> Boolean) =
        thread(name = "pocketfoundry-game-log", isDaemon = true) { watch(game, log, quitting) }

    private fun watch(game: Program, log: File, quitting: () -> Boolean) {
        val logTail = LogTail(log)
        while (game.isAlive) {
            val now = SystemClock.elapsedRealtime()
            val stop = waited(now, quitting()) ?: logTail.added()?.let { read(it, now) }
            if (stop != null) {
                stopped = stop
                stop(game, stop, log)
                return
            }
            Thread.sleep(if (watchingWindow(now)) WINDOW_POLL_MS else POLL_MS)
        }
    }

    private fun stop(game: Program, why: Stop, log: File) {
        when (why) {
            Stop.NO_WINDOW -> if (crashed) CrashFrames.log(game, log)
            Stop.LOST_GPU -> ScreenLog.add("the graphics driver lost the GPU: game stopped")
            Stop.CRASHED -> {
                CrashFrames.log(game, log)
                ScreenLog.add("Factorio crashed: game stopped")
            }
            Stop.QUIT_HUNG -> {
                val waiting = waits(game.pid).let { if (it.isEmpty()) "" else " (its threads waiting in $it)" }
                ScreenLog.add("Factorio quit but hadn't exited ${QUIT_HANG_MS / 1000} s later$waiting: game stopped")
            }
        }
        game.kill()
    }

    private fun waits(pid: Int): String = runCatching {
        File("/proc/$pid/task").listFiles().orEmpty()
            .mapNotNull { task -> runCatching { File(task, "wchan").readText().trim() }.getOrNull() }
            .filter { it.isNotEmpty() && it != "0" }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
            .joinToString(", ") { "${it.key} ${it.value}" }
    }.getOrDefault("")

    private companion object {
        const val WINDOW_POLL_MS = 250L
        const val POLL_MS = 1_000L
        const val WINDOW_TIMEOUT_MS = 60_000L
        const val CRASH_TRACE_MS = 20_000L
        const val QUIT_HANG_MS = 10_000L
        const val WINDOW_OPENED = "Initialised OpenGL"
        const val DEVICE_LOST = "zink: DEVICE LOST!"
        const val CRASH_DIALOG = "Unexpected error occurred"
        const val QUITTING = "Quitting: "
        val NO_WINDOW = listOf("Failed to create an application window", "Failed to create OpenGL context",
                               GameEnding.CRASHED)
        val MARKER_LENGTH = (NO_WINDOW + listOf(WINDOW_OPENED, DEVICE_LOST, CRASH_DIALOG, QUITTING)).maxOf { it.length }
    }
}

internal class LogTail(private val file: File) {
    private var read = 0L

    fun added(): String? = runCatching {
        RandomAccessFile(file, "r").use { log ->
            if (log.length() < read) read = 0
            ByteArray((log.length() - read).toInt()).also { log.seek(read); log.readFully(it) }
        }
    }.getOrNull()?.let { bytes ->
        read += bytes.size
        String(bytes)
    }
}

/**
 * Factorio's crash handler can name only its own functions: frames in a driver, libhybris or MobileGlues come out as
 * bare addresses (a Pixel 11's MobileGlues crash, #65), which mean nothing once the process is gone. While it writes
 * its stack trace it's still alive.
 */
internal object CrashFrames {
    private const val TRACE_START = "Generating symbolized stacktrace"
    private const val TRACE_DONE = "Stack trace logging done"
    private const val WAIT_MS = 5_000L
    private const val POLL_MS = 250L
    private val ADDRESS = Regex("0x([0-9a-fA-F]+)")

    fun log(game: Program, log: File) {
        val deadline = SystemClock.elapsedRealtime() + WAIT_MS
        var text = runCatching { log.readText() }.getOrDefault("")
        while (TRACE_DONE !in text && game.isAlive && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(POLL_MS)
            text = runCatching { log.readText() }.getOrDefault("")
        }
        val maps = runCatching { File("/proc/${game.pid}/maps").readText() }.getOrDefault("")
        val frames = frames(text, maps)
        if (frames.isNotEmpty()) ScreenLog.add("Factorio crashed in: " + frames.joinToString(" · "))
    }

    fun frames(log: String, maps: String): List<String> {
        val start = log.lastIndexOf(TRACE_START).takeIf { it >= 0 } ?: return emptyList()
        val end = log.indexOf(TRACE_DONE, start).takeIf { it >= 0 } ?: log.length
        val regions = maps.lineSequence().mapNotNull(::region).toList()
        return log.substring(start, end).lineSequence().mapNotNull { ADDRESS.matchEntire(it.trim()) }.map { match ->
            val address = match.groupValues[1].toULong(16)
            val region = regions.firstOrNull { address >= it.start && address < it.end }
            val where = region?.let { "${it.file}+0x${(address - it.start + it.offset).toString(16)}" } ?: "nowhere mapped"
            "0x${address.toString(16)} $where"
        }.toList()
    }

    private class Region(val start: ULong, val end: ULong, val offset: ULong, val file: String)

    private fun region(line: String): Region? {
        val parts = line.trim().split(Regex("\\s+"), limit = 6)
        if (parts.size < 6 || !parts[5].startsWith("/")) return null
        val (start, end) = parts[0].split('-').takeIf { it.size == 2 } ?: return null
        return runCatching {
            Region(start.toULong(16), end.toULong(16), parts[2].toULong(16), parts[5].substringAfterLast('/'))
        }.getOrNull()
    }
}
