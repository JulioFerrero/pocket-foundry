package app.pocketfoundry.core.game

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class TombstoneTest {
    private class Proto {
        private val out = ByteArrayOutputStream()
        private fun varint(value: Long) {
            var v = value
            while (v and 0x7fL.inv() != 0L) { out.write(((v and 0x7f) or 0x80).toInt()); v = v ushr 7 }
            out.write(v.toInt())
        }
        fun number(field: Int, value: Long) = apply { varint((field shl 3).toLong()); varint(value) }
        fun bytes(field: Int, value: ByteArray) = apply {
            varint(((field shl 3) or 2).toLong()); varint(value.size.toLong()); out.write(value)
        }
        fun text(field: Int, value: String) = bytes(field, value.toByteArray())
        fun message(field: Int, value: Proto) = bytes(field, value.build())
        fun fixed64(field: Int, value: Long) = apply {
            varint(((field shl 3) or 1).toLong()); for (i in 0 until 8) out.write((value ushr (8 * i)).toInt() and 0xff)
        }
        fun build(): ByteArray = out.toByteArray()
    }

    private fun frame(pc: Long, file: String, function: String = "", offset: Long = 0) =
        Proto().number(1, pc).number(2, pc + 0x7000_0000_0000).text(4, function).number(5, offset).text(6, file)

    private fun thread(id: Int, name: String, vararg frames: Proto) =
        Proto().number(1, id.toLong()).text(2, name).apply { frames.forEach { message(4, it) } }

    // A POCO X7 Pro's app aborted in the background after a multiplayer game, with nothing in the logs to say where.
    private val aborted = Proto()
        .text(2, "POCO/fingerprint").number(5, 1234).number(6, 1301)
        .message(10, Proto().number(1, 6).text(2, "SIGABRT").number(3, -1).text(4, "SI_TKILL"))
        .text(14, "Failed to destroy the surface")
        .message(16, Proto().number(1, 1234).message(2, thread(1234, "main", frame(0x1000, "/apex/libc.so", "poll", 8))))
        .message(16, Proto().number(1, 1301).message(2, thread(1301, "lorie",
            frame(0x5f2a4, "/apex/com.android.runtime/lib64/bionic/libc.so", "abort", 164),
            frame(0x12340, "/data/app/~~x/lib/arm64/libXlorie.so"),
            frame(0x2210, "/data/app/~~x/lib/arm64/libXlorie.so", "lorieRender", 52))))
        .fixed64(30, 42)
        .build()

    @Test fun `a native crash gives its signal, abort message and the crashing thread's frames`() {
        assertEquals(listOf(
            "signal 6 (SIGABRT), SI_TKILL",
            "abort message: Failed to destroy the surface",
            "thread lorie (1301)",
            "#00 pc 000000000005f2a4  /apex/com.android.runtime/lib64/bionic/libc.so (abort+164)",
            "#01 pc 0000000000012340  /data/app/~~x/lib/arm64/libXlorie.so",
            "#02 pc 0000000000002210  /data/app/~~x/lib/arm64/libXlorie.so (lorieRender+52)"),
            Tombstone.crash(aborted, frames = 40))
    }

    @Test fun `the frames stop at the limit`() {
        assertEquals(4, Tombstone.crash(aborted, frames = 1).size)
    }

    @Test fun `a cut or garbled tombstone gives nothing rather than half a story`() {
        assertEquals(emptyList<String>(), Tombstone.crash(aborted.copyOf(aborted.size - 3), frames = 40))
        assertEquals(emptyList<String>(), Tombstone.crash(byteArrayOf(0x0b, 0x01), frames = 40))
        assertEquals(emptyList<String>(), Tombstone.crash(ByteArray(0), frames = 40))
    }
}
