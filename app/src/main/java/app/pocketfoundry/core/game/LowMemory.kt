package app.pocketfoundry.core.game

import android.app.ActivityManager
import android.content.Context
import android.os.StatFs
import app.pocketfoundry.core.runtime.DebugEnv
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.readOrEmpty
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Phones under 3 GB in all. A Xiaomi 12T running a 36,000-machine factory on the CPU at Low (2026-12-10) held 388 MB
 * for the game; with the mod, 300.
 */
object LowMemory {
    @Volatile private var on: Boolean? = null

    fun on(context: Context): Boolean = on ?: run {
        val app = context.applicationContext
        val am = app.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        val forced = DebugEnv.read(app, "app")["lowMemory"]
        (if (forced != null) forced == "1" else am.isLowRamDevice || info.totalMem < BELOW).also { on = it }
    }

    /** Factorio enables a mod it finds new, and remembers a player turning it off in its own list. */
    fun writeMod(context: Context, paths: Paths) {
        val dir = File(paths.mods, MOD)
        if (!on(context)) {
            dir.deleteRecursively()
            return
        }
        val version = runCatching { JSONObject(paths.gameInfo.readOrEmpty()).getString("version") }.getOrNull() ?: return
        dir.mkdirs()
        File(dir, "info.json").writeText(info(version).toString(2))
        context.assets.open("low-memory/data-final-fixes.lua").use { input ->
            File(dir, "data-final-fixes.lua").outputStream().use(input::copyTo)
        }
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

    internal fun info(gameVersion: String): JSONObject = JSONObject()
        .put("name", MOD)
        .put("version", "1.0.0")
        .put("title", "Pocket Foundry: low memory")
        .put("author", "Pocket Foundry")
        .put("description", "Three songs and two variations of each sound, for phones with little memory.")
        // Factorio loads only mods made for its own major and minor version.
        .put("factorio_version", gameVersion.split('.').take(2).joinToString("."))
        .put("dependencies", JSONArray().put("base"))

    const val MOD = "pocketfoundry-low-memory"
    internal const val COLD = "POCKETFOUNDRY_COLD"
    private const val BELOW = 3L shl 30
    /** The files plus room to spare: a write with the storage full would end the game. */
    internal const val COLD_ROOM = 1L shl 30
}
