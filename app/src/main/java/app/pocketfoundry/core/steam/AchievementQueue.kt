package app.pocketfoundry.core.steam

import java.io.File

/**
 * Durable UTF-8 line-based queue of Factorio achievement IDs waiting to be unlocked on Steam.
 *
 * File format (LF-separated UTF-8, blank lines ignored, written via `<path>.part`):
 * ```
 * getting-on-track
 * lazy-bastard
 * ```
 */
object AchievementQueue {
    private val lock = Any()

    fun read(queue: File): List<String> = synchronized(lock) {
        readLockedOrNull(queue).orEmpty()
    }

    fun enqueue(queue: File, id: String): Boolean = enqueue(queue, listOf(id))

    /** Adds achievement [ids] not already queued; returns true when the queue changed. */
    fun enqueue(queue: File, ids: Collection<String>): Boolean = synchronized(lock) {
        val current = readLockedOrNull(queue) ?: return@synchronized false
        val merged = LinkedHashSet(current)
        val before = merged.size
        for (id in ids) {
            val trimmed = id.trim()
            if (trimmed.matches(SteamAchievementBridge.ID_PATTERN)) merged += trimmed
        }
        if (merged.size == before) return@synchronized false
        writeLocked(queue, merged)
        true
    }

    fun remove(queue: File, ids: Collection<String>) {
        if (ids.isEmpty()) return
        synchronized(lock) {
            val current = readLockedOrNull(queue) ?: return@synchronized
            val drop = ids.toSet()
            val remaining = current.filterNot { it in drop }
            if (remaining.size == current.size) return@synchronized
            writeLocked(queue, remaining)
        }
    }

    fun clear(queue: File) = synchronized(lock) {
        queue.delete()
        partFile(queue).delete()
    }

    private fun partFile(queue: File) = File(queue.path + ".part")

    private fun readLockedOrNull(queue: File): List<String>? {
        if (!queue.exists()) return emptyList()
        return runCatching {
            val out = LinkedHashSet<String>()
            for (rawLine in queue.readLines(Charsets.UTF_8)) {
                val id = rawLine.trim()
                if (id.matches(SteamAchievementBridge.ID_PATTERN)) out += id
            }
            out.toList()
        }.getOrNull()
    }

    private fun writeLocked(queue: File, ids: Collection<String>) {
        if (ids.isEmpty()) {
            clear(queue)
            return
        }
        queue.parentFile?.mkdirs()
        val content = ids.joinToString("\n", postfix = "\n")
        val part = partFile(queue)
        part.writeText(content, Charsets.UTF_8)
        if (!part.renameTo(queue)) {
            queue.writeText(content, Charsets.UTF_8)
            part.delete()
        }
    }
}
