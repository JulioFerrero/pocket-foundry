package app.pocketfoundry.core.system

import java.io.IOException
import java.io.InputStream

/**
 * A download read as it arrives, picked up again from the byte it broke off at: a phone's Wi-Fi drops for a moment,
 * and the game is over a GB. Each failure in a row waits twice as long before the next try, as Wube asks of programs
 * that use its site.
 */
class ResumingInputStream(private val open: (from: Long) -> Pair<InputStream, Long>, private val tries: Int = 5,
                          private val cancel: Cancel = Cancel(), private val wait: (Long) -> Unit = cancel::sleep) :
    InputStream() {
    @Volatile private var input: InputStream? = null
    private var position = 0L

    var size = -1L
        private set

    open class Failed(message: String, cause: Throwable? = null) : IOException(message, cause)

    class NotResumable(message: String) : Failed(message)

    class Stopped(cause: IOException) :
        Failed("The download stopped: check the connection and try again (${cause.message})", cause)

    fun start() = apply { attempt { input ?: connect() } }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int = attempt {
        cancel.check()
        val read = (input ?: connect()).read(b, off, len)
        if (read < 0 && position < size) throw IOException("The download stopped at $position of $size bytes")
        if (read > 0) position += read
        read
    }

    override fun close() {
        input?.close()
        input = null
    }

    private fun <T> attempt(step: () -> T): T {
        var failures = 0
        while (true) {
            try {
                return step()
            } catch (e: IOException) {
                runCatching { input?.close() }
                input = null
                if (cancel.asked) throw Cancel.Cancelled()
                val final = e is NotResumable || (e is Http.Status && !e.worthRetrying)
                if (final || ++failures >= tries) throw if (e is NotResumable) e else Stopped(e)
                wait(2000L shl (failures - 1))
            }
        }
    }

    private fun connect(): InputStream {
        val (stream, total) = open(position)
        if (size >= 0 && total != size) {
            stream.close()
            throw NotResumable("The file changed during the download: download it again")
        }
        size = total
        input = stream
        cancel.onAsk { input?.close() }
        cancel.check()
        return stream
    }
}
