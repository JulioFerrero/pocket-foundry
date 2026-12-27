package app.pocketfoundry.core.game

import android.content.Context
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Route
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings

internal object GameEnvironment {
    internal const val DETAILED_LOGS = "POCKETFOUNDRY_DETAILED_LOGS"
    internal const val LOW_GL = "POCKETFOUNDRY_LOW_GL"
    internal const val LOW_EGL = "POCKETFOUNDRY_LOW_EGL"
    internal const val LOW_HALF = "POCKETFOUNDRY_LOW_HALF"
    internal const val GPU_MEMORY = "POCKETFOUNDRY_GPU_MEMORY"
    internal const val LOW_ASTC = "POCKETFOUNDRY_LOW_ASTC"
    internal const val LOW_ASTC_PINS = "POCKETFOUNDRY_LOW_ASTC_PINS"
    private const val LD_PRELOAD = "LD_PRELOAD"
    private const val SDL_GL = "SDL_OPENGL_LIBRARY"
    private const val SDL_EGL = "SDL_EGL_LIBRARY"
    private val LD_PRELOAD_SEPARATORS = Regex("[:\\s]+")

    /**
     * glibc keeps the blocks the game frees for later. Giving back those of 1 MB and more, loading the sprites peaked
     * 18% lower on a vivo X200 Ultra (1.69 GB -> 1.39), and the game held 23% less once loaded.
     */
    private val MEMORY = mapOf("GLIBC_TUNABLES" to
                                   "glibc.malloc.mmap_threshold=1048576:glibc.malloc.trim_threshold=1048576")

    fun of(context: Context, driver: String): Map<String, String> =
        Drivers.environment(context, driver) + MEMORY + detailedLogs(context) + Drivers.overrides(context, driver)

    fun detailedLogs(context: Context) =
        if (Settings(context).detailedLogs) mapOf(DETAILED_LOGS to "1", "MESA_DEBUG" to "1") else emptyMap()

    /**
     * The layer stands in front of the OpenGL and EGL SDL would load, and loads them itself. Android tells an app nothing
     * of another process's GPU memory, so the layer counts the game's; with Low sprites it also keeps the atlases at
     * half. llvmpipe's textures are the game's own memory, which Android already counts, so on the CPU it stays out
     * unless Low needs it. The ASTC it makes for a GPU without BC is kept for the next start: making it took 24 s on a
     * vivo X200 Ultra.
     */
    fun layer(environment: Map<String, String>, paths: Paths, route: Route, low: Boolean, astc: Boolean = false):
            Map<String, String> {
        val counted = route != Route.CPU
        if (!counted && !low) return environment
        return environment + mapOf(
            LOW_GL to (environment[SDL_GL] ?: "libGL.so.1"),
            LOW_EGL to (environment[SDL_EGL] ?: "libEGL.so.1"),
            SDL_GL to paths.glLayer.path,
            SDL_EGL to paths.glLayer.path) +
            listOfNotNull(if (low) LOW_HALF to "1" else null, if (counted) GPU_MEMORY to paths.gpuMemory.path else null,
                          if (astc) LOW_ASTC to paths.astcCache.path else null,
                          if (astc) LOW_ASTC_PINS to paths.atlasCacheNames.path else null)
    }

    /** Merges environment maps while concatenating distinct `LD_PRELOAD` entries in order. */
    internal fun mergeEnvironment(vararg maps: Map<String, String>): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        val preloads = LinkedHashSet<String>()
        for (map in maps) {
            for ((key, value) in map) {
                if (key == LD_PRELOAD) {
                    value.split(LD_PRELOAD_SEPARATORS).filter { it.isNotEmpty() }.forEach(preloads::add)
                } else {
                    merged[key] = value
                }
            }
        }
        if (preloads.isNotEmpty()) merged[LD_PRELOAD] = preloads.joinToString(":")
        return merged
    }
}
