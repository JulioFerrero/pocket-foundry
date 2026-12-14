package app.pocketfoundry.core.game

import android.content.Context

/**
 * Factorio's published SHA-256 of its Linux .tar.xz downloads, from factorio.com/download/sha256sums as of this app's
 * release (tools/factorio-sums.sh). Kept in the app: the import comes before the player has said yes to going online.
 */
class FactorioSums(lines: Sequence<String>) {
    private val byHash = HashMap<String, String>()
    private val names = HashSet<String>()

    init {
        for (line in lines) {
            val (hash, name) = LINE.matchEntire(line.trim())?.destructured ?: continue
            byHash[hash] = name
            names += name
        }
    }

    fun verdict(sha256: String, fileName: String?): Verdict {
        byHash[sha256.lowercase()]?.let { return Verdict.Official(it) }
        val listed = fileName?.let(::downloaded)?.takeIf { it in names }
        return if (listed != null) Verdict.Damaged(listed) else Verdict.Unknown
    }

    sealed interface Verdict {
        data class Official(val name: String) : Verdict
        data class Damaged(val name: String) : Verdict
        object Unknown : Verdict {
            override fun toString() = "Unknown"
        }
    }

    companion object {
        const val ASSET = "factorio-sha256sums.txt"
        private val LINE = Regex("([0-9a-f]{64}) +\\*?(\\S+)")
        // Browsers name a second download of the same file "name (1).tar.xz" or "name-1.tar.xz".
        private val COPY = Regex("(?: ?\\(\\d+\\)|-\\d+)(?=\\.tar\\.xz$)")

        internal fun downloaded(name: String) = name.replace(COPY, "")

        fun load(context: Context) =
            context.assets.open(ASSET).bufferedReader().useLines { FactorioSums(it.toList().asSequence()) }
    }
}
