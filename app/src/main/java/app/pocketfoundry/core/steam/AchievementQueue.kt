package app.pocketfoundry.core.steam

import java.io.File
import java.io.IOException

/**
 * Tracks a pre-session copy of Factorio's achievements.dat and a persistent queue of achievements
 * detected between sessions. A 0-byte snapshot file means achievements.dat did not exist yet before launch.
 */
object AchievementQueue {
    private val lock = Any()

    /**
     * Compares [current] against [snapshot] using [loadPrototypes] (invoked lazily only when a diff is needed)
     * and queues newly unlocked achievements. Advances [snapshot] only when [advanceSnapshot] is true
     * (so postponing keeps both the queue and the diff base intact).
     */
    fun collectChanges(
        current: File,
        snapshot: File,
        queue: File,
        advanceSnapshot: Boolean = true,
        loadPrototypes: () -> Map<String, AchievementPrototypes.Prototype>,
    ): String? = synchronized(lock) {
        if (!snapshot.exists()) {
            // First time seeing this file with no baseline: record current state without queueing old progress.
            return writeSnapshot(current, snapshot)
        }
        if (!current.exists() || current.length() == 0L) {
            return if (advanceSnapshot) writeSnapshot(current, snapshot) else null
        }
        if (snapshot.length() == current.length() && sameBytes(snapshot, current)) {
            return null
        }
        val prototypes = try {
            loadPrototypes()
        } catch (e: app.pocketfoundry.core.system.Cancel.Cancelled) {
            throw e
        } catch (e: AchievementPrototypes.ProcessingCancelled) {
            throw e
        } catch (e: IOException) {
            return e.message ?: "Couldn't read Factorio's achievement definitions, so achievements weren't synced."
        }
        if (prototypes.isEmpty()) {
            return "Couldn't find Factorio's achievement definitions, so achievements weren't synced."
        }
        return collectLocked(current, snapshot, queue, prototypes, advanceSnapshot)
    }

    fun read(queue: File): List<String> = synchronized(lock) {
        readLocked(queue)
    }

    fun enqueue(queue: File, names: Collection<String>) = synchronized(lock) {
        enqueueLocked(queue, names)
    }

    fun remove(queue: File, names: Collection<String>) {
        synchronized(lock) {
            if (names.isEmpty() || !queue.exists()) return
            val drop = names.toSet()
            val kept = readLocked(queue).filterNot { it in drop }
            writeQueue(queue, kept)
        }
    }

    data class ResetResult(val cleared: Int, val warning: String? = null)

    /** Advances an existing [snapshot] to match [current] without touching [queue] or creating a new baseline. */
    fun syncSnapshot(current: File, snapshot: File): String? = synchronized(lock) {
        if (!snapshot.exists()) return null
        if (current.exists() && snapshot.length() == current.length() && sameBytes(snapshot, current)) return null
        if (!current.exists() && snapshot.length() == 0L) return null
        return writeSnapshot(current, snapshot)
    }

    /** Clears queued achievements and resets [snapshot] to match [current] after a Steam Cloud download updates achievements.dat. */
    fun resetToCurrent(current: File, snapshot: File, queue: File): ResetResult = synchronized(lock) {
        val queuedCount = readLocked(queue).size
        val (cleared, queueWarning) = when {
            !queue.exists() -> 0 to null
            queue.delete() -> queuedCount to null
            else -> 0 to "Couldn't clear queued achievements after updating from Steam Cloud."
        }
        val snapshotWarning = writeSnapshot(current, snapshot)
        val warning = listOfNotNull(queueWarning, snapshotWarning).takeIf { it.isNotEmpty() }?.joinToString(" ")
        return ResetResult(cleared, warning)
    }

    private fun collectLocked(
        current: File,
        snapshot: File,
        queue: File,
        prototypes: Map<String, AchievementPrototypes.Prototype>,
        advanceSnapshot: Boolean,
    ): String? {
        val before = try {
            if (snapshot.length() == 0L) emptyList() else AchievementsDat.parse(snapshot)
        } catch (e: UnparseableAchievements) {
            val snapshotWarning = writeSnapshot(current, snapshot)
            return listOfNotNull(
                "Couldn't read the previous achievements snapshot, so session achievements weren't queued.",
                snapshotWarning,
            ).joinToString(" ")
        } catch (e: IOException) {
            return "Couldn't read the previous achievements snapshot."
        }

        if (!current.exists() || current.length() == 0L) {
            return if (advanceSnapshot) writeSnapshot(current, snapshot) else null
        }

        val after = try {
            AchievementsDat.parse(current)
        } catch (e: UnparseableAchievements) {
            return "Couldn't read achievements.dat, so achievements weren't synced."
        } catch (e: IOException) {
            return "Couldn't read achievements.dat, so achievements weren't synced."
        }

        val newlyUnlocked = AchievementsDat.diff(before, after, prototypes)
        if (newlyUnlocked.isNotEmpty()) {
            enqueueLocked(queue, newlyUnlocked)
        }
        return if (advanceSnapshot) writeSnapshot(current, snapshot) else null
    }

    private fun readLocked(queue: File): List<String> {
        if (!queue.exists()) return emptyList()
        return runCatching {
            queue.readLines(Charsets.UTF_8)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }.getOrDefault(emptyList())
    }

    private fun enqueueLocked(queue: File, names: Collection<String>) {
        val current = LinkedHashSet(readLocked(queue))
        val beforeSize = current.size
        for (name in names) {
            val trimmed = name.trim()
            if (trimmed.isNotEmpty()) current += trimmed
        }
        if (current.size != beforeSize) {
            writeQueue(queue, current.toList())
        }
    }

    private fun writeSnapshot(current: File, snapshot: File): String? = try {
        val bytes = if (current.exists() && current.length() > 0L) current.readBytes() else ByteArray(0)
        writeAtomic(snapshot, bytes)
        null
    } catch (e: IOException) {
        "Couldn't save the achievements snapshot, so session achievements may be checked again next sync."
    }

    private fun writeQueue(queue: File, names: List<String>) {
        if (names.isEmpty()) {
            queue.delete()
            return
        }
        val text = names.joinToString("\n", postfix = "\n")
        writeAtomic(queue, text.toByteArray(Charsets.UTF_8))
    }

    private fun sameBytes(a: File, b: File): Boolean = runCatching {
        if (a.length() != b.length()) return@runCatching false
        a.inputStream().buffered().use { ia ->
            b.inputStream().buffered().use { ib ->
                while (true) {
                    val ca = ia.read()
                    val cb = ib.read()
                    if (ca != cb) return@runCatching false
                    if (ca < 0) return@runCatching true
                }
                true
            }
        }
    }.getOrDefault(false)

    private fun writeAtomic(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        part.writeBytes(bytes)
        if (!part.renameTo(target)) {
            try {
                target.writeBytes(bytes)
            } finally {
                part.delete()
            }
        }
    }
}
