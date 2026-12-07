package app.pocketfoundry.core.game

/**
 * Android gives a native crash's tombstone as protobuf, and the app has no protobuf library; the field numbers are
 * those of AOSP's debuggerd/proto/tombstone.proto.
 */
internal object Tombstone {
    private const val TID = 6
    private const val SIGNAL = 10
    private const val ABORT_MESSAGE = 14
    private const val THREADS = 16
    private const val MAP_KEY = 1
    private const val MAP_VALUE = 2
    private const val SIGNAL_NUMBER = 1
    private const val SIGNAL_NAME = 2
    private const val SIGNAL_CODE_NAME = 4
    private const val THREAD_NAME = 2
    private const val BACKTRACE = 4
    private const val REL_PC = 1
    private const val FUNCTION_NAME = 4
    private const val FUNCTION_OFFSET = 5
    private const val FILE_NAME = 6

    private const val VARINT = 0
    private const val FIXED64 = 1
    private const val BYTES = 2
    private const val FIXED32 = 5

    fun crash(bytes: ByteArray, frames: Int): List<String> {
        val tombstone = Message.of(bytes) ?: return emptyList()
        val tid = tombstone.number(TID)
        val thread = tombstone.messages(THREADS).firstOrNull { it.number(MAP_KEY) == tid }?.message(MAP_VALUE)
        val signal = tombstone.message(SIGNAL)?.let { s ->
            listOfNotNull("signal ${s.number(SIGNAL_NUMBER)} (${s.text(SIGNAL_NAME)})", s.text(SIGNAL_CODE_NAME))
                .joinToString(", ")
        }
        val abort = tombstone.text(ABORT_MESSAGE)?.takeIf { it.isNotBlank() }?.let { "abort message: $it" }
        val head = listOfNotNull(signal, abort, thread?.let { "thread ${it.text(THREAD_NAME)} ($tid)" })
        val backtrace = thread?.messages(BACKTRACE).orEmpty().take(frames).mapIndexed { n, frame ->
            val function = frame.text(FUNCTION_NAME)?.takeIf { it.isNotEmpty() }
                ?.let { " ($it+${frame.number(FUNCTION_OFFSET)})" } ?: ""
            "#%02d pc %016x  %s%s".format(n, frame.number(REL_PC), frame.text(FILE_NAME) ?: "?", function)
        }
        return head + backtrace
    }

    private class Message(private val fields: List<Pair<Int, Any>>) {
        fun number(field: Int) = fields.lastOrNull { it.first == field }?.second as? Long ?: 0L
        fun text(field: Int) = (fields.lastOrNull { it.first == field }?.second as? ByteArray)?.decodeToString()
        fun message(field: Int) = messages(field).lastOrNull()
        fun messages(field: Int) =
            fields.filter { it.first == field }.mapNotNull { (it.second as? ByteArray)?.let(::of) }

        companion object {
            fun of(bytes: ByteArray): Message? {
                val fields = mutableListOf<Pair<Int, Any>>()
                var at = 0
                fun varint(): Long? {
                    var value = 0L
                    for (shift in 0 until 64 step 7) {
                        if (at >= bytes.size) return null
                        val b = bytes[at++].toInt()
                        value = value or ((b and 0x7f).toLong() shl shift)
                        if (b and 0x80 == 0) return value
                    }
                    return null
                }
                fun fixed(size: Int): Long? {
                    if (at + size > bytes.size) return null
                    var value = 0L
                    for (i in 0 until size) value = value or ((bytes[at + i].toLong() and 0xff) shl (8 * i))
                    at += size
                    return value
                }
                while (at < bytes.size) {
                    val key = varint() ?: return null
                    val field = (key ushr 3).toInt()
                    val value: Any = when ((key and 7).toInt()) {
                        VARINT -> varint()
                        FIXED64 -> fixed(8)
                        FIXED32 -> fixed(4)
                        BYTES -> varint()?.takeIf { it in 0..(bytes.size - at).toLong() }?.toInt()
                            ?.let { size -> bytes.copyOfRange(at, at + size).also { at += size } }
                        else -> null
                    } ?: return null
                    fields += field to value
                }
                return Message(fields)
            }
        }
    }
}
