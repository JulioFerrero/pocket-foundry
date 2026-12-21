package app.pocketfoundry.core.game

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import app.pocketfoundry.core.logs.ScreenLog
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.concurrent.thread

/**
 * Android's performance hints for the game's threads, from the app: in the game, libandroid brought about 200 of
 * Android's libraries with it, 75 MB of its memory on a vivo X200 Ultra. Android takes the threads of another of the
 * app's processes (a vivo X200 Ultra, Android 16).
 */
internal class GameHints private constructor(private val manager: PerformanceHintManager, private val frames: File,
                                             private val pid: Int) {
    private var session: PerformanceHintManager.Session? = null
    private var threads = IntArray(0)
    private var target = 0L
    private var seen = 0
    private var sinceJoin = 0
    private var refused = 0
    private var askAt = 0L

    private fun run() {
        val task = File("/proc/$pid/task")
        var stamp: ByteBuffer? = null
        try {
            while (task.exists() && refused < ASKS) {
                Thread.sleep(pollMs(target))
                val map = stamp ?: open() ?: continue
                stamp = map
                report(map, task)
            }
        } finally {
            session?.close()
        }
    }

    private fun report(map: ByteBuffer, task: File) {
        val worked = map.getInt(WORKED)
        val wanted = map.getLong(TARGET)
        if (wanted <= 0) return
        val session = session ?: start(task, wanted, worked) ?: return
        if (wanted != target) {
            session.updateTargetWorkDuration(wanted)
            target = wanted
        }
        val fresh = (worked - seen).coerceIn(0, KEPT)
        for (i in worked - fresh until worked) {
            session.reportActualWorkDuration(map.getLong(WORK + 8 * (i and KEPT - 1)))
        }
        seen = worked
        sinceJoin += fresh
        if (sinceJoin >= JOIN_EVERY && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            sinceJoin = 0
            val now = threadsOf(task, pid)
            if (!now.contentEquals(threads) && runCatching { session.setThreads(now) }.isSuccess) threads = now
        }
    }

    /**
     * Factorio starts and ends threads as it loads, and Android refuses a list with one that has ended. A phone that
     * takes only the app's own threads would refuse every list, on every poll for the whole game: the asks spread out,
     * and stop.
     */
    private fun start(task: File, wanted: Long, worked: Int): PerformanceHintManager.Session? {
        if (System.nanoTime() < askAt) return null
        val tids = threadsOf(task, pid)
        val asked = runCatching { manager.createHintSession(tids, wanted) }
        val made = asked.getOrNull()
        if (made == null) {
            refused++
            askAt = System.nanoTime() + againMs(refused) * 1_000_000
            if (refused == ASKS) {
                ScreenLog.add("performance hints: off, Android refused the game's threads $ASKS times" +
                              (asked.exceptionOrNull()?.let { ", $it" } ?: ""))
            }
            return null
        }
        session = made
        threads = tids
        target = wanted
        seen = worked
        ScreenLog.add("performance hints: on, ${tids.size} threads, a frame every ${wanted / 1000} us")
        return made
    }

    private fun open(): ByteBuffer? = runCatching {
        if (frames.length() < SIZE) return null
        RandomAccessFile(frames, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, SIZE) }
            .order(ByteOrder.LITTLE_ENDIAN)
    }.getOrNull()

    companion object {
        /** SDL_pocketfoundry.c's struct FrameStamp. */
        internal const val TARGET = 32
        internal const val WORKED = 40
        internal const val WORK = 48
        internal const val KEPT = 32
        private const val SIZE = WORK + 8L * KEPT
        private const val JOIN_EVERY = 300
        internal const val ASKS = 8
        internal const val MOST_THREADS = 16

        fun start(context: Context, frames: File, pid: Int) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
            val manager = context.getSystemService(PerformanceHintManager::class.java) ?: return
            if (manager.preferredUpdateRateNanos < 0) return
            val hints = GameHints(manager, frames, pid)
            thread(isDaemon = true, name = "game hints") {
                runCatching { hints.run() }.onFailure { ScreenLog.add("performance hints stopped: $it") }
            }
        }

        /** After the [refused]th refusal: 0.25 s, doubling, half a minute in all. */
        internal fun againMs(refused: Int) = (250L shl (refused - 1).coerceIn(0, 7)).coerceAtMost(30_000)

        /** Until the game's first frame, a load that can take a minute. */
        internal fun pollMs(targetNs: Long) = if (targetNs <= 0) 250L else (targetNs / 1_000_000).coerceIn(4, 50)

        private fun threadsOf(task: File, pid: Int) =
            busiest(task.list().orEmpty().mapNotNull { it.toIntOrNull() }, pid, MOST_THREADS) { ticks(File(task, "$it/stat")) }

        internal fun busiest(tids: List<Int>, main: Int, most: Int, ticks: (Int) -> Long): IntArray {
            if (tids.size <= most) return tids.sorted().toIntArray()
            val others = tids.filter { it != main }.map { it to ticks(it) }.sortedByDescending { it.second }.map { it.first }
            val kept = if (main in tids) listOf(main) + others.take(most - 1) else others.take(most)
            return kept.sorted().toIntArray()
        }

        private fun ticks(stat: File) = runCatching {
            val text = stat.readText()
            val fields = text.substring(text.lastIndexOf(')') + 2).split(' ')
            fields[11].toLong() + fields[12].toLong()
        }.getOrDefault(0L)
    }
}
