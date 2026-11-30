package app.pocketfoundry.core.game

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import app.pocketfoundry.core.drivers.Route
import app.pocketfoundry.core.runtime.Runtime
import app.pocketfoundry.core.system.Paths

object PerformanceHints {
    internal const val SWITCH = "POCKETFOUNDRY_HINTS"

    fun environment(context: Context, paths: Paths): Map<String, String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return emptyMap()
        val manager = context.getSystemService(PerformanceHintManager::class.java) ?: return emptyMap()
        if (manager.preferredUpdateRateNanos < 0) return emptyMap()
        return Route.hybris(paths, Runtime.vndk) + (SWITCH to Route.hybrisCommon(paths).path)
    }
}
