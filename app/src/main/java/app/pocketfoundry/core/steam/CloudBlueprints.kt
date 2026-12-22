package app.pocketfoundry.core.steam

import app.pocketfoundry.core.steam.CloudSaves.Step
import java.io.File

/**
 * Factorio's global blueprint library in Steam Cloud.
 * Factorio 2.0+ keeps it locally as `blueprint-storage-2.dat` and in Steam Cloud (via ISteamRemoteStorage) as
 * `blueprint-storage-2.dat.zstd`; Factorio 1.1 uses `blueprint-storage.dat` and `blueprint-storage.dat.zstd`.
 */
object CloudBlueprints {
    const val MODERN_FILE = "blueprint-storage-2.dat"
    const val MODERN_CLOUD = "blueprint-storage-2.dat.zstd"
    const val LEGACY_FILE = "blueprint-storage.dat"
    const val LEGACY_CLOUD = "blueprint-storage.dat.zstd"

    private val ROOT = Regex("%[^%/]*%")
    private val BY_CLOUD = mapOf(
        MODERN_CLOUD to MODERN_FILE,
        LEGACY_CLOUD to LEGACY_FILE,
    )
    private val ALL_FILES = listOf(MODERN_FILE, LEGACY_FILE)

    /**
     * The local blueprint file name (e.g. `blueprint-storage-2.dat`) for Steam Cloud [path], or null if [path] isn't
     * Factorio's global blueprint library.
     */
    fun localName(path: String): String? {
        val plain = path.replace('\\', '/').replace(ROOT, "").trimStart('/').lowercase()
        return BY_CLOUD[plain] ?: BY_CLOUD[plain.removePrefix("remote/")]
    }

    /** Where a new blueprint library goes up in Steam Cloud: root, as ISteamRemoteStorage writes it. */
    fun cloudPath(localName: String): String = "$localName.zstd"

    fun isBlueprint(name: String): Boolean = name.lowercase() in ALL_FILES

    fun titleOrNull(name: String): String? = when (name.lowercase()) {
        MODERN_FILE -> "Blueprints"
        LEGACY_FILE -> "Blueprints (1.1)"
        else -> null
    }

    fun title(localName: String): String = titleOrNull(localName) ?: localName

    /** Local blueprint files that exist in Factorio's write-data directory. */
    fun localFiles(gameData: File): List<File> =
        ALL_FILES.map { File(gameData, it) }.filter { it.isFile }

    /**
     * Which blueprint library file(s) to sync. On Factorio 2.0+ we prefer `blueprint-storage-2.dat` and only fall
     * back to 1.1's `blueprint-storage.dat` when neither side has a 2.0 library yet (Factorio 2.0 migrates it).
     */
    fun active(gameVersion: String?, cloud: Collection<CloudSave>, localExists: (String) -> Boolean): List<String> {
        if (gameVersion != null && isLegacyVersion(gameVersion)) return listOf(LEGACY_FILE)
        val hasModern = cloud.any { it.name == MODERN_FILE } || localExists(MODERN_FILE)
        val hasLegacy = cloud.any { it.name == LEGACY_FILE } || localExists(LEGACY_FILE)
        return when {
            hasModern -> listOf(MODERN_FILE)
            hasLegacy -> listOf(LEGACY_FILE)
            else -> emptyList()
        }
    }

    private fun isLegacyVersion(version: String): Boolean {
        val major = version.substringBefore('.').toIntOrNull() ?: return false
        return major < 2
    }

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
