package app.pocketfoundry.core.game

import app.pocketfoundry.core.drivers.Drivers

object LowSprites {
    internal const val GL = "POCKETFOUNDRY_LOW_GL"
    internal const val EGL = "POCKETFOUNDRY_LOW_EGL"
    private const val SDL_GL = "SDL_OPENGL_LIBRARY"
    private const val SDL_EGL = "SDL_EGL_LIBRARY"

    fun over(environment: Map<String, String>, layer: String): Map<String, String> = environment + mapOf(
        GL to (environment[SDL_GL] ?: "libGL.so.1"),
        EGL to (environment[SDL_EGL] ?: "libEGL.so.1"),
        SDL_GL to layer,
        SDL_EGL to layer)

    /** The game's GPU compressor writes into the atlases itself, past the layer. */
    fun compression(compression: Drivers.Compression) =
        if (compression == Drivers.Compression.GPU) Drivers.Compression.CPU else compression

    /** Fast start's cache holds the atlases as the game reads them back, which the layer doubles from half. */
    fun cacheMaker(maker: String) = "$maker · low sprites"
}
