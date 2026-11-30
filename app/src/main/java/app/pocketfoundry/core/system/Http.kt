package app.pocketfoundry.core.system

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object Http {
    private const val TIMEOUT_MS = 15_000

    fun get(url: String, accept: String? = null, timeoutMs: Int = TIMEOUT_MS): ByteArray {
        val headers = if (accept != null) mapOf("Accept" to accept) else emptyMap()
        return connect(url, timeoutMs, headers) { connection -> connection.inputStream.use { it.readBytes() } }
    }

    fun download(url: String, file: File, onPercent: (Int) -> Unit) = connect(url) { connection ->
        ProgressInputStream(connection.inputStream, connection.contentLengthLong, onPercent).use { input ->
            file.outputStream().use { input.copyTo(it, 1 shl 16) }
        }
    }

    fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String> = emptyMap(),
             timeoutMs: Int = TIMEOUT_MS) {
        connect(url, timeoutMs, headers + ("Content-Type" to contentType), body) {}
    }

    private fun <T> connect(url: String, timeoutMs: Int = TIMEOUT_MS, headers: Map<String, String> = emptyMap(),
                            body: ByteArray? = null, read: (HttpURLConnection) -> T): T {
        val address = URL(url)
        val connection = (address.openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs * 2
            setRequestProperty("User-Agent", "PocketFoundry")
            for ((name, value) in headers) setRequestProperty(name, value)
            if (body != null) {
                requestMethod = "POST"
                doOutput = true
                setFixedLengthStreamingMode(body.size)
            }
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("${address.host} answered $code")
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }
}
