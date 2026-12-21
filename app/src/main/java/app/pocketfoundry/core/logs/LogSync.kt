package app.pocketfoundry.core.logs

import app.pocketfoundry.core.system.Paths
import java.io.RandomAccessFile

internal class LogSync(paths: Paths) {
    private val files = listOf(paths.gameLog, paths.screenLog, paths.x11Log, paths.wmLog)
    private val synced = LongArray(files.size) { -1 }

    fun sync() {
        files.forEachIndexed { i, file ->
            val length = file.length()
            if (length == synced[i] || !file.exists()) return@forEachIndexed
            runCatching { RandomAccessFile(file, "r").use { it.fd.sync() } }.onSuccess { synced[i] = length }
        }
    }
}
