package app.pocketfoundry.core.system

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

object Http {
    private const val TIMEOUT_MS = 15_000

    class Status(val host: String, val code: Int) : IOException("$host answered $code") {
        val worthRetrying get() = code >= 500 || code == 429
    }

    fun get(url: String, timeoutMs: Int = TIMEOUT_MS): ByteArray =
        connect(url, timeoutMs) { connection -> connection.inputStream.use { it.readBytes() } }

    fun download(url: String, file: File, onPercent: (Int) -> Unit) = connect(url) { connection ->
        ProgressInputStream(connection.inputStream, connection.contentLengthLong, onPercent).use { input ->
            file.outputStream().use { input.copyTo(it, 1 shl 16) }
        }
    }

    fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String> = emptyMap(),
             timeoutMs: Int = TIMEOUT_MS) {
        connect(url, timeoutMs, headers + ("Content-Type" to contentType), body) {}
    }

    /** [write] puts exactly [length] bytes in the body. */
    fun send(url: String, method: String, headers: Map<String, String>, length: Long, cancel: Cancel? = null,
             write: (OutputStream) -> Unit) {
        val connection = open(url, TIMEOUT_MS, headers).apply {
            requestMethod = method
            doOutput = true
            setFixedLengthStreamingMode(length)
        }
        cancel?.onAsk { connection.disconnect() }
        try {
            cancel?.check()
            connection.outputStream.use(write)
            val code = connection.responseCode
            if (code !in 200..299) throw Status(URL(url).host, code)
        } finally {
            connection.disconnect()
        }
    }

    /** Where [url] sends the request on to, or null if it answers itself. */
    fun redirect(url: String, headers: Map<String, String> = emptyMap(), cancel: Cancel? = null): String? {
        val connection = open(url, TIMEOUT_MS, headers).apply { instanceFollowRedirects = false }
        cancel?.onAsk { connection.disconnect() }
        try {
            cancel?.check()
            val code = connection.responseCode
            if (code in 300..399) return connection.getHeaderField("Location")?.let { URL(URL(url), it).toString() }
            if (code !in 200..299) throw Status(URL(url).host, code)
            return null
        } finally {
            connection.disconnect()
        }
    }

    /** [url]'s body from byte [from] on, and the whole file's size. */
    fun stream(url: String, from: Long, headers: Map<String, String> = emptyMap(),
               cancel: Cancel? = null): Pair<InputStream, Long> {
        val connection = open(url, TIMEOUT_MS, headers + if (from > 0) mapOf("Range" to "bytes=$from-") else emptyMap())
        cancel?.onAsk { connection.disconnect() }
        try {
            cancel?.check()
            val code = connection.responseCode
            if (code != if (from > 0) 206 else 200) throw Status(URL(url).host, code)
            val size = if (from == 0L) connection.contentLengthLong else {
                val range = RANGE.matchEntire(connection.getHeaderField("Content-Range").orEmpty())
                if (range?.groupValues?.get(1)?.toLong() != from) throw IOException("${URL(url).host} sent another part")
                range.groupValues[2].toLong()
            }
            // A close would read on to keep the connection for another request. Android's disconnect closes the socket,
            // which also ends a read waiting on another thread; the JDK's waits for that read.
            return object : FilterInputStream(connection.inputStream) {
                override fun close() = connection.disconnect()
            } to size
        } catch (e: IOException) {
            connection.disconnect()
            throw e
        }
    }

    private val RANGE = Regex("bytes (\\d+)-\\d+/(\\d+)")

    private fun open(url: String, timeoutMs: Int, headers: Map<String, String>) =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs * 2
            setRequestProperty("User-Agent", "PocketFoundry")
            for ((name, value) in headers) setRequestProperty(name, value)
        }

    private fun <T> connect(url: String, timeoutMs: Int = TIMEOUT_MS, headers: Map<String, String> = emptyMap(),
                            body: ByteArray? = null, read: (HttpURLConnection) -> T): T {
        val connection = open(url, timeoutMs, headers).apply {
            if (body != null) {
                requestMethod = "POST"
                doOutput = true
                setFixedLengthStreamingMode(body.size)
            }
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            if (code !in 200..299) throw Status(URL(url).host, code)
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }
}
