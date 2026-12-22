package app.pocketfoundry.core.steam

import app.pocketfoundry.core.steam.CloudSaves.Step
import java.io.File

/**
 * Factorio's global blueprint library in Steam Cloud.
 * Factorio keeps it locally as `blueprint-storage-2.dat` and in Steam Cloud (via ISteamRemoteStorage) as
 * `blueprint-storage-2.dat.zstd`.
 */
object CloudBlueprints {
    const val FILE = "blueprint-storage-2.dat"
    const val CLOUD = "blueprint-storage-2.dat.zstd"
    const val TITLE = "Blueprints"

    private val ROOT = Regex("%[^%/]*%")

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

    /**
     * Compares both sides against what was last synced. We track the cloud's `.zstd` SHA-1 separately from the
     * phone's uncompressed `.dat` SHA-1 because different zstd versions or levels produce different compressed bytes
     * for the same blueprint library.
     */
    fun step(cloudSha: String?, phoneSha: String?, syncedCloud: String?, syncedPhone: String?): Step = when {
        cloudSha == null && phoneSha == null -> Step.SAME
        cloudSha == syncedCloud && phoneSha == syncedPhone -> Step.SAME
        cloudSha == null -> if (phoneSha == syncedPhone) Step.DELETED else Step.PUT
        phoneSha == null -> if (cloudSha == syncedCloud) Step.DELETED else Step.GET
        phoneSha == syncedPhone -> Step.GET
        cloudSha == syncedCloud -> Step.PUT
        else -> Step.BOTH_CHANGED
    }
}
