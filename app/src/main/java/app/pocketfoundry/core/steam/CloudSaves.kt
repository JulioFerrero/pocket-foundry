package app.pocketfoundry.core.steam

import app.pocketfoundry.core.saves.GameFilesProvider
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Kind of Factorio file synced via Steam Cloud. */
enum class CloudFileType(val backups: String? = null) {
    SAVE,
    BLUEPRINT(CloudBlueprints.BACKUPS),
    ACHIEVEMENT(CloudAchievements.BACKUPS);

    val isGameFile get() = this != SAVE
}

/** A file in Factorio's Steam Cloud: a save, global blueprint library, or achievement file. [path] is Steam's own name for it. */
data class CloudSave(
    val name: String,
    val path: String,
    val sha: String,
    val time: Long,
    val size: Long,
    val type: CloudFileType = CloudSaves.fileType(name),
) {
    val title get() = CloudSaves.title(name)
    val autosave get() = type == CloudFileType.SAVE && name.startsWith("_autosave", ignoreCase = true)
    val isBlueprint get() = type == CloudFileType.BLUEPRINT
    val isGameFile get() = type.isGameFile
}

object CloudSaves {
    const val FACTORIO = 427520
    const val PHONE = "phone"
    const val STEAM = "steam"

    enum class Step { GET, SAME, PUT, BOTH_CHANGED, DELETED }

    private val ROOT = Regex("%[^%/]*%")
    private const val SAVES = "factorio/saves/"
    private val SAVED = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT)

    /** Where a save goes up when Steam has none to copy the place from: Windows', as the PC client's own. */
    const val FOLDER = "%WinAppDataRoaming%Factorio/saves/"

    fun title(name: String): String =
        CloudBlueprints.titleOrNull(name) ?: CloudAchievements.titleOrNull(name) ?: name.removeSuffix(".zip")

    fun fileType(name: String): CloudFileType = when {
        CloudBlueprints.isBlueprint(name) -> CloudFileType.BLUEPRINT
        CloudAchievements.isAchievementFile(name) -> CloudFileType.ACHIEVEMENT
        else -> CloudFileType.SAVE
    }

    /**
     * The save's name, from Steam's path under any root: Windows keeps Factorio/saves, macOS factorio/saves and
     * Linux .factorio/saves. Null for anything else: saves in folders, unfinished autosaves.
     */
    fun saveName(path: String): String? {
        val plain = path.replace('\\', '/').replace(ROOT, "/")
        val at = plain.lowercase(Locale.ROOT).indexOf(SAVES).takeIf { it >= 0 } ?: return null
        return plain.substring(at + SAVES.length).takeIf(::isSave)
    }

    /** Normalized filename for Factorio's ISteamRemoteStorage files (root or `remote/`), or null for nested paths. */
    fun remoteName(path: String): String? {
        val plain = path.replace('\\', '/').replace(ROOT, "").trimStart('/').lowercase(Locale.ROOT)
        val stripped = plain.removePrefix("remote/")
        return stripped.takeIf { '/' !in it && it.isNotEmpty() }
    }

    /** Folders and unfinished autosaves stay out, and so does the app's own half-downloaded file. */
    fun isSave(name: String) = GameFilesProvider.isPlainName(name) && !name.startsWith(".") &&
        name.endsWith(".zip", ignoreCase = true) && !name.endsWith(".tmp.zip", ignoreCase = true)

    fun key(name: String) = name.lowercase(Locale.ROOT)

    fun formatBackupTime(saved: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        SAVED.format(Instant.ofEpochMilli(saved).atZone(zone))

    fun copyBackup(source: File, backup: File) {
        val saved = source.lastModified()
        source.copyTo(backup, overwrite = true)
        backup.setLastModified(saved)
    }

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
