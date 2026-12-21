package app.pocketfoundry.core.game

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.pocketfoundry.core.drivers.DriverCheck
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Drivers.Compression
import app.pocketfoundry.core.drivers.Route
import app.pocketfoundry.core.runtime.DebugEnv
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.Settings.SpriteQuality
import app.pocketfoundry.core.system.readOrEmpty
import java.io.File
import kotlin.math.roundToInt

object FactorioConfig {
    /** Without its version header Factorio calls the file invalid and offers a reset. */
    private const val VERSION_HEADER = "; version=13\n"
    /** Turning these off halved what the CPU driver draws in a game. */
    private val EFFECTS = listOf("show-smoke", "show-clouds", "show-fog", "show-space-dust", "show-decoratives",
                                 "show-particles", "show-item-shadows", "show-inserter-shadows", "additional-terrain-effects",
                                 "high-quality-terrain", "elevated-rail-shadows")

    private const val LIGHT_APPLIED = "lightApplied"
    /**
     * A phone's GPU memory is its RAM: on a vivo X200 Ultra the atlases took 796 MB instead of 1130, sprites loaded in
     * 15.8 s instead of 19.8, and a game looked the same at 60 FPS.
     */
    private const val LOW_VRAM_APPLIED = "lowVramApplied"
    /** 0.8.3 to 0.8.5 left the textures uncompressed without noting it. */
    private const val UNCOMPRESSED_APPLIED = "uncompressedApplied"
    private const val LIGHT_LOADING_APPLIED = "lightLoadingApplied"
    private const val ATLAS_CACHE_MAKER = "atlasCacheMaker"
    private const val INTERFACE_SCALE = 125
    private const val SCALED_BY_POINTS = "manual-display-points"
    val INTERFACE_SCALES = 75..200

    fun write(context: Context, paths: Paths, driver: String, applied: DriverCheck.Applied, keyboard: Boolean):
            Compression {
        val settings = Settings(context)
        val prefs = Settings.prefs(context)
        val low = settings.spriteQuality == SpriteQuality.LOW
        val atlasCache = settings.fastStart && applied.keepsCache
        val compression =
            compression(Drivers.compression(paths, driver, applied.gpuCompression, applied.environment), low)
        val astc = compression == Compression.ASTC
        keepAtlasCache(prefs, paths,
                       cacheMaker(DriverCheck.cacheMaker(context, driver), low, astc, settings.lightLoading),
                       atlasCache && !blocksGone(paths.atlasCacheNames, paths.astcCache))
        val light = settings.lightGraphics
        val uncompressed = compression == Compression.NONE || compression == Compression.ASTC
        val old = if (paths.config.exists()) paths.config.readText() else ""
        // Factorio derives its paths from its executable (here the loader).
        var config = update(old, paths.gameReadData.path, paths.gameData.path, keyboard, settings.spriteQuality,
                            compression, textures(uncompressed, prefs.getBoolean(UNCOMPRESSED_APPLIED, true)),
                            effects(light, prefs.getBoolean(LIGHT_APPLIED, false)), atlasCache,
                            noGpuMemory = Route.of(paths, driver).gles,
                            lowVram = !prefs.getBoolean(LOW_VRAM_APPLIED, false), lightLoading = settings.lightLoading,
                            lightLoadingApplied = prefs.getBoolean(LIGHT_LOADING_APPLIED, false),
                            interfaceScale = settings.nextInterfaceScale.takeIf { it > 0 })
        for ((key, value) in DebugEnv.read(context, "config")) {
            val section = key.substringBefore('.', "")
            if (section.isNotEmpty()) config = setIni(config, section, key.substringAfter('.'), value)
        }
        paths.config.parentFile?.mkdirs()
        paths.config.writeText(config)
        settings.nextInterfaceScale = 0
        prefs.edit {
            putBoolean(LIGHT_APPLIED, light)
            putBoolean(UNCOMPRESSED_APPLIED, uncompressed)
            putBoolean(LOW_VRAM_APPLIED, true)
            putBoolean(LIGHT_LOADING_APPLIED, settings.lightLoading)
        }
        return compression
    }

    fun interfaceScale(context: Context, paths: Paths): Int? =
        Settings(context).nextInterfaceScale.takeIf { it > 0 } ?: interfaceScale(paths.config.readOrEmpty())

    internal fun interfaceScale(ini: String): Int? = when (iniValue(ini, "interface", "ui-scale-mode")) {
        null -> INTERFACE_SCALE
        SCALED_BY_POINTS -> ((iniValue(ini, "interface", "custom-proportional-ui-scale")?.toDoubleOrNull() ?: 1.0) * 100).roundToInt()
        else -> null
    }

    /**
     * Fast start's cache holds the atlases as the driver gave them back, and Factorio loads it whatever driver made
     * it: one made by PanVK, whose BC emulation skips the copy, would load on the phone's driver too. Factorio names
     * other files after the cache.
     */
    private fun keepAtlasCache(prefs: SharedPreferences, paths: Paths, maker: String, kept: Boolean) {
        if (!kept || prefs.getString(ATLAS_CACHE_MAKER, null) != maker) {
            paths.gameData.listFiles { file -> file.name.startsWith(paths.atlasCache.name) }?.forEach { it.delete() }
        }
        prefs.edit { putString(ATLAS_CACHE_MAKER, maker.takeIf { kept }) }
    }

    /**
     * Fast start's cache holds the atlases as the game reads them back, which Low sprites' layer doubles from half, and
     * the ASTC layer answers with the names of its blocks. Light loading's atlases are smaller.
     */
    internal fun cacheMaker(maker: String, low: Boolean, astc: Boolean = false, lightLoading: Boolean = false) =
        maker + (if (low) " · low sprites" else "") + (if (astc) " · ASTC" else "") +
            (if (lightLoading) " · light loading" else "")

    /** Android may empty its cache folder, which holds the blocks fast start's cache has only the names of. */
    internal fun blocksGone(names: File, blocks: File) =
        names.exists() && names.readLines().any { it.isNotBlank() && !File(blocks, it).exists() }

    /**
     * The game's GPU compressor writes into the atlases itself, past Low sprites' layer. The layer doesn't halve what
     * it keeps as ASTC, and Low is there to hold less.
     */
    internal fun compression(compression: Compression, low: Boolean) =
        if (low && (compression == Compression.GPU || compression == Compression.ASTC)) Compression.CPU else compression

    internal fun textures(uncompressed: Boolean, uncompressedApplied: Boolean): String? = when {
        uncompressed -> "none"
        uncompressedApplied -> "low-quality"
        else -> null
    }

    internal fun effects(light: Boolean, lightApplied: Boolean): Boolean? = if (light || lightApplied) !light else null

    internal fun update(ini: String, readData: String, writeData: String, keyboard: Boolean, spriteQuality: SpriteQuality,
                        compression: Compression, textures: String?, effects: Boolean?, atlasCache: Boolean,
                        noGpuMemory: Boolean = false, lowVram: Boolean = false, lightLoading: Boolean = false,
                        lightLoadingApplied: Boolean = false, interfaceScale: Int? = null): String {
        var config = if (ini.startsWith("; version=")) ini else VERSION_HEADER
        config = setIni(config, "path", "read-data", readData)
        config = setIni(config, "path", "write-data", writeData)
        // Factorio doesn't switch between mouse and gamepad by itself.
        config = setIni(config, "input", "input-method", if (keyboard) "keyboard-and-mouse" else "game-controller")
        // Factorio's automatic UI scale is too small on a phone.
        val scale = interfaceScale ?: INTERFACE_SCALE.takeIf { iniValue(config, "interface", "ui-scale-mode") == null }
        if (scale != null) {
            config = setIni(config, "interface", "ui-scale-mode", SCALED_BY_POINTS)
            config = setIni(config, "interface", "custom-proportional-ui-scale", (scale / 100.0).toString())
        }
        config = setIni(config, "graphics", "graphics-quality", spriteQuality.gameQuality)
        for (key in listOf("gpu-accelerated-compression", "gpu-accelerated-mipmap-compression"))
            config = setIni(config, "graphics", key, (compression == Compression.GPU).toString())
        if (textures != null) config = setIni(config, "graphics", "texture-compression-level", textures)
        if (effects != null) for (key in EFFECTS) config = setIni(config, "graphics", key, effects.toString())
        // Compressed, the cache takes a third of the room and loads as fast.
        config = setIni(config, "graphics", "cache-sprite-atlas", atlasCache.toString())
        config = setIni(config, "graphics", "compress-sprite-atlas-cache", "true")
        if (lowVram) config = setIni(config, "graphics", "optimize-for-low-vram", "true")
        // Finding no GPU memory, Factorio made its atlases as large as the driver allows (16383 on a Mali-G52) and
        // streamed sprites in while playing, each piece kept as ASTC on a Mali by MobileGlues: 7 FPS on a Redmi 12's
        // main menu.
        if (noGpuMemory) {
            config = setIni(config, "graphics", "max-texture-size", "8192")
            config = setIni(config, "graphics", "texture-streaming", "false")
        }
        // Loading, Factorio draws sprites into framebuffers as big as its largest atlas and reads them back through
        // buffers as big: at 8192, 96 MB and 64 more. At 4096 the GPU memory's peak on the Mali route (a desktop run
        // with Low sprites) went from 318 MB to 204, with the same 164 in play and the same picture. Its sprite loader
        // decodes files ahead on each thread: with the atlases from its cache, the 151 sprites outside them held 295 MB
        // at once on 7 threads. On 1 the peak while loading was 531 MB on a vivo X200 Ultra, on 2 it was 573, and the
        // load took 13.4 s, 1 s more. Factorio's own values are 0, as large as the driver allows, and 32.
        if (lightLoading) {
            config = setIni(config, "graphics", "max-texture-size", "4096")
            config = setIni(config, "graphics", "max-sprite-loading-threads", "1")
        } else if (lightLoadingApplied) {
            if (!noGpuMemory) config = setIni(config, "graphics", "max-texture-size", "0")
            config = setIni(config, "graphics", "max-sprite-loading-threads", "32")
        }
        return config
    }

    internal fun iniValue(ini: String, section: String, key: String): String? = ini.lineSequence()
        .dropWhile { it != "[$section]" }.drop(1).takeWhile { !it.startsWith("[") }
        .firstOrNull { it.startsWith("$key=") }?.substringAfter('=')

    internal fun setIni(ini: String, section: String, key: String, value: String): String {
        val line = "$key=$value"
        val existing = Regex("(?m)^${Regex.escape(key)}=.*$")
        val header = Regex("(?m)^\\[${Regex.escape(section)}\\]$")
        val start = header.find(ini) ?: return ini.trimEnd('\n') + "\n\n[$section]\n$line\n"
        val end = Regex("(?m)^\\[").find(ini, start.range.last + 1)?.range?.first ?: ini.length
        val body = ini.substring(start.range.last + 1, end)
        val newBody = if (existing.containsMatchIn(body)) body.replace(existing, Regex.escapeReplacement(line))
                      else "\n$line" + body
        return ini.substring(0, start.range.last + 1) + newBody + ini.substring(end)
    }
}
