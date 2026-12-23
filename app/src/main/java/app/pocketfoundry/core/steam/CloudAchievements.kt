package app.pocketfoundry.core.steam

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Factorio's achievement progress files in Steam Cloud.
 * Factorio stores both `achievements.dat` and `achievements-modded.dat` uncompressed via ISteamRemoteStorage
 * (at the root or under `remote/`).
 */
object CloudAchievements {
    const val FILE = "achievements.dat"
    const val MODDED_FILE = "achievements-modded.dat"
    val FILES = listOf(FILE, MODDED_FILE)

    const val TITLE = "Achievements"
    const val MODDED_TITLE = "Modded achievements"

    const val BACKUPS = "achievement-backups"
    const val PHONE = "phone"
    const val STEAM = "steam"

    private val ROOT = Regex("%[^%/]*%")
    private val SAVED = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT)

    /** Returns [FILE] or [MODDED_FILE] if Steam Cloud [path] is a Factorio achievement file, or null otherwise. */
    fun localName(path: String): String? {
        val plain = path.replace('\\', '/').replace(ROOT, "").trimStart('/').lowercase()
        return when (plain.removePrefix("remote/")) {
            FILE -> FILE
            MODDED_FILE -> MODDED_FILE
            else -> null
        }
    }

    fun isAchievementFile(name: String): Boolean =
        name.equals(FILE, ignoreCase = true) || name.equals(MODDED_FILE, ignoreCase = true)

    fun isModded(name: String): Boolean = name.equals(MODDED_FILE, ignoreCase = true)

    fun titleOrNull(name: String): String? = when {
        name.equals(FILE, ignoreCase = true) -> TITLE
        name.equals(MODDED_FILE, ignoreCase = true) -> MODDED_TITLE
        else -> null
    }

    /** Existing achievement files in Factorio's write-data directory. */
    fun localFiles(gameData: File): List<File> =
        FILES.map { File(gameData, it) }.filter { it.isFile }

    /** Where the achievement file the player didn't pick is kept, named by file, owner, and timestamp. */
    fun backup(
        gameData: File,
        fileName: String,
        whose: String,
        saved: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): File {
        val stem = fileName.removeSuffix(".dat").lowercase(Locale.ROOT)
        return File(gameData, "$BACKUPS/$stem-$whose-${SAVED.format(Instant.ofEpochMilli(saved).atZone(zone))}.dat")
    }

    fun keep(gameData: File, file: File) {
        val saved = file.lastModified()
        val backup = backup(gameData, file.name, PHONE, saved)
        file.copyTo(backup, overwrite = true)
        backup.setLastModified(saved)
    }
}
