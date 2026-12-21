package app.pocketfoundry.core.game

import android.content.Context
import android.net.Uri
import android.util.Log
import app.pocketfoundry.core.system.Cancel
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.ProgressInputStream
import app.pocketfoundry.core.system.ResumingInputStream
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.Uris
import app.pocketfoundry.core.system.cancelledBy
import app.pocketfoundry.core.game.FactorioSums.Verdict
import app.pocketfoundry.core.system.untarXz
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

object GameImport {
    fun installedVersion(context: Context): String? {
        val paths = Paths(context)
        if (refusal(paths, paths.game) != null || !paths.gameInfo.exists()) return null
        return try {
            JSONObject(paths.gameInfo.readText()).getString("version")
        } catch (e: Exception) {
            Log.w(TAG, "The game's info.json is unreadable: import it again", e)
            null
        }
    }

    fun installedRefusal(context: Context): String? {
        val paths = Paths(context)
        return if (paths.game.exists()) refusal(paths, paths.game) else null
    }

    /** A Factorio .tar.xz: picked on the phone, or read as it downloads. */
    class Source(val name: String?, val size: Long, val downloaded: Boolean = false, val open: () -> InputStream)

    fun import(context: Context, uri: Uri, onPercent: (Int) -> Unit, cancel: Cancel = Cancel(), onPlacing: () -> Unit = {}) =
        import(context, Source(Uris.displayName(context, uri), Uris.size(context, uri)) { Uris.open(context, uri) },
               onPercent, cancel, onPlacing)

    fun import(context: Context, source: Source, onPercent: (Int) -> Unit, cancel: Cancel = Cancel(),
               onPlacing: () -> Unit = {}) {
        val paths = Paths(context)
        val started = System.nanoTime()
        val staging = paths.gameStaging
        staging.deleteRecursively()
        val digest = MessageDigest.getInstance("SHA-256")
        source.open().use { raw ->
            val file = DigestInputStream(raw.cancelledBy(cancel), digest)
            try {
                ProgressInputStream(KeptOpen(file), source.size, onPercent).use { untarXz(it, staging, strip = 1) }
                refusal(paths, staging)?.let { throw Refused(it) }
                onPlacing()
                cancel.check()
                replace(paths, staging)
            } catch (e: Exception) {
                staging.deleteRecursively()
                if (cancel.asked) throw Cancel.Cancelled()
                // It came from Factorio's own server over TLS: reading the rest of it for the sums would only wait.
                throw explained(e) { if (source.downloaded) Verdict.Official(source.name.orEmpty())
                                     else verdict(context, source.name, file, digest) }
            }
            Settings(context).factorioFrom = if (source.downloaded) "download" else "file"
            verdict(context, source.name, file, digest)
        }
        Log.i(TAG, "Imported the game in ${(System.nanoTime() - started) / 1_000_000} ms")
    }

    // The archive's end, or a failure, comes before the file's: the rest is read here for its hash.
    private class KeptOpen(input: InputStream) : FilterInputStream(input) {
        override fun close() {}
    }

    private fun verdict(context: Context, name: String?, file: InputStream, digest: MessageDigest): Verdict = try {
        val buffer = ByteArray(1 shl 16)
        while (file.read(buffer) >= 0) continue
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        FactorioSums.load(context).verdict(sha, name)
            .also { Log.i(TAG, "The imported file's SHA-256 is $sha: $it") }
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't check the imported file against Factorio's sums", e)
        Verdict.Unknown
    }

    class Refused(message: String) : IOException(message)

    /** A refusal is about which file it is, and a full phone about the phone: the file's sums change neither. */
    internal fun explained(error: Exception, verdict: () -> Verdict): Exception {
        generateSequence<Throwable>(error) { it.cause }.filterIsInstance<IOException>()
            .firstOrNull { it is Refused || it is ResumingInputStream.Failed }?.let { return it }
        if (error.storageFull()) return error
        return when (val it = verdict()) {
            is Verdict.Official -> IOException("The import failed on Pocket Foundry's side: report it from Logs. " +
                "The file is Factorio's own ${it.name}, undamaged (${error.message?.trimEnd('.') ?: error}).", error)
            is Verdict.Damaged -> IOException("This download is damaged: download it again. It doesn't match " +
                "Factorio's own ${it.name}.", error)
            else -> error
        }
    }

    private fun Throwable.storageFull(): Boolean =
        generateSequence(this) { it.cause }.any { it.message.orEmpty().contains("ENOSPC") }

    /** The old game is moved aside, not deleted, until the new one is in place: a failed move would lose it. */
    internal fun replace(paths: Paths, staging: File, move: (File, File) -> Boolean = File::renameTo) {
        val old = paths.gameReplaced
        // An import stopped between the two moves left the player's game aside.
        if (old.exists() && !paths.game.exists()) move(old, paths.game)
        if (paths.game.exists()) {
            old.deleteRecursively()
            if (!move(paths.game, old)) throw IOException("Couldn't move the game into place")
        }
        if (!move(staging, paths.game)) {
            if (old.exists()) move(old, paths.game)
            throw IOException("Couldn't move the game into place")
        }
        old.deleteRecursively()
    }

    /**
     * Factorio's headless server has the same binary but none of the graphics, and only says so once started: its
     * entity sprites are most of the full game's 1.4 GB, and the server has the folder with only their .lua files in
     * it.
     */
    fun refusal(paths: Paths, dir: File): String? {
        val binary = paths.gameBinary.relativeTo(paths.game)
        val sprites = File(paths.baseGraphics, "entity").relativeTo(paths.game)
        return when {
            !dir.resolve(binary).exists() -> "That isn't the Linux arm64 build of Factorio ($binary is missing)"
            !hasSprites(dir.resolve(sprites)) -> HEADLESS
            else -> null
        }
    }

    const val HEADLESS = "That's Factorio's headless server, which has no graphics: import the full game."

    private fun hasSprites(dir: File) = dir.walk().any { it.isFile && it.extension == "png" }
}
