package app.pocketfoundry.core.game

import app.pocketfoundry.core.drivers.Drivers

/**
 * Low sprites: Factorio's Medium with its atlases kept at half their width and height, a quarter of their memory, on
 * any driver. SDL loads a layer as the game's OpenGL and EGL library (runtime/programs/pocketfoundry-low.c), and the
 * layer loads the ones SDL would have: MobileGlues' for Phone's OpenGL ES, else the runtime's, Mesa's.
 */
object LowSprites {
    internal const val GL = "POCKETFOUNDRY_LOW_GL"
    internal const val EGL = "POCKETFOUNDRY_LOW_EGL"
    private const val SDL_GL = "SDL_OPENGL_LIBRARY"
    private const val SDL_EGL = "SDL_EGL_LIBRARY"

    /** The game's [environment] with [layer] laid in front of its OpenGL and EGL. */
    fun over(environment: Map<String, String>, layer: String): Map<String, String> = environment + mapOf(
        GL to (environment[SDL_GL] ?: "libGL.so.1"),
        EGL to (environment[SDL_EGL] ?: "libEGL.so.1"),
        SDL_GL to layer,
        SDL_EGL to layer)

    /** The game's GPU compressor writes into the atlases itself, past the layer: the CPU compresses for Low. */
    fun compression(compression: Drivers.Compression) =
        if (compression == Drivers.Compression.GPU) Drivers.Compression.CPU else compression

    /**
     * Fast start's cache holds the atlases as the game reads them back, which the layer doubles from half: a cache
     * made with Low is Low's own, never loaded for Medium (AtlasCache deletes the cache when its maker changes).
     */
    fun cacheMaker(maker: String) = "$maker · low sprites"
}
