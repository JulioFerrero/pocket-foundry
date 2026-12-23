package app.pocketfoundry.core.runtime

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.pocketfoundry.core.system.KernelFiles
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.readOrEmpty
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class Program private constructor(private val process: Process, val pid: Int) {
    val isAlive get() = process.isAlive

    fun waitFor(): Exit = Exit(process.waitFor())

    fun waitFor(seconds: Long): Exit? = waitFor(seconds, TimeUnit.SECONDS)

    fun waitFor(timeout: Long, unit: TimeUnit): Exit? =
        if (process.waitFor(timeout, unit)) Exit(process.exitValue()) else null

    /** A program that has just exited may already be gone. */
    fun signal(signal: Int) {
        try {
            Os.kill(pid, signal)
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.ESRCH) throw e
        }
    }

    /**
     * On Android destroy() and destroyForcibly() both send SIGTERM, which a program hung in a GPU driver ignores.
     */
    fun kill() = signal(OsConstants.SIGKILL)

    /** Factorio exits with 255 when a mod or its files stop it. */
    class Exit(val status: Int) {
        val signal: String? get() = (status - SIGNALLED).takeIf { it in 1..LAST_SIGNAL }?.let(::signalName)
        override fun toString() = signal?.let { "$status, killed by $it" } ?: "$status"
    }

    companion object {
        private const val SIGNALLED = 128
        private const val LAST_SIGNAL = 64
        internal const val RESTART_LIBRARIES = "GLIBC_LD_LIBRARY_PATH"
        internal const val HYBRIS_LINKER_DIR = "HYBRIS_LINKER_DIR"
        /** Unit tests' Android has OsConstants all 0. */
        private val SIGNALS = mapOf(4 to "SIGILL", 6 to "SIGABRT", 7 to "SIGBUS", 9 to "SIGKILL", 11 to "SIGSEGV",
                                    15 to "SIGTERM")

        fun signalName(number: Int) = SIGNALS[number] ?: "signal $number"

        fun start(paths: Paths, command: List<String>, log: File, environment: Map<String, String> = emptyMap(),
                  libraryPath: List<File> = listOf(paths.lib), appendLog: Boolean = false): Program {
            val libraries = libraryPath.joinToString(":") { it.path }
            val pb = ProcessBuilder(listOf(paths.loader.path, "--library-path", libraries) + command)
            pb.environment().apply {
                clear()
                put("HOME", paths.home.path)
                put("TMPDIR", paths.tmp.path)
                put("XDG_RUNTIME_DIR", paths.tmp.path)
                put("PATH", "/system/bin")
                put("LANG", "C.UTF-8")
                put("XLOCALEDIR", paths.xLocales.path)
                put("GCONV_PATH", paths.gconv.path)
                put("TZ", posixTimeZone(TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000))
                put("DISPLAY", paths.xSocket.path)
                // Our glibc runs a program that runs itself again (Factorio after a mod change or an update) through
                // the loader, without --library-path.
                put(RESTART_LIBRARIES, libraries)
                // libhybris was built to find its linker under /data/data/<package>, which is the main user's folder,
                // so in a Secure Folder (/data/user/150) every game quit as it started.
                put(HYBRIS_LINKER_DIR, paths.hybrisLinker.path)
                putAll(environment)
            }
            val output = if (appendLog) ProcessBuilder.Redirect.appendTo(log) else ProcessBuilder.Redirect.to(log)
            val process = pb.redirectErrorStream(true).redirectOutput(output).start()
            val pid = try {
                childPid(command.first())
            } catch (e: IOException) {
                process.destroy()
                throw e
            }
            return Program(process, pid)
        }

        /** Android's Process doesn't expose its pid. */
        private fun childPid(needle: String): Int {
            val me = android.os.Process.myPid().toString()
            val child = File("/proc").listFiles { f -> f.name.all(Char::isDigit) }?.firstOrNull { dir ->
                val parent = KernelFiles.statFields(File(dir, "stat").readOrEmpty()).getOrNull(1)
                parent == me && File(dir, "cmdline").readOrEmpty().contains(needle)
            }
            return child?.name?.toInt() ?: throw IOException("Can't find the process of $needle")
        }

        /** No tz database in the runtime. POSIX offsets are west-positive. */
        internal fun posixTimeZone(offsetMinutes: Int): String {
            val sign = if (offsetMinutes >= 0) "-" else "+"
            val abs = Math.abs(offsetMinutes)
            // In some languages format() writes digits glibc can't read.
            return "UTC%s%02d:%02d".format(Locale.ROOT, sign, abs / 60, abs % 60)
        }
    }
}
