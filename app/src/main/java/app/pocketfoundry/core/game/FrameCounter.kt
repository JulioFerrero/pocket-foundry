package app.pocketfoundry.core.game

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

class FrameCounter(private val file: File) {
    private var map: ByteBuffer? = null
    private var full = false

    class Sample(val frames: Long, val swappedNs: Long, val phoneBoosts: Boolean = false, val longestFrameUs: Long = 0)

    fun sample(): Sample? {
        val map = map ?: open() ?: return null
        repeat(TRIES) {
            val before = map.getInt(SEQUENCE)
            if (before and 1 != 0) return@repeat
            val frames = map.getInt(FRAMES).toLong() and 0xFFFF_FFFFL
            val swapped = map.getLong(SWAPPED)
            val boosts = map.getInt(PHONE_BOOSTS) == 1
            val longest = if (full) map.getInt(LONGEST_FRAME).toLong() and 0xFFFF_FFFFL else 0L
            if (map.getInt(SEQUENCE) == before) return Sample(frames, swapped, boosts, longest)
        }
        return null
    }

    private fun open(): ByteBuffer? = runCatching {
        val length = file.length()
        if (length < SIZE_2) return null
        val buffer = RandomAccessFile(file, "r").use {
            it.channel.map(FileChannel.MapMode.READ_ONLY, 0, if (length >= SIZE) SIZE else SIZE_2)
        }.order(ByteOrder.LITTLE_ENDIAN)
        val magic = String(CharArray(MAGIC.length) { buffer.get(it).toInt().toChar() })
        full = magic == MAGIC && buffer.capacity() >= SIZE
        buffer.takeIf { full || magic == MAGIC_2 }
    }.getOrNull()?.also { map = it }

    companion object {
        const val MAGIC = "PFF3"
        /** A runtime older than the app writes no longest frame. */
        const val MAGIC_2 = "PFF2"
        private const val FRAMES = 4
        private const val SWAPPED = 8
        private const val SEQUENCE = 16
        private const val PHONE_BOOSTS = 20
        private const val LONGEST_FRAME = 24
        private const val SIZE_2 = 24L
        private const val SIZE = 32L
        private const val TRIES = 4
    }
}

/** A tick can run late. A count lower than the last one is a new game. */
class FrameRate {
    private val samples = ArrayDeque<FrameCounter.Sample>()
    private val history = ArrayDeque<Float>()

    var current = 0f
        private set

    /** SDL stamps frames with System.nanoTime's clock. */
    fun add(sample: FrameCounter.Sample?, nowNs: Long) {
        if (sample == null) return
        if (samples.isNotEmpty() && sample.frames < samples.last().frames) samples.clear()
        samples.addLast(sample)
        while (samples.size > WINDOW_TICKS + 1) samples.removeFirst()
        val first = samples.first()
        val frames = sample.frames - first.frames
        val span = sample.swappedNs - first.swappedNs
        current = when {
            nowNs - sample.swappedNs > WINDOW_NS -> 0f
            frames <= 0 || span <= 0 -> current.takeIf { samples.size <= 1 } ?: 0f
            else -> (frames * 1e9 / span).toFloat()
        }
        if (samples.size > 1) {
            history.addLast(current)
            while (history.size > SAMPLES) history.removeFirst()
        }
    }

    fun history(): FloatArray = history.toFloatArray()

    companion object {
        const val TICK_MS = 250L
        const val SAMPLES = (10_000 / TICK_MS).toInt()
        private const val WINDOW_TICKS = (1000 / TICK_MS).toInt()
        private const val WINDOW_NS = 1_000_000_000L
    }
}
