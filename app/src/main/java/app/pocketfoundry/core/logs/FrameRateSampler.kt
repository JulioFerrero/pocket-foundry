package app.pocketfoundry.core.logs

import app.pocketfoundry.core.game.FrameCounter
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.readOrEmpty
import kotlin.concurrent.thread

internal class FrameRateSampler(private val paths: Paths) {
    private val rates = mutableListOf<Float>()
    private val sampling = thread(name = "pocketfoundry-game-results", isDaemon = true) {
        try {
            waitForMap()
            sample()
        } catch (_: InterruptedException) {
        }
    }

    fun rates(): List<Float> = synchronized(rates) { rates.toList() }

    fun stop() = sampling.interrupt()

    // The loading screen's few frames a second aren't the game's.
    private fun waitForMap() {
        do {
            Thread.sleep(EVERY_MS)
            val log = paths.gameLog.readOrEmpty()
        } while (MAP_LOADED.none { it in log })
    }

    private fun sample() {
        val counter = FrameCounter(paths.frames)
        var last: FrameCounter.Sample? = null
        while (true) {
            Thread.sleep(EVERY_MS)
            val now = counter.sample() ?: continue
            val rate = rate(last, now)
            last = now
            if (rate != null) synchronized(rates) { rates += rate }
        }
    }

    companion object {
        const val EVERY_MS = 5_000L
        private val MAP_LOADED = listOf("Loading script.dat", "Checksum for script __level__")

        internal fun rate(before: FrameCounter.Sample?, now: FrameCounter.Sample): Float? {
            if (before == null || now.frames <= before.frames || now.swappedNs <= before.swappedNs) return null
            return (now.frames - before.frames) * 1e9f / (now.swappedNs - before.swappedNs)
        }
    }
}
