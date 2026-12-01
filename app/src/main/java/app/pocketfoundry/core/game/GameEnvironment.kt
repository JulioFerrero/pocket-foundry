package app.pocketfoundry.core.game

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Route
import app.pocketfoundry.core.runtime.Runtime
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings

internal object GameEnvironment {
    internal const val HINTS = "POCKETFOUNDRY_HINTS"
    internal const val DETAILED_LOGS = "POCKETFOUNDRY_DETAILED_LOGS"
    internal const val LOW_GL = "POCKETFOUNDRY_LOW_GL"
    internal const val LOW_EGL = "POCKETFOUNDRY_LOW_EGL"
    private const val SDL_GL = "SDL_OPENGL_LIBRARY"
    private const val SDL_EGL = "SDL_EGL_LIBRARY"

    /**
     * glibc keeps the blocks the game frees for later. Giving back those of 1 MB and more, loading the sprites peaked
     * 18% lower on a vivo X200 Ultra (1.69 GB -> 1.39), and the game held 23% less once loaded.
     */
    private val MEMORY = mapOf("GLIBC_TUNABLES" to
                                   "glibc.malloc.mmap_threshold=1048576:glibc.malloc.trim_threshold=1048576")

    fun of(context: Context, paths: Paths, driver: String): Map<String, String> =
        Drivers.environment(context, driver) + performanceHints(context, paths) + MEMORY + detailedLogs(context) +
            Drivers.overrides(context, driver)

    fun detailedLogs(context: Context) =
        if (Settings(context).detailedLogs) mapOf(DETAILED_LOGS to "1", "MESA_DEBUG" to "1") else emptyMap()

    /** Low sprites' layer stands in front of the OpenGL and EGL SDL would load, and loads them itself. */
    fun lowSprites(environment: Map<String, String>, layer: String): Map<String, String> = environment + mapOf(
        LOW_GL to (environment[SDL_GL] ?: "libGL.so.1"),
        LOW_EGL to (environment[SDL_EGL] ?: "libEGL.so.1"),
        SDL_GL to layer,
        SDL_EGL to layer)

    private fun performanceHints(context: Context, paths: Paths): Map<String, String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return emptyMap()
        val manager = context.getSystemService(PerformanceHintManager::class.java) ?: return emptyMap()
        if (manager.preferredUpdateRateNanos < 0) return emptyMap()
        return Route.hybris(paths, Runtime.vndk) + (HINTS to Route.hybrisCommon(paths).path)
    }
}
