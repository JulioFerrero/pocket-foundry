package app.pocketfoundry.core.game

import android.content.Context
import androidx.core.content.edit
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings

/**
 * Fast start's cache holds the atlases as the driver gave them back, and Factorio loads it whatever driver made it:
 * one made by PanVK, whose BC emulation skips the copy, would load on the phone's driver too.
 */
object AtlasCache {
    private const val MAKER = "atlasCacheMaker"

    fun prepare(context: Context, paths: Paths, maker: String, kept: Boolean) {
        val prefs = Settings.prefs(context)
        if (!kept || prefs.getString(MAKER, null) != maker) delete(paths)
        prefs.edit { putString(MAKER, maker.takeIf { kept }) }
    }

    /** Factorio names other files after the cache. */
    fun delete(paths: Paths) {
        paths.gameData.listFiles { file -> file.name.startsWith(paths.atlasCache.name) }?.forEach { it.delete() }
    }
}
