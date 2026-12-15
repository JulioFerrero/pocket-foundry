package app.pocketfoundry.core.system

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Asked for on the screen, seen by the thread that reads. */
class Cancel {
    private val latch = CountDownLatch(1)
    @Volatile private var cut: (() -> Unit)? = null

    val asked get() = latch.count == 0L

    // A read waiting on the network sees no flag: closing its connection is what ends it.
    fun ask() {
        latch.countDown()
        cut?.let { runCatching(it) }
    }

    fun onAsk(cut: () -> Unit) {
        this.cut = cut
        if (asked) runCatching(cut)
    }

    fun check() {
        if (asked) throw Cancelled()
    }

    fun sleep(ms: Long) {
        if (latch.await(ms, TimeUnit.MILLISECONDS)) throw Cancelled()
    }

    class Cancelled : IOException("Cancelled")
}

fun InputStream.cancelledBy(cancel: Cancel): InputStream = object : FilterInputStream(this) {
    override fun read(): Int {
        cancel.check()
        return super.read()
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        cancel.check()
        return super.read(b, off, len)
    }
}
