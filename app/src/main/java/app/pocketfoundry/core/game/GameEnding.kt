package app.pocketfoundry.core.game

import android.content.Context
import app.pocketfoundry.core.drivers.Catalog
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.runtime.Program
import app.pocketfoundry.core.system.Settings.SpriteQuality
import java.io.File

object GameEnding {
    enum class Failure(val words: String) {
        LOST_GPU("lost the GPU"), CRASHED("crashed"), OUT_OF_MEMORY("ran out of memory")
    }

    enum class Stage(val words: String) {
        STARTING("while starting"), SPRITES("loading sprites"), TEXTURES("loading textures"), PLAYING("in the game")
    }

    class Ending(val driver: String, val exit: Program.Exit?, val noWindow: Boolean, val failure: Failure? = null,
                 val stage: Stage? = null, val closedBy: String? = null, private val closedForMemory: Boolean = false,
                 val gameError: String? = null, val spritesLoweredTo: SpriteQuality? = null) {
        val spritesLowered get() = spritesLoweredTo != null
        val outOfMemory get() = closedForMemory || failure == Failure.OUT_OF_MEMORY
    }

    /**
     * A kill (SIGKILL) the app didn't send is Android's, short of memory. An exit code alone is Factorio's own answer
     * to a save or a mod, not the driver.
     */
    fun failure(deviceLost: Boolean, signal: String?, log: String): Failure? = when {
        deviceLost -> Failure.LOST_GPU
        CRASHED in log -> Failure.CRASHED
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
    fun lowerSprites(sprites: SpriteQuality, stage: Stage?, forMemory: Boolean, maybeMemory: Boolean): SpriteQuality? =
        sprites.lower?.takeIf { forMemory || maybeMemory && stage in LOADING }

    fun lowerSprites(sprites: SpriteQuality, stage: Stage?, failure: Failure?) =
        lowerSprites(sprites, stage, forMemory = failure == Failure.OUT_OF_MEMORY,
                     maybeMemory = failure == Failure.LOST_GPU)

    fun spritesLowered(ended: String, to: SpriteQuality) = "$ended The next game loads ${to.label} sprites."

    fun sentence(driverName: String, failure: Failure, stage: Stage?) =
        listOfNotNull(if (failure == Failure.OUT_OF_MEMORY) "The phone" else driverName, failure.words, stage?.words)
            .joinToString(" ") + "."

    class Played(val exit: Program.Exit, val quit: Boolean, val testing: Boolean, val windowOpened: Boolean,
                 val noWindow: Boolean, val deviceLost: Boolean)

    class Verdict(val ending: Ending, val outcome: Drivers.Outcome?)

    fun verdict(driver: String, played: Played, sprites: SpriteQuality, log: () -> String): Verdict {
        val exit = played.exit
        val failed = !played.quit && exit.status != 0
        // A game killed by a signal before its window opened had its driver crash starting.
        val noWindow = played.noWindow || failed && !played.windowOpened && exit.signal != null
        val read = failed && !noWindow
        val text = if (read) log() else ""
        val closing = read && exit.signal != null && crashedClosing(text)
        val broke = read && !closing
        val failure = if (broke) failure(played.deviceLost, exit.signal, text) else null
        val stage = failure?.let { stage(text) }
        val lowered = lowerSprites(sprites, stage, failure)
        val outcome = when {
            played.testing -> null
            noWindow -> Drivers.Outcome.DIDNT_START
            lowered != null -> Drivers.Outcome.STOPPED
            failure != null -> Drivers.Outcome.FAILED
            failed && !closing -> Drivers.Outcome.STOPPED
            played.windowOpened -> Drivers.Outcome.RAN
            else -> null
        }
        val gameError = if (broke && failure == null) gameError(text) else null
        val ending = Ending(driver, exit.takeIf { failed && !closing }, noWindow, failure, stage,
                            gameError = gameError, spritesLoweredTo = lowered)
        return Verdict(ending, outcome)
    }

    internal fun crashedClosing(log: String): Boolean {
        val quitting = QUITTING.find(log)?.range?.first ?: return false
        val crashed = log.indexOf(CRASHED)
        return crashed < 0 || quitting < crashed
    }

    fun cause(ending: Ending, driverName: String): String? = when {
        ending.failure != null -> sentence(driverName, ending.failure, ending.stage)
        ending.noWindow -> "$driverName didn't start."
        else -> null
    }

    fun describe(ending: Ending, driverName: String): String? {
        ending.closedBy?.let { return it }
        val cause = cause(ending, driverName)
            ?: return ending.gameError ?: ending.exit?.let { "Factorio stopped unexpectedly (${it.status})." }
        return ending.spritesLoweredTo?.let { spritesLowered(cause, it) } ?: cause
    }

    internal fun advice(ending: Ending, nextName: String?, alternative: () -> String?): String? = when {
        ending.exit == null || ending.spritesLowered || ending.gameError != null -> null
        nextName != null -> "Next game: $nextName."
        ending.failure == null -> "See Logs."
        else -> alternative()?.let { "Try $it: Settings -> Driver." } ?: "See Logs."
    }

    fun describe(context: Context, ending: Ending, advise: Boolean = false): String? {
        val name = Drivers.name(context, ending.driver)
        val played = if (Drivers.playingBeta(context, ending.driver) != null) "$name's beta" else name
        val described = describe(ending, played) ?: return null
        if (!advise) return described
        val next = Drivers.chosen(context)
        val nextName = next.takeIf { it != ending.driver }?.let { Drivers.name(context, it) }
            ?: if (Drivers.droppedBeta(context, next)) "${Drivers.name(context, next)}'s tested version, not its beta"
               else null
        val alternative = {
            Drivers.all(context).firstOrNull { it.entry?.kind == Catalog.Kind.GLES && it.id != next }?.name
        }
        return listOfNotNull(described, advice(ending, nextName, alternative)).joinToString(" ")
    }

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
    internal const val CRASHED = "Factorio crashed"
    private val QUITTING = Regex("""(?m)^\s*\d+\.\d+ Quitting: """)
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
