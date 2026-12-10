package app.pocketfoundry.core.game

import android.content.Context
import android.os.StatFs
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings

/**
 * The game's decoded sounds and fallback fonts go to files that leave its RAM once loaded (pocketfoundry-cold.c):
 * 360 MB of the base game, written once a start.
 */
object ColdMemory {
    fun environment(context: Context, paths: Paths): Map<String, String> {
        // Files a game that died left behind would only fill the storage.
        paths.coldFiles.deleteRecursively()
        if (!Settings(context).soundsOnStorage || !paths.coldMemory.exists()) return emptyMap()
        if (!paths.coldFiles.mkdirs()) return emptyMap()
        val free = runCatching { StatFs(paths.coldFiles.path).availableBytes }.getOrDefault(0L)
        return environment(paths, free).ifEmpty {
            ScreenLog.add("sounds stay in memory: ${free shr 20} MB free on the storage, ${COLD_ROOM shr 20} needed")
            emptyMap()
        }
    }

    internal fun environment(paths: Paths, freeBytes: Long): Map<String, String> =
        if (freeBytes < COLD_ROOM) emptyMap()
        else mapOf("LD_PRELOAD" to paths.coldMemory.path, COLD to paths.coldFiles.path)

    internal const val COLD = "POCKETFOUNDRY_COLD"
    /** The files plus room to spare: a write with the storage full would end the game. */
    internal const val COLD_ROOM = 1L shl 30
}
