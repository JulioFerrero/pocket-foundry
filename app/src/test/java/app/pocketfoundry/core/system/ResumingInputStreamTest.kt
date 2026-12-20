package app.pocketfoundry.core.system

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class ResumingInputStreamTest {
    private val file = ByteArray(100_000) { (it * 31 + 7).toByte() }
    private val starts = ArrayList<Long>()
    private val waits = ArrayList<Long>()

    private fun server(breaks: Int, size: Long = file.size.toLong()): (Long) -> Pair<InputStream, Long> = { from ->
        starts += from
        val rest = ByteArrayInputStream(file, from.toInt(), file.size - from.toInt())
        val stream = if (starts.size > breaks) rest else object : InputStream() {
            var left = 1000
            override fun read() = if (left-- > 0) rest.read() else throw IOException("Connection reset")
        }
        stream to size
    }

    private fun stream(open: (Long) -> Pair<InputStream, Long>) = ResumingInputStream(open, wait = { waits += it })

    @Test fun `a dropped connection picks up where it broke off`() {
        val read = stream(server(breaks = 2)).start().readBytes()
        assertArrayEquals(file, read)
        assertEquals(listOf(0L, 1000L, 2000L), starts)
        assertEquals(listOf(2000L, 2000L), waits)
    }

    @Test fun `failures in a row wait twice as long each, then give up`() {
        val input = stream { from -> if (from == 0L) server(breaks = 1)(from) else throw IOException("Unreachable") }.start()
        assertThrows(ResumingInputStream.Stopped::class.java) { input.readBytes() }
        assertEquals(listOf(2000L, 4000L, 8000L, 16000L), waits)
    }

    @Test fun `a refused request isn't tried again`() {
        val input = stream { throw Http.Status("dl.factorio.com", 404) }
        assertThrows(ResumingInputStream.Stopped::class.java) { input.start() }
        assertEquals(emptyList<Long>(), waits)
    }

    @Test fun `a server that's down is tried again`() {
        var tries = 0
        val input = stream { from -> if (++tries < 3) throw Http.Status("dl.factorio.com", 503) else server(0)(from) }
        assertArrayEquals(file, input.start().readBytes())
        assertEquals(3, tries)
    }

    @Test fun `a file that changed size stops the download`() {
        var connections = 0
        val input = stream { from -> server(breaks = 1, size = if (++connections == 1) 100_000 else 99_999)(from) }.start()
        assertThrows(ResumingInputStream.NotResumable::class.java) { input.readBytes() }
    }

    @Test fun `a cancel cuts a read that waits on the network`() {
        val cancel = Cancel()
        val input = ResumingInputStream({ stalled() to file.size.toLong() }, cancel = cancel).start()
        thread { Thread.sleep(50); cancel.ask() }
        assertThrows(Cancel.Cancelled::class.java) { input.readBytes() }
    }

    @Test(timeout = 10_000) fun `a cancel as the connection opens isn't missed`() {
        val cancel = Cancel()
        val input = ResumingInputStream({ cancel.ask(); stalled() to file.size.toLong() }, cancel = cancel)
        assertThrows(Cancel.Cancelled::class.java) { input.start().readBytes() }
    }

    @Test fun `a cancel ends the wait between tries`() {
        val cancel = Cancel()
        val input = ResumingInputStream({ throw IOException("Unreachable") }, cancel = cancel)
        thread { Thread.sleep(50); cancel.ask() }
        val started = System.nanoTime()
        assertThrows(Cancel.Cancelled::class.java) { input.start() }
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1000)
    }

    private fun stalled() = object : InputStream() {
        val closed = CountDownLatch(1)
        override fun read(): Int {
            closed.await()
            throw IOException("Socket closed")
        }
        override fun close() = closed.countDown()
    }

    @Test fun `an early end counts as a break`() {
        var connections = 0
        val input = stream { from ->
            val end = if (++connections == 1) 500 else file.size
            ByteArrayInputStream(file, from.toInt(), end - from.toInt()) to file.size.toLong()
        }
        assertArrayEquals(file, input.start().readBytes())
        assertEquals(2, connections)
    }
}

class HttpRangeTest {
    private val file = ByteArray(5000) { it.toByte() }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/file") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
            val from = range ?: 0
            if (range != null) exchange.responseHeaders.add("Content-Range", "bytes $from-${file.size - 1}/${file.size}")
            exchange.sendResponseHeaders(if (range != null) 206 else 200, (file.size - from).toLong())
            exchange.responseBody.use { it.write(file, from, file.size - from) }
        }
        createContext("/get-download") { exchange ->
            exchange.responseHeaders.add("Location", "/file?secure=x")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"

    @After fun stop() = server.stop(0)

    @Test fun `the whole file, then its rest from a byte on`() {
        val (whole, size) = Http.stream("$base/file", 0)
        assertEquals(5000L, size)
        assertArrayEquals(file, whole.use { it.readBytes() })
        val (rest, total) = Http.stream("$base/file", 1234)
        assertEquals(5000L, total)
        assertArrayEquals(file.copyOfRange(1234, 5000), rest.use { it.readBytes() })
    }

    @Test fun `a redirect is read, not followed`() {
        assertEquals("$base/file?secure=x", Http.redirect("$base/get-download"))
    }
}
