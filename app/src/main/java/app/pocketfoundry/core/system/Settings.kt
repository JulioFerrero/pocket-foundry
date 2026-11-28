package app.pocketfoundry.core.system

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import app.pocketfoundry.core.stats.Stat
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Termux:X11's prefs, with the resolution, are in X11Prefs. */
class Settings(context: Context) {
    private val prefs = prefs(context)

    var pauseInBackground by prefs.bool("pauseInBackground", true)
    var vibration by prefs.bool("vibration", true)
    /**
     * One of TOUCHES. DIRECT: the game's cursor goes under the finger. TRACKPAD: a finger anywhere moves it like a
     * laptop's trackpad. BOX: a trackpad box where the right stick was, direct touch elsewhere.
     */
    var touch by prefs.string("touch", BOX)
    /**
     * One of CONTROLS. PAD: Factorio's gamepad mode and the on-screen pad. KEYS: Mouse & keys, its keyboard-and-mouse
     * mode with keys on screen (ui/controller/Keys.kt). For the next game: Factorio keeps its mode till it restarts.
     */
    var controls by prefs.string("controls", PAD)
    /** The controller buttons the player moved, for each controller (ButtonMap). */
    var controllerButtons by prefs.string("controllerButtons", "{}")
    /** How far the trackpad moves the cursor for a finger's movement, in percent: one of TRACKPAD_SPEEDS. */
    var trackpadSpeed by prefs.int("trackpadSpeed", 150)
    /** How long a finger stays still before it long presses, in milliseconds, 0 for never: one of LONG_PRESSES. */
    var longPress by prefs.int("longPressMs", 300)
    /**
     * The game screen's overlay (OverlayView): OVERLAY_OFF or one of OVERLAY_STYLES. A player who had the FPS counter on
     * before the overlay has the panel, with only the FPS until they pick more.
     */
    var overlayStyle: String
        get() = overlayStyleOf(prefs.getString(OVERLAY_STYLE, null), prefs.getBoolean(FPS_COUNTER, false))
        set(value) = prefs.edit().putString(OVERLAY_STYLE, value).apply()
    /** The stats the overlay shows, in order: Stat.DEFAULT until the player picks, the FPS alone after the FPS counter. */
    var overlayStats: List<Stat>
        get() = overlayStatsOf(prefs.getString(OVERLAY_STATS, null), prefs.getBoolean(FPS_COUNTER, false))
        set(value) = prefs.edit().putString(OVERLAY_STATS, value.joinToString(",") { it.id }).apply()
    /**
     * Whether the driver list and its drivers come from pocket-foundry-drivers: outside the app, so outside F-Droid's
     * checks. ASK until the player answers; one of ASK, ON and OFF (Drivers.downloads).
     */
    var driverDownloads by prefs.string("driverDownloads", ASK)
    /**
     * After each game, how it ran goes to Pocket Foundry's report server (GameResults): only with the player's yes,
     * asked once, so nothing is sent before it. ASK until the player answers; one of ASK, ON and OFF.
     */
    var shareResults by prefs.string("shareResults", ASK)
    /** A game has run here: the question about sharing results waits for the first. */
    var played by prefs.bool("played", false)
    /** The saves of Pocket Foundry before 0.9, another app, came over (OldApp). */
    var oldSavesBrought by prefs.bool("oldSavesBrought", false)
    /**
     * Every layer between the game and the screen logs what happens to the frames, and the game's memory is watched.
     */
    var detailedLogs by prefs.bool("detailedLogs", false)
    /** In dp, around the game screen. */
    var border by prefs.int("border", 0)
    /** Factorio's graphics-quality, missing from its menus: "medium" halves the sprites, ~600 MB less memory. */
    var spriteQuality by prefs.string(SPRITE_QUALITY, HIGH)
    /**
     * Factorio keeps the sprite atlases it builds on storage (Paths.atlasCache), so the next start reads them instead
     * of building them again: on the vivo X200 Ultra 3 s instead of 20, with a third less memory.
     */
    var fastStart by prefs.bool("fastStart", true)
    /**
     * The fast cores kept busy while the game falls behind its frame rate (CpuBoost). On by default only on MediaTek
     * phones, where it took a Xiaomi 12T's heavy map from 18 to 54 FPS: on a POCO F3's Snapdragon it made the frame rate
     * lower and jumpy (#92).
     */
    var fastCpu by prefs.bool("fastCpu", MEDIATEK)
    /** The catalog's drivers marked testing, in Settings -> Driver: a long press on its title turns them on and off. */
    var testDrivers by prefs.bool("testDrivers", false)
    /** Factorio's extra effects off (smoke, clouds, decoratives, shadows, terrain effects…): fewer pixels to draw. */
    var lightGraphics by prefs.bool(LIGHT_GRAPHICS, false)
    /** The player set the resolution, sprites or graphics: a driver's speed test leaves them as they are. */
    var graphicsChosen by prefs.bool(GRAPHICS_CHOSEN, false)
    /** The driver whose speed test last set them: Drivers.useSpeedTest sets them again only for another. */
    var graphicsDriver by prefs.string("graphicsDriver", "")
    /** Android is asked once for notifications, which carry Quit. */
    var askedNotifications by prefs.bool("askedNotifications", false)

    /** One of [FRAME_RATES]: set through Runtime.setFrameRate, which tells a running game. */
    var frameRate by prefs.int("frameRate", 60)

    fun setGraphicsDefaults(spriteQuality: String, lightGraphics: Boolean, onlyUnset: Boolean) {
        val edit = prefs.edit()
        // Installs from before graphicsChosen: what they have may be the player's.
        if (!prefs.contains(GRAPHICS_CHOSEN)) edit.putBoolean(GRAPHICS_CHOSEN, prefs.contains(SPRITE_QUALITY))
        if (!onlyUnset) edit.putBoolean(GRAPHICS_CHOSEN, false)
        if (!onlyUnset || !prefs.contains(SPRITE_QUALITY)) edit.putString(SPRITE_QUALITY, spriteQuality)
        if (!onlyUnset || !prefs.contains(LIGHT_GRAPHICS)) edit.putBoolean(LIGHT_GRAPHICS, lightGraphics)
        edit.apply()
    }

    companion object {
        const val HIGH = "high"
        const val MEDIUM = "medium"
        /** Factorio's Medium at half the size, on any driver (LowSprites). */
        const val LOW = "low"
        val SPRITE_QUALITIES = listOf(HIGH, MEDIUM, LOW)

        /** What Factorio is told: it has High and Medium, and Low is its Medium made smaller under it. */
        fun gameQuality(spriteQuality: String) = if (spriteQuality == LOW) MEDIUM else spriteQuality

        /** The sprite quality one step below [spriteQuality]: Medium from High, Low from Medium, none from Low. */
        fun lower(spriteQuality: String) =
            SPRITE_QUALITIES.indexOf(spriteQuality).takeIf { it >= 0 }?.let { SPRITE_QUALITIES.getOrNull(it + 1) }

        /** "Medium", as the settings show it. */
        fun spriteName(spriteQuality: String) = spriteQuality.replaceFirstChar(Char::uppercase)
        val FRAME_RATES = listOf(30, 60)
        val TRACKPAD_SPEEDS = listOf(100, 150, 200, 300)
        const val ASK = "ask"
        const val ON = "on"
        const val OFF = "off"
        const val DIRECT = "direct"
        const val TRACKPAD = "trackpad"
        const val BOX = "box"
        val TOUCHES = listOf(DIRECT, TRACKPAD, BOX)
        const val PAD = "pad"
        const val KEYS = "keys"
        val CONTROLS = listOf(PAD, KEYS)
        val LONG_PRESSES = listOf(300, 500, 750, 1000, 0)
        const val OVERLAY_OFF = "off"
        const val PANEL = "panel"
        const val STRIP = "strip"
        const val MINIMAL = "minimal"
        const val GRAPHS = "graphs"
        val OVERLAY_STYLES = listOf(PANEL, STRIP, MINIMAL, GRAPHS)

        /** The overlay's style as kept, or, never set, the FPS counter's switch carried over. */
        internal fun overlayStyleOf(kept: String?, fpsCounter: Boolean) =
            kept?.takeIf { it == OVERLAY_OFF || it in OVERLAY_STYLES } ?: if (fpsCounter) PANEL else OVERLAY_OFF

        /** The overlay's stats as kept ("fps,cpu"), or, never picked, the FPS counter's FPS or the default. */
        internal fun overlayStatsOf(kept: String?, fpsCounter: Boolean) =
            kept?.split(',')?.mapNotNull(Stat::of) ?: if (fpsCounter) listOf(Stat.FPS) else Stat.DEFAULT

        /** A [LONG_PRESSES] wait as it's shown: 300 ms, 1 s, Off. */
        fun longPressName(ms: Int) = when {
            ms == 0 -> "Off"
            ms % 1000 == 0 -> "${ms / 1000} s"
            else -> "$ms ms"
        }

        /** The app's own prefs file, which other features keep their own keys in too (DriverRecords). */
        fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("pocketfoundry", Context.MODE_PRIVATE)

        private val MEDIATEK by lazy {
            val maker = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MANUFACTURER else null
            mediaTek(Build.VERSION.SDK_INT, maker, Build.HARDWARE)
        }

        /** Android 12 and later name the chip's maker ("Mediatek"); before, MediaTek's hardware name is its chip's. */
        internal fun mediaTek(sdk: Int, maker: String?, hardware: String?) =
            if (sdk >= Build.VERSION_CODES.S) maker.equals("Mediatek", ignoreCase = true)
            else hardware?.startsWith("mt", ignoreCase = true) == true

        private const val SPRITE_QUALITY = "spriteQuality"
        private const val LIGHT_GRAPHICS = "lightGraphics"
        private const val OVERLAY_STYLE = "overlayStyle"
        private const val OVERLAY_STATS = "overlayStats"
        /** The FPS counter's switch, before the overlay: read to carry it over. */
        private const val FPS_COUNTER = "fpsCounter"
        private const val GRAPHICS_CHOSEN = "graphicsChosen"
    }
}

private fun SharedPreferences.bool(key: String, default: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
    override fun getValue(thisRef: Any?, property: KProperty<*>) = getBoolean(key, default)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) = edit().putBoolean(key, value).apply()
}

private fun SharedPreferences.int(key: String, default: Int) = object : ReadWriteProperty<Any?, Int> {
    override fun getValue(thisRef: Any?, property: KProperty<*>) = getInt(key, default)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) = edit().putInt(key, value).apply()
}

private fun SharedPreferences.string(key: String, default: String) = object : ReadWriteProperty<Any?, String> {
    override fun getValue(thisRef: Any?, property: KProperty<*>) = getString(key, default)!!
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) = edit().putString(key, value).apply()
}
