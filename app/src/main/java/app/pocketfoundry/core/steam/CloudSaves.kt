package app.pocketfoundry.core.steam

import app.pocketfoundry.core.saves.GameFilesProvider

/** A file in Factorio's Steam Cloud: a save, the global blueprint library, or an achievement file. [path] is Steam's own name for it. */
data class CloudSave(val name: String, val path: String, val sha: String, val time: Long, val size: Long) {
    val title get() = CloudBlueprints.titleOrNull(name) ?: CloudAchievements.titleOrNull(name) ?: name.removeSuffix(".zip")
    val autosave get() = name.startsWith("_autosave", ignoreCase = true)
    val isBlueprint get() = CloudBlueprints.isBlueprint(name)
    val isAchievement get() = CloudAchievements.isAchievementFile(name)
}

object CloudSaves {
    const val FACTORIO = 427520

    enum class Step { GET, SAME, PUT, BOTH_CHANGED, DELETED }

    private val ROOT = Regex("%[^%/]*%")
    private const val SAVES = "factorio/saves/"

    /** Where a save goes up when Steam has none to copy the place from: Windows', as the PC client's own. */
    const val FOLDER = "%WinAppDataRoaming%Factorio/saves/"

    /**
     * The save's name, from Steam's path under any root: Windows keeps Factorio/saves, macOS factorio/saves and
     * Linux .factorio/saves. Null for anything else: saves in folders, unfinished autosaves.
     */
    fun saveName(path: String): String? {
        val plain = path.replace('\\', '/').replace(ROOT, "/")
        val at = plain.lowercase().indexOf(SAVES).takeIf { it >= 0 } ?: return null
        return plain.substring(at + SAVES.length).takeIf(::isSave)
    }

    /** Folders and unfinished autosaves stay out, and so does the app's own half-downloaded file. */
    fun isSave(name: String) = GameFilesProvider.isPlainName(name) && !name.startsWith(".") &&
        name.endsWith(".zip", ignoreCase = true) && !name.endsWith(".tmp.zip", ignoreCase = true)

    fun key(name: String) = name.lowercase()

    /** Sha-1s: null where the save isn't, and [synced] where both sides were at the last sync. */
    fun step(cloud: String?, phone: String?, synced: String?): Step = when {
        phone == cloud -> Step.SAME
        // Gone from one side since the last sync: the player deleted it there, so it doesn't come back.
        cloud == null -> if (phone == synced) Step.DELETED else Step.PUT
        phone == null -> if (cloud == synced) Step.DELETED else Step.GET
        phone == synced -> Step.GET
        cloud == synced -> Step.PUT
        else -> Step.BOTH_CHANGED
    }

    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    fun unhex(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
