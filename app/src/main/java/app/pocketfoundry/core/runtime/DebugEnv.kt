package app.pocketfoundry.core.runtime

import android.content.Context
import android.util.Log
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.isDebuggable
import java.io.File

object DebugEnv {
    fun read(context: Context, process: String): Map<String, String> =
        read(Paths(context).debugEnv, context.isDebuggable, process)
            .also { if (it.isNotEmpty()) Log.i(TAG, "debug.env for $process: $it") }

    internal fun read(file: File, debuggable: Boolean, process: String): Map<String, String> =
        if (!debuggable || !file.exists()) emptyMap() else parse(file.readLines(), process)

    internal fun parse(lines: List<String>, process: String): Map<String, String> {
        val line = Regex("${Regex.escape(process)}\\.([^=]*)=(.*)")
        return lines.mapNotNull { line.matchEntire(it.trim())?.destructured }.associate { (key, value) -> key to value }
    }
}
