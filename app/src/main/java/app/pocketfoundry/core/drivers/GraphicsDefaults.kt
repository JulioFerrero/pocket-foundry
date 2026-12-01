package app.pocketfoundry.core.drivers

import android.content.Context
import app.pocketfoundry.core.drivers.Drivers.CPU
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.Settings.SpriteQuality
import app.pocketfoundry.core.system.X11Prefs

internal object GraphicsDefaults {
    /** Factorio's estimate of its textures at High, compressed, with Space Age: 1053 MB on a vivo X200 Ultra. */
    private const val HIGH_TEXTURES_MB = 1053
    /** A Tecno's PanVK held 1628 MB with those textures, then lost the GPU. */
    private const val REST_MB = 600
    private const val HEADROOM = 1.5

    fun set(context: Context, cpu: Boolean, onlyUnset: Boolean) {
        val settings = Settings(context)
        val driver = Drivers.chosen(context)
        val fit = if (cpu) null else SpeedTest.fit(context, DriverCheck.kept(context, driver)?.speed.orEmpty(),
                                                   settings.frameRate)
        settings.setGraphicsDefaults(sprites(context, driver, cpu), cpu || fit?.light == true, onlyUnset)
        val x11 = X11Prefs(context)
        if (!onlyUnset || !x11.hasResolutionScale) x11.resolutionScale = fit?.scale ?: x11.startingResolutionScale(cpu)
    }

    /** High ran a vivo X200 Ultra out of memory on MobileGlues, and the check can't measure it. */
    private fun sprites(context: Context, driver: String, cpu: Boolean): SpriteQuality {
        val gles = Route.of(Paths(context), driver, Catalog.get(context).find(driver)) == Route.MOBILEGLUES
        val check = DriverCheck.kept(context, driver)
        val room = highSpritesFit(check?.freeMb, check?.textureCost ?: 1.0)
        return if (cpu || gles || !room) SpriteQuality.MEDIUM else SpriteQuality.HIGH
    }

    /** A driver not checked yet may well get High. */
    fun nextSprites(context: Context): SpriteQuality {
        val settings = Settings(context)
        val driver = Drivers.chosen(context)
        if (settings.graphicsChosen || settings.graphicsDriver == driver) return settings.spriteQuality
        if (driver != CPU && DriverCheck.kept(context, driver) == null) return SpriteQuality.HIGH
        return sprites(context, driver, driver == CPU)
    }

    fun useSpeedTest(context: Context, driver: String) {
        val settings = Settings(context)
        if (settings.graphicsDriver == driver) return
        if (!settings.graphicsChosen) set(context, driver == CPU, onlyUnset = false)
        settings.graphicsDriver = driver
    }

    internal fun highSpritesFit(freeMb: Int?, cost: Double) =
        freeMb != null && freeMb >= HEADROOM * (HIGH_TEXTURES_MB * cost + REST_MB)
}
