package app.pocketfoundry.core.logs

import android.content.Context
import app.pocketfoundry.core.system.Settings

object DetailedLogs {
    internal const val SWITCH = "POCKETFOUNDRY_DETAILED_LOGS"

    fun on(context: Context) = Settings(context).detailedLogs

    fun environment(context: Context) =
        if (on(context)) mapOf(SWITCH to "1", "MESA_DEBUG" to "1") else emptyMap()
}
