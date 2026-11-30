package app.pocketfoundry.core.logs

import android.content.Context
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.TAG
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import kotlin.concurrent.thread

/** Termux:X11 logs the screen's side only to logcat, and reading logcat from the app can pop up a system dialog. */
object ScreenLog {
    internal val SCREEN_LINES = listOf("buffer ", "screen: ", "frames: ")
    private const val CRASH_LINES = 30

    private var file: File? = null
    private var start = 0L
    @Volatile var driver: String? = null
        private set

    fun isScreenLine(line: String) = SCREEN_LINES.any(line::startsWith)

    fun install() {
        try {
            val (read, write) = Os.pipe()
            Os.dup2(write, OsConstants.STDERR_FILENO)
            Os.close(write)
            thread(isDaemon = true, name = "screen stderr") {
                FileInputStream(read).bufferedReader().forEachLine { if (isScreenLine(it)) add(it) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "screen.log won't have the screen's lines", e)
        }
    }

    @Synchronized
    fun begin(context: Context, driver: String) {
        file = Paths(context).screenLog.apply { writeText("") }
        start = SystemClock.uptimeMillis()
        this.driver = driver
    }

    @Synchronized
    fun add(line: String) {
        val file = file ?: return
        write(file, sinceStart(), line)
    }

    @Synchronized
    fun addAfterDeath(paths: Paths, seconds: Double?, line: String) {
        if (file == null) write(paths.screenLog, seconds, line)
    }

    @Synchronized
    fun crash(paths: Paths, thread: Thread, error: Throwable) {
        val trace = error.stackTraceToString().lines().map { it.trim() }.filter { it.isNotEmpty() }.take(CRASH_LINES)
        write(file ?: paths.screenLog, file?.let { sinceStart() },
              "the app crashed (thread ${thread.name}):\n" + trace.joinToString("\n") { "          $it" })
    }

    private fun sinceStart() = (SystemClock.uptimeMillis() - start) / 1000.0

    private fun write(file: File, seconds: Double?, line: String) {
        val time = seconds?.let { "%6.1f s".format(Locale.ROOT, it) } ?: "     ? s"
        try {
            file.appendText("$time  $line\n")
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't write screen.log: $line", e)
        }
    }

    fun playing(driver: String) {
        this.driver = driver
    }
}
