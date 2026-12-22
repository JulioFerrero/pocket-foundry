package app.pocketfoundry.core.system

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

interface ZstdCodec {
    fun decompress(input: InputStream): InputStream
    fun compress(output: OutputStream, pledgedSize: Long? = null): OutputStream
}

object NativeZstd {
    init {
        System.loadLibrary("pocketfoundry")
    }

    @JvmStatic external fun openDecompress(): Long
    @JvmStatic external fun decompress(handle: Long, input: ByteArray, inOff: Int, inLen: Int,
                                       out: ByteArray, outOff: Int, outLen: Int): Long
    @JvmStatic external fun closeDecompress(handle: Long)

    @JvmStatic external fun openCompress(level: Int, pledgedSize: Long): Long
    @JvmStatic external fun compress(handle: Long, input: ByteArray, inOff: Int, inLen: Int,
                                     out: ByteArray, outOff: Int, outLen: Int, endStream: Boolean): Long
    @JvmStatic external fun closeCompress(handle: Long)
}

object NativeZstdCodec : ZstdCodec {
    override fun decompress(input: InputStream): InputStream = NativeZstdInputStream(input)
    override fun compress(output: OutputStream, pledgedSize: Long?): OutputStream =
        NativeZstdOutputStream(output, pledgedSize = pledgedSize)
}

private const val ZSTD_BUFFER = 1 shl 16
private const val END_BIT = 62

private fun consumed(r: Long) = ((r ushr 32) and 0x3FFFFFFF).toInt()
private fun produced(r: Long) = (r and 0xFFFFFFFFL).toInt()
private fun atEnd(r: Long) = (r ushr END_BIT) and 1L == 1L

class NativeZstdInputStream(private val input: InputStream) : InputStream() {
    private var handle = NativeZstd.openDecompress().also {
        if (it == 0L) throw IOException("Couldn't start the zstd decoder")
    }
    private val buffer = ByteArray(ZSTD_BUFFER)
    private var pos = 0
    private var filled = 0
    private var inputEnded = false
    private var sawBytes = false
    private var atFrameEnd = false
    private val single = ByteArray(1)

    override fun read(): Int = if (read(single, 0, 1) == 1) single[0].toInt() and 0xFF else -1

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (true) {
            if (pos == filled && !inputEnded) {
                val n = input.read(buffer)
                if (n < 0) inputEnded = true
                else if (n > 0) sawBytes = true
                pos = 0
                filled = maxOf(n, 0)
            }
            if (inputEnded && pos == filled && !sawBytes) throw IOException("The .zstd file is empty")
            if (inputEnded && pos == filled && atFrameEnd) return -1
            val r = NativeZstd.decompress(handle, buffer, pos, filled - pos, b, off, len)
            if (r < 0) throw IOException("The .zstd data is damaged (libzstd error ${-r - 1})")
            val read = consumed(r)
            pos += read
            atFrameEnd = atEnd(r)
            val n = produced(r)
            if (n > 0) return n
            if (inputEnded && pos == filled && read == 0 && !atFrameEnd) {
                throw IOException("The .zstd file is cut short")
            }
        }
    }

    override fun close() {
        if (handle != 0L) {
            NativeZstd.closeDecompress(handle)
            handle = 0L
        }
        input.close()
    }
}

class NativeZstdOutputStream(
    private val output: OutputStream,
    level: Int = DEFAULT_LEVEL,
    pledgedSize: Long? = null,
) : OutputStream() {
    private var handle = NativeZstd.openCompress(level, pledgedSize ?: -1L).also {
        if (it == 0L) throw IOException("Couldn't start the zstd encoder")
    }
    private val buffer = ByteArray(ZSTD_BUFFER)
    private val single = ByteArray(1)
    private var closed = false

    override fun write(b: Int) {
        single[0] = b.toByte()
        write(single, 0, 1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (closed) throw IOException("The zstd stream is closed")
        var pos = off
        var left = len
        while (left > 0) {
            val r = NativeZstd.compress(handle, b, pos, left, buffer, 0, buffer.size, endStream = false)
            if (r < 0) throw IOException("Couldn't pack .zstd data (libzstd error ${-r - 1})")
            val read = consumed(r)
            val written = produced(r)
            if (written > 0) output.write(buffer, 0, written)
            pos += read
            left -= read
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            var ended = false
            while (!ended) {
                val r = NativeZstd.compress(handle, EMPTY, 0, 0, buffer, 0, buffer.size, endStream = true)
                if (r < 0) throw IOException("Couldn't finish .zstd data (libzstd error ${-r - 1})")
                val written = produced(r)
                if (written > 0) output.write(buffer, 0, written)
                ended = atEnd(r)
            }
            output.flush()
        } finally {
            NativeZstd.closeCompress(handle)
            handle = 0L
            output.close()
        }
    }

    private companion object {
        const val DEFAULT_LEVEL = 3
        val EMPTY = ByteArray(0)
    }
}
