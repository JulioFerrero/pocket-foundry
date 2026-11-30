package app.pocketfoundry.core.drivers

import android.content.Context
import app.pocketfoundry.core.runtime.Program
import app.pocketfoundry.core.system.Paths

/** Before one game, a Galaxy S24's Phone's Vulkan crashed its check, then Phone's OpenGL ES its speed test. */
internal object CheckLog {
    const val MARK = "── "
    private const val PART = "${MARK}driver: "
    private const val KEEP = 256 * 1024

    class Ran(val exit: Program.Exit?, val output: String)

    fun start(context: Context, paths: Paths, driver: String, what: String): Int {
        val log = paths.driverCheckLog
        val text = kept(if (log.exists()) log.readText() else "", KEEP) + "$PART${Drivers.name(context, driver)}, $what\n"
        log.writeText(text)
        return text.length
    }

    fun since(paths: Paths, start: Int) =
        paths.driverCheckLog.readText().let { it.substring(start.coerceAtMost(it.length)) }

    fun note(paths: Paths, line: String) = paths.driverCheckLog.appendText("$MARK$line\n")

    fun runLogged(paths: Paths, driver: String, command: List<String>, environment: Map<String, String>,
                  timeoutS: Long, answers: Set<Int>): Ran {
        val log = paths.driverCheckLog
        val start = log.readText().length
        val program = Program.start(paths, command, log, environment,
                                    Route.of(paths, driver).libraryPath(paths, driver), appendLog = true)
        val exit = program.waitFor(timeoutS)
        if (exit == null) {
            program.kill()
            program.waitFor()
        }
        val output = log.readText().substring(start)
        when {
            exit == null -> note(paths, "still drawing after $timeoutS s: stopped")
            exit.status !in answers -> note(paths, "exited with $exit")
        }
        return Ran(exit, output)
    }

    internal fun kept(log: String, keep: Int): String {
        if (log.length <= keep) return log
        val tail = log.takeLast(keep)
        val start = tail.indexOf("\n$PART")
        return if (start < 0) "" else tail.substring(start + 1)
    }
}
