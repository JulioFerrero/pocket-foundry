package app.pocketfoundry.core.steam

import app.pocketfoundry.core.steam.CloudSaves.Step
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Factorio's global blueprint library in Steam Cloud.
 * Factorio keeps it locally as `blueprint-storage-2.dat` and in Steam Cloud (via ISteamRemoteStorage) as
 * `blueprint-storage-2.dat.zstd`.
 */
object CloudBlueprints {
    const val FILE = "blueprint-storage-2.dat"
    const val CLOUD = "blueprint-storage-2.dat.zstd"
    const val TITLE = "Blueprints"

    const val BACKUPS = "blueprint-backups"
    /** Where Factorio puts a library a newer Factorio saved, before it starts an empty one. */
    private const val SET_ASIDE = "blueprint-storage-backup.dat"
    const val PHONE = "phone"
    const val STEAM = "steam"

    private val ROOT = Regex("%[^%/]*%")
    private val SAVED = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT)

    /**
     * Returns [FILE] if Steam Cloud [path] is Factorio's global blueprint library, or null otherwise.
     * Factorio stores it via ISteamRemoteStorage in the root (no prefix) or under remote/.
     */
    fun localName(path: String): String? {
        val plain = path.replace('\\', '/').replace(ROOT, "").trimStart('/').lowercase()
        return FILE.takeIf { plain == CLOUD || plain.removePrefix("remote/") == CLOUD }
    }

    fun isBlueprint(name: String): Boolean = name.equals(FILE, ignoreCase = true)

    fun titleOrNull(name: String): String? = TITLE.takeIf { isBlueprint(name) }

    /** The local blueprint library file in Factorio's write-data directory, if present. */
    fun localFile(gameData: File): File? = File(gameData, FILE).takeIf { it.isFile }

    fun setAside(gameData: File): File? = File(gameData, SET_ASIDE).takeIf { it.isFile }

    /** Where the library the player didn't pick is kept, named by whose it was and when it was saved. */
    fun backup(gameData: File, whose: String, saved: Long, zone: ZoneId = ZoneId.systemDefault()): File =
        File(gameData, "$BACKUPS/$whose-${SAVED.format(Instant.ofEpochMilli(saved).atZone(zone))}.dat")

    fun keep(gameData: File, library: File) {
        val saved = library.lastModified()
        val backup = backup(gameData, PHONE, saved)
        library.copyTo(backup, overwrite = true)
        backup.setLastModified(saved)
    }

    /**
     * Compares both sides against what was last synced. We track the cloud's `.zstd` SHA-1 separately from the
     * phone's uncompressed `.dat` SHA-1 because different zstd versions or levels produce different compressed bytes
     * for the same blueprint library. [setAside] is the library Factorio couldn't read here: when it's the last one
     * synced, the phone's was started empty, so the player says which stays.
     */
    fun step(cloudSha: String?, phoneSha: String?, syncedCloud: String?, syncedPhone: String?,
             setAside: String? = null): Step = when {
        cloudSha == null && phoneSha == null -> Step.SAME
        cloudSha == syncedCloud && phoneSha == syncedPhone -> Step.SAME
        cloudSha == null -> if (phoneSha == syncedPhone) Step.DELETED else Step.PUT
        phoneSha == null -> if (cloudSha == syncedCloud) Step.DELETED else Step.GET
        phoneSha == syncedPhone -> Step.GET
        cloudSha == syncedCloud && (setAside == null || setAside != syncedPhone) -> Step.PUT
        else -> Step.BOTH_CHANGED
    }
}
