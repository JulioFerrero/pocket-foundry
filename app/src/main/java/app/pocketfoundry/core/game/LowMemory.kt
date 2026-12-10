package app.pocketfoundry.core.game

import android.app.ActivityManager
import android.content.Context
import android.os.StatFs
import app.pocketfoundry.core.runtime.DebugEnv
import app.pocketfoundry.core.system.Paths

/** Phones under 3 GB in all. */
object LowMemory {
    @Volatile private var on: Boolean? = null

    fun on(context: Context): Boolean = on ?: run {
        val app = context.applicationContext
        val am = app.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        val forced = DebugEnv.read(app, "app")["lowMemory"]
        (if (forced != null) forced == "1" else am.isLowRamDevice || info.totalMem < BELOW).also { on = it }
    }

    /**
     * The game's decoded sounds and fallback fonts go to files that leave its RAM once loaded (pocketfoundry-cold.c):
     * 252 MB of the base game, written once a start. Files a game that died left behind would only fill the storage.
     */
    fun coldMemory(context: Context, paths: Paths): Map<String, String> {
        if (!on(context) || !paths.coldMemory.exists()) return emptyMap()
        paths.coldFiles.deleteRecursively()
        if (!paths.coldFiles.mkdirs()) return emptyMap()
        val free = runCatching { StatFs(paths.coldFiles.path).availableBytes }.getOrDefault(0L)
        return coldEnvironment(paths, free)
    }

    internal fun coldEnvironment(paths: Paths, freeBytes: Long): Map<String, String> =
        if (freeBytes < COLD_ROOM) emptyMap()
        else mapOf("LD_PRELOAD" to paths.coldMemory.path, COLD to paths.coldFiles.path)

    internal const val COLD = "POCKETFOUNDRY_COLD"
    private const val BELOW = 3L shl 30
    /** The files plus room to spare: a write with the storage full would end the game. */
    internal const val COLD_ROOM = 1L shl 30
}
