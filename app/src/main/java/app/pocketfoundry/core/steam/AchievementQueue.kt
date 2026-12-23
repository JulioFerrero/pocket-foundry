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
     * Preserves any uncollected diff from a previous session when cached prototypes match [gameReadData],
     * then snapshots [current] before launching Factorio. If the cache is missing/stale (e.g. after a game
     * update), leaves [snapshot] untouched so the next Steam Cloud sync refreshes the cache and diffs cleanly.
     */
    fun captureBeforeSession(
        current: File,
        snapshot: File,
        queue: File,
        prototypesCache: File,
        gameReadData: File,
    ): String? = synchronized(lock) {
        if (!snapshot.exists()) {
            writeSnapshot(current, snapshot)
            return null
        }
        val prototypes = AchievementPrototypes.loadCached(prototypesCache, gameReadData) ?: return null
        val warning = collectLocked(current, snapshot, queue, prototypes)
        writeSnapshot(current, snapshot)
        return warning
    }

    /** Compares [current] against [snapshot] using cached prototypes when available. */
    fun collectChanges(
        current: File,
        snapshot: File,
        queue: File,
        prototypesCache: File,
        gameReadData: File,
    ): String? = synchronized(lock) {
        if (!snapshot.exists()) {
            writeSnapshot(current, snapshot)
            return null
        }
        val prototypes = AchievementPrototypes.loadCached(prototypesCache, gameReadData) ?: return null
        return collectLocked(current, snapshot, queue, prototypes)
    }

    /**
     * Compares [current] against [snapshot] using [loadPrototypes] (invoked lazily only when a diff is needed),
     * queues newly unlocked achievements, and advances [snapshot].
     */
    fun collectChanges(
        current: File,
        snapshot: File,
        queue: File,
        loadPrototypes: () -> Map<String, AchievementPrototypes.Prototype>,
    ): String? = synchronized(lock) {
        if (!snapshot.exists()) {
            // First time seeing this file with no baseline: record current state without queueing old progress.
            writeSnapshot(current, snapshot)
            return null
        }
        if (!current.exists() || current.length() == 0L) {
            writeSnapshot(current, snapshot)
            return null
        }
        val prototypes = try {
            loadPrototypes()
        } catch (e: IOException) {
            return e.message ?: "Couldn't read Factorio's achievement definitions, so achievements weren't synced."
        }
        if (prototypes.isEmpty()) {
            return "Couldn't find Factorio's achievement definitions, so achievements weren't synced."
        }
        return collectLocked(current, snapshot, queue, prototypes)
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

    private fun collectLocked(
        current: File,
        snapshot: File,
        queue: File,
        prototypes: Map<String, AchievementPrototypes.Prototype>,
    ): String? {
        val before = try {
            if (snapshot.length() == 0L) emptyList() else AchievementsDat.parse(snapshot)
        } catch (e: UnparseableAchievements) {
            writeSnapshot(current, snapshot)
            return "Couldn't read the previous achievements snapshot, so session achievements weren't queued."
        } catch (e: IOException) {
            return "Couldn't read the previous achievements snapshot."
        }

        if (!current.exists() || current.length() == 0L) {
            writeSnapshot(current, snapshot)
            return null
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
        writeSnapshot(current, snapshot)
        return null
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

    private fun writeSnapshot(current: File, snapshot: File) {
        runCatching {
            val bytes = if (current.exists() && current.length() > 0L) current.readBytes() else ByteArray(0)
            writeAtomic(snapshot, bytes)
        }
    }

    private fun writeQueue(queue: File, names: List<String>) {
        if (names.isEmpty()) {
            queue.delete()
            return
        }
        val text = names.joinToString("\n", postfix = "\n")
        writeAtomic(queue, text.toByteArray(Charsets.UTF_8))
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        part.writeBytes(bytes)
        if (!part.renameTo(target)) {
            target.writeBytes(bytes)
            part.delete()
        }
    }
}
