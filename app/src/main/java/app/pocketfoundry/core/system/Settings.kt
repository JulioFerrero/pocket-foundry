package app.pocketfoundry.core.system

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.pocketfoundry.core.stats.Stat
import kotlin.enums.enumEntries
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

class Settings(private val prefs: SharedPreferences, betaApp: Boolean = false) {
    constructor(context: Context) : this(prefs(context), context.isBetaApp())

    var pauseInBackground by prefs.bool("pauseInBackground", true)
    var vibration by prefs.bool("vibration", true)
    var touch by prefs.choice("touch", Touch.BOX)
    var controls by prefs.choice("controls", ScreenControls.GAMEPAD)
    var controllerButtons by prefs.string("controllerButtons", "{}")
    var trackpadSpeed by prefs.int("trackpadSpeed", 150)
    var longPress by prefs.int("longPressMs", 300)
    var overlayStyle: Overlay
        get() = overlayStyleOf(prefs.getString(OVERLAY_STYLE, null), prefs.getBoolean(FPS_COUNTER, false))
        set(value) = prefs.edit { putString(OVERLAY_STYLE, value.id) }
    var overlayStats: List<Stat>
        get() = overlayStatsOf(prefs.getString(OVERLAY_STATS, null), prefs.getBoolean(FPS_COUNTER, false))
        set(value) = prefs.edit { putString(OVERLAY_STATS, value.joinToString(",") { it.id }) }
    /** pocket-foundry-drivers is outside the app, so outside F-Droid's checks. */
    var driverDownloads by prefs.choice("driverDownloads", Consent.ASK)
    var shareResults by prefs.choice("shareGames", Consent.ASK)
    var factorioFrom by prefs.string("factorioFrom", "")
    var played by prefs.bool("played", false)
    var oldSavesBrought by prefs.bool("oldSavesBrought", false)
    var detailedLogs by prefs.bool("detailedLogs", false)
    var border by prefs.int("border", 0)
    var spriteQuality by prefs.choice(SPRITE_QUALITY, SpriteQuality.HIGH)
    var fastStart by prefs.bool("fastStart", true)
    /**
     * On a Xiaomi 12T's MediaTek it took a heavy map from 18 to 54 FPS; on a POCO F3's Snapdragon it made the frame
     * rate lower and jumpy (#92); on a Redmi Note 10 Pro, whose only two fast cores MIUI also gives its compositor,
     * loading sprites fell to 3 FPS (#106). Fast CPU, as it was called, was on by default on MediaTek and on in some
     * players' settings: a new key starts everyone with it off.
     */
    var keepCoresAwake by prefs.bool("keepCoresAwake", false)
    var testDrivers by prefs.bool("testDrivers", false)
    /** Who tries the app's betas tries the drivers' too, until they turn them off. */
    var betaDrivers by prefs.bool("betaDrivers", betaApp)
    var lightGraphics by prefs.bool(LIGHT_GRAPHICS, false)
    var graphicsChosen by prefs.bool(GRAPHICS_CHOSEN, false)
    var graphicsDriver by prefs.string("graphicsDriver", "")
    var askedNotifications by prefs.bool("askedNotifications", false)
    var askedBluetooth by prefs.bool("askedBluetooth", false)

    var frameRate by prefs.int("frameRate", 60)
    var nextInterfaceScale by prefs.int("nextInterfaceScale", 0)
    /** The game's decoded sounds and fonts in files out of its RAM (pocketfoundry-cold.c), written at each start. */
    var soundsOnStorage by prefs.bool(SOUNDS_ON_STORAGE, false)
    /** Sprites loaded on one thread into atlases at most 4096 wide. */
    var lightLoading by prefs.bool(LIGHT_LOADING, false)
    var smoothScaling by prefs.bool(SMOOTH_SCALING, false)
    var animatedButtons by prefs.bool(ANIMATED_BUTTONS, true)
    var phoneDefaultsSet by prefs.bool("phoneDefaultsSet", false)
    var soundsByRam by prefs.bool("soundsByRam", false)
    /** Syncs Factorio achievements with Steam and Steam Cloud; off by default because unlocks are manual. */
    var steamAchievements by prefs.bool("steamAchievements", false)
    var steamAchievementsInitialized by prefs.bool("steamAchievementsInitialized", false)

    fun setPhoneDefaults(phone: Phone, onlyUnset: Boolean) = prefs.edit {
        fun put(key: String, value: Boolean) { if (!onlyUnset || !prefs.contains(key)) putBoolean(key, value) }
        put(SOUNDS_ON_STORAGE, phone.small)
        put(LIGHT_LOADING, phone.small)
        put(SMOOTH_SCALING, phone.small)
        put(ANIMATED_BUTTONS, !phone.small)
    }

    fun setGraphicsDefaults(spriteQuality: SpriteQuality, lightGraphics: Boolean, onlyUnset: Boolean) = prefs.edit {
        // An install from before graphicsChosen may have the player's own choice.
        if (!prefs.contains(GRAPHICS_CHOSEN)) putBoolean(GRAPHICS_CHOSEN, prefs.contains(SPRITE_QUALITY))
        if (!onlyUnset) putBoolean(GRAPHICS_CHOSEN, false)
        if (!onlyUnset || !prefs.contains(SPRITE_QUALITY)) putString(SPRITE_QUALITY, spriteQuality.id)
        if (!onlyUnset || !prefs.contains(LIGHT_GRAPHICS)) putBoolean(LIGHT_GRAPHICS, lightGraphics)
    }

    interface Stored {
        val id: String
    }

    enum class SpriteQuality(override val id: String) : Stored {
        HIGH("high"), MEDIUM("medium"), LOW("low");

        val label get() = id.replaceFirstChar(Char::uppercase)

        val lower get() = when (this) {
            HIGH -> MEDIUM
            MEDIUM -> LOW
            LOW -> null
        }

        /** Factorio has High and Medium only. */
        val gameQuality get() = when (this) {
            HIGH -> HIGH.id
            MEDIUM, LOW -> MEDIUM.id
        }
    }

    enum class Touch(override val id: String) : Stored { DIRECT("direct"), TRACKPAD("trackpad"), BOX("box") }

    enum class ScreenControls(override val id: String) : Stored { GAMEPAD("pad"), MOUSE_AND_KEYS("keys") }

    enum class Consent(override val id: String) : Stored { ASK("ask"), ON("on"), OFF("off") }

    enum class Overlay(override val id: String) : Stored {
        OFF("off"), PANEL("panel"), STRIP("strip"), MINIMAL("minimal"), GRAPHS("graphs");

        val label get() = id.replaceFirstChar(Char::uppercase)
    }

    companion object {
        val FRAME_RATES = listOf(30, 60)
        val TRACKPAD_SPEEDS = listOf(100, 150, 200, 300)
        val LONG_PRESSES = listOf(300, 500, 750, 1000, 0)

        inline fun <reified E> choiceOf(id: String?, default: E): E where E : Enum<E>, E : Stored =
            enumEntries<E>().firstOrNull { it.id == id } ?: default

        internal fun overlayStyleOf(kept: String?, fpsCounter: Boolean) =
            choiceOf(kept, if (fpsCounter) Overlay.PANEL else Overlay.OFF)

        internal fun overlayStatsOf(kept: String?, fpsCounter: Boolean) =
            kept?.split(',')?.mapNotNull(Stat::of)?.takeIf { it.isNotEmpty() } ?: if (fpsCounter) listOf(Stat.FPS) else Stat.DEFAULT

        fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("pocketfoundry", Context.MODE_PRIVATE)

        private const val SPRITE_QUALITY = "spriteQuality"
        private const val LIGHT_GRAPHICS = "lightGraphics"
        private const val OVERLAY_STYLE = "overlayStyle"
        private const val OVERLAY_STATS = "overlayStats"
        private const val FPS_COUNTER = "fpsCounter"
        private const val GRAPHICS_CHOSEN = "graphicsChosen"
        private const val SOUNDS_ON_STORAGE = "soundsOnStorage"
        private const val LIGHT_LOADING = "lightLoading"
        private const val SMOOTH_SCALING = "smoothScaling"
        private const val ANIMATED_BUTTONS = "animatedButtons"
    }
}

private fun SharedPreferences.bool(key: String, default: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
    override fun getValue(thisRef: Any?, property: KProperty<*>) = getBoolean(key, default)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) = edit { putBoolean(key, value) }
}

private fun SharedPreferences.int(key: String, default: Int) = object : ReadWriteProperty<Any?, Int> {
    override fun getValue(thisRef: Any?, property: KProperty<*>) = getInt(key, default)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) = edit { putInt(key, value) }
}

private fun SharedPreferences.string(key: String, default: String) = object : ReadWriteProperty<Any?, String> {
    override fun getValue(thisRef: Any?, property: KProperty<*>) = getString(key, default)!!
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) = edit { putString(key, value) }
}

private inline fun <reified E> SharedPreferences.choice(key: String, default: E) where E : Enum<E>, E : Settings.Stored =
    object : ReadWriteProperty<Any?, E> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = Settings.choiceOf(getString(key, null), default)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: E) = edit { putString(key, value.id) }
    }
