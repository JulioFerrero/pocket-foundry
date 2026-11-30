package app.pocketfoundry.core.game

import java.io.File
import java.io.RandomAccessFile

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

    var windowOpened = false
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

    companion object {
        const val WINDOW_POLL_MS = 250L
        const val POLL_MS = 1_000L
        private const val WINDOW_TIMEOUT_MS = 60_000L
        private const val CRASH_TRACE_MS = 20_000L
        const val QUIT_HANG_MS = 10_000L
        private const val WINDOW_OPENED = "Initialised OpenGL"
        private const val DEVICE_LOST = "zink: DEVICE LOST!"
        private const val CRASH_DIALOG = "Unexpected error occurred"
        private const val QUITTING = "Quitting: "
        private val NO_WINDOW = listOf("Failed to create an application window", "Failed to create OpenGL context",
                                       GameEnding.CRASHED)
        private val MARKER_LENGTH = (NO_WINDOW + listOf(WINDOW_OPENED, DEVICE_LOST, CRASH_DIALOG, QUITTING))
            .maxOf { it.length }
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
