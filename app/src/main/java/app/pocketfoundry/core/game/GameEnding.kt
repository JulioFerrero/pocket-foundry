package app.pocketfoundry.core.game

import app.pocketfoundry.core.system.Settings
import java.io.File

object GameEnding {
    enum class Failure(val words: String) {
        LOST_GPU("lost the GPU"), CRASHED("crashed"), OUT_OF_MEMORY("ran out of memory")
    }

    enum class Stage(val words: String) {
        STARTING("while starting"), SPRITES("loading sprites"), TEXTURES("loading textures"), PLAYING("in the game")
    }

    /**
     * A kill (SIGKILL) the app didn't send is Android's, short of memory. An exit code alone is Factorio's own answer
     * to a save or a mod, not the driver.
     */
    fun failure(deviceLost: Boolean, signal: String?, log: String): Failure? = when {
        deviceLost -> Failure.LOST_GPU
        CRASH in log -> Failure.CRASHED
        signal == "SIGKILL" -> Failure.OUT_OF_MEMORY
        signal != null && signal != "SIGTERM" -> Failure.CRASHED
        else -> null
    }

    fun gameError(log: String): String? {
        if (HEADLESS in log) return GameImport.HEADLESS
        val error = ERROR.findAll(log).lastOrNull()?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return "Factorio stopped: ${if (error.length > ERROR_LENGTH) error.take(ERROR_LENGTH) + "…" else error}"
    }

    /**
     * An end the phone's memory explains is the sprites' doing more than the driver's. Loading the sprites and their
     * textures takes the most memory, and an end there may have been for memory without Android saying so: the driver
     * lost the GPU, or Android closed the app.
     *
     * A Xiaomi 15 lost Turnip for memory after 136 minutes at 60 FPS on it, for one load with 593 MB free, and played the
     * same sprites on Phone's OpenGL ES. A Redmi K50i's Phone's Vulkan lost the GPU loading High sprites with 1 GB free,
     * and played Medium ones. A OnePlus Ace 3 Pro's ColorOS closed the app loading High sprites six times with 2-4 GB
     * free, as "OTHER" ("o-kill"). A 3.7 GB Redmi 12C ran out of memory loading Space Age's Medium sprites on Phone's
     * OpenGL ES, and a Galaxy S21 FE High ones on Turnip twice: Low is a quarter of their atlases' memory.
     */
    fun lowerSprites(sprites: String, stage: Stage?, forMemory: Boolean, maybeMemory: Boolean): String? =
        Settings.lower(sprites)?.takeIf { forMemory || maybeMemory && stage in LOADING }

    fun lowerSprites(sprites: String, stage: Stage?, failure: Failure?) =
        lowerSprites(sprites, stage, forMemory = failure == Failure.OUT_OF_MEMORY,
                     maybeMemory = failure == Failure.LOST_GPU)

    fun spritesLowered(ended: String, to: String) = "$ended The next game loads ${Settings.spriteName(to)} sprites."

    fun sentence(driverName: String, failure: Failure, stage: Stage?) =
        listOfNotNull(if (failure == Failure.OUT_OF_MEMORY) "The phone" else driverName, failure.words, stage?.words)
            .joinToString(" ") + "."

    private val LOADING = setOf(Stage.SPRITES, Stage.TEXTURES)

    /** Factorio logs the stage early, and a log of errors can be long. */
    fun stage(log: File): Stage = stage(head(log))

    /** A load can take long, or get stuck (#93). */
    fun quitLoading(stage: Stage, seconds: Long): String? =
        if (stage == Stage.PLAYING || seconds < QUIT_LOADING_AFTER_S) null
        else "Quit ${stage.words}, $seconds s after the game started."

    fun stage(log: String): Stage = when {
        INITIALISED in log -> Stage.PLAYING
        SPRITES_LOADED in log -> Stage.TEXTURES
        SPRITE_LOADING.any { it in log } -> Stage.SPRITES
        else -> Stage.STARTING
    }

    private const val INITIALISED = "Factorio initialised"
    /** Then Factorio makes the atlases' mipmaps: where #76's PanVK lost the GPU. */
    private const val SPRITES_LOADED = "Sprites loaded"
    private val SPRITE_LOADING = listOf("Created an atlas bitmap", "Parallel sprite loader")
    private const val CRASH = "Factorio crashed"
    private const val HEADLESS = "This is a headless executable"
    /** The X server logs "X Error: ..." too. */
    private val ERROR = Regex("""(?m)^\s*(?:\d+\.\d+ )?Error(?: [\w.]+:\d+)?: (.+)$""")
    private const val ERROR_LENGTH = 200
    private const val QUIT_LOADING_AFTER_S = 60L
    private const val LOG_HEAD = 2 shl 20

    private fun head(file: File): String = runCatching {
        file.bufferedReader().use { reader ->
            val buffer = CharArray(LOG_HEAD)
            var read = 0
            while (read < LOG_HEAD) {
                val n = reader.read(buffer, read, LOG_HEAD - read)
                if (n < 0) break
                read += n
            }
            String(buffer, 0, read)
        }
    }.getOrDefault("")
}
