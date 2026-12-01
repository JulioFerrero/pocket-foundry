package app.pocketfoundry.core.game

import android.os.SystemClock
import android.system.OsConstants
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.runtime.Program
import app.pocketfoundry.core.system.Paths
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Termux:X11 runs its X server in a Java VM of its own (app_process), 40 MB more for a server that only needs Java
 * to announce itself to the screen.
 */
internal object XServer {
    /** A Galaxy A03s's ART, without its boot image, needs 6 s to reach the X server's main. */
    private const val START_TIMEOUT_MS = 30_000L
    private const val POLL_MS = 50L

    private var server: Process? = null
    private var windowManager: Program? = null

    val running get() = server != null

    fun start(paths: Paths, environment: Map<String, String>) {
        // A server that died with the app leaves these behind.
        paths.xSocket.delete()
        paths.xLock.delete()
        paths.screenSocket.delete()
        val pb = ProcessBuilder(paths.xServer.path, ":${Paths.DISPLAY}", "-ac")
        pb.environment().apply {
            remove("LD_PRELOAD")
            put("TMPDIR", paths.tmp.path)
            put("XKB_CONFIG_ROOT", paths.xkb.path)
            put("XLORIE_LIB", paths.xlorie.path)
            put("LORIE_SOCKET", paths.screenSocket.path)
            putAll(environment)
        }
        val started = pb.redirectErrorStream(true).start()
        server = started
        keepLog(started, paths.x11Log)
        val deadline = SystemClock.elapsedRealtime() + START_TIMEOUT_MS
        while (!paths.xSocket.exists()) {
            if (!started.isAlive) throw IOException("The X server exited (${Program.Exit(started.exitValue())}); " +
                                                    "see ${paths.x11Log.name}")
            if (SystemClock.elapsedRealtime() > deadline) {
                // On a Galaxy A03s one still starting outlived destroy()'s SIGTERM and slowed the next start.
                started.destroyForcibly()
                throw IOException("The X server didn't start in ${START_TIMEOUT_MS / 1000} s")
            }
            Thread.sleep(POLL_MS)
        }
        ScreenLog.add("X server started")
    }

    fun startWindowManager(paths: Paths) {
        windowManager = Program.start(paths, listOf(paths.windowManager.path), paths.wmLog)
    }

    fun stop() {
        windowManager?.signal(OsConstants.SIGTERM)
        server?.destroy()
        windowManager = null
        server = null
    }

    private fun keepLog(server: Process, log: File) = thread(name = "pocketfoundry-x11-log", isDaemon = true) {
        log.printWriter().use { out ->
            try {
                server.inputStream.bufferedReader().forEachLine {
                    if (ScreenLog.isScreenLine(it)) ScreenLog.add(it)
                    else {
                        out.println(it)
                        out.flush()
                    }
                }
            } catch (e: IOException) {
                // destroy() closes the X server's output while it's read.
            }
        }
    }
}
