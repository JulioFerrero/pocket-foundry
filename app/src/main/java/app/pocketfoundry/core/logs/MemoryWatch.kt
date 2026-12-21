package app.pocketfoundry.core.logs

import app.pocketfoundry.core.runtime.Program
import app.pocketfoundry.core.system.KernelFiles
import app.pocketfoundry.core.system.Paths
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Short of memory, Android's low-memory killer closes the app, the only process of the two it knows, and the game goes
 * with it before either can log a word.
 */
class MemoryWatch(private val paths: Paths, private val game: Program) {
    @Volatile var last: String? = null
        private set

    init {
        thread(name = "pocketfoundry-game-memory", isDaemon = true) { watch() }
    }

    private fun watch() {
        var logged: List<Long>? = null
        val logs = LogSync(paths)
        while (game.isAlive) {
            val status = KernelFiles.status(game.pid)
            val phone = KernelFiles.meminfo()
            val used = status["VmRSS"]
            val free = phone["MemAvailable"]
            val gpu = KernelFiles.long(paths.gpuMemory)?.let { it / 1024 }
            if (used != null && free != null) {
                val reading = describe(used, status["VmSwap"], gpu, free, phone["SwapFree"])
                last = reading
                runCatching { paths.lastMemory.writeText(reading) }
                val now = listOf(used, free, gpu ?: 0)
                if (logged == null || now.zip(logged).any { (a, b) -> abs(a - b) >= STEP_KB }) {
                    ScreenLog.add("memory: $reading")
                    logged = now
                }
            }
            logs.sync()
            Thread.sleep(POLL_MS)
        }
    }

    companion object {
        private const val POLL_MS = 2000L
        private const val STEP_KB = 128 * 1024L

        internal fun describe(gameKb: Long, gameSwapKb: Long?, gpuKb: Long?, freeKb: Long, swapFreeKb: Long?) =
            "game ${gameKb / 1024} MB" +
                (gameSwapKb?.takeIf { it >= 1024 }?.let { " (+${it / 1024} MB swapped)" } ?: "") +
                (gpuKb?.let { ", ${it / 1024} MB counted on the GPU" } ?: "") +
                ", phone free ${freeKb / 1024} MB" +
                (swapFreeKb?.let { ", swap free ${it / 1024} MB" } ?: "")
    }
}
