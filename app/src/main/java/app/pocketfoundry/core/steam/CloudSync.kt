package app.pocketfoundry.core.steam

import android.util.Log
import app.pocketfoundry.core.steam.CloudSaves.FACTORIO
import app.pocketfoundry.core.steam.CloudSaves.Step
import app.pocketfoundry.core.steam.SteamConnection.Companion.await
import app.pocketfoundry.core.system.Http
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.protobufs.steamclient.Enums.ECloudStoragePersistState
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.FileUploadBlockDetails
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Paths
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Date
import java.util.zip.ZipInputStream

/** Brings saves both ways between [saves] and Factorio's Steam Cloud. Nothing is ever deleted on either side. */
class CloudSync(private val steam: SteamConnection, private val state: SteamState, private val saves: File) {
    enum class Pick { PHONE, STEAM, LATER }

    class Result(val got: List<String>, val sent: List<String>, val later: List<String>)

    /** A phone save on its way up, under [path] in Steam Cloud. [name] keeps the cloud's spelling when it has one. */
    private class Put(val file: File, val path: String, val name: String, val sha: String) {
        val title get() = name.removeSuffix(".zip")
    }

    /**
     * [pick] is asked, on this thread, which side wins for a save changed on both since the last sync.
     * [onProgress] has no fraction for a wait of no known length.
     */
    fun run(pick: (CloudSave) -> Pick, onProgress: (String, Float?) -> Unit): Result {
        onProgress("Checking Steam Cloud", null)
        val list = await(steam.cloud.getAppFileListChange(FACTORIO, 0))
        val cloud = list.files
            .filter { it.persistState == ECloudStoragePersistState.k_ECloudStoragePersistStatePersisted }
            .mapNotNull { file ->
                val prefix = list.pathPrefixes.getOrNull(file.pathPrefixIndex)?.takeIf { file.hasPathPrefixIndex }.orEmpty()
                val path = Paths.get(prefix, file.filename).toString()
                CloudSaves.saveName(path)?.let {
                    CloudSave(it, path, CloudSaves.hex(file.shaFile), file.timestamp.time, file.rawFileSize.toUInt().toLong())
                }
            }
            .groupBy { it.name.lowercase() }.values.map { same -> same.maxBy { it.time } }
        val phone = saves.listFiles().orEmpty().filter { it.isFile && CloudSaves.isSave(it.name) }
            .associateBy { it.name.lowercase() }
        // Where the PC keeps its saves, so a new one lands next to them.
        val folder = cloud.maxByOrNull { it.time }?.let { it.path.dropLast(it.name.length) } ?: CloudSaves.FOLDER

        val get = ArrayList<CloudSave>()
        val put = ArrayList<Put>()
        val later = ArrayList<String>()
        val both = ArrayList<Pair<CloudSave, Put>>()
        for (save in cloud.sortedByDescending { it.time }) {
            val file = phone[save.name.lowercase()]
            val sha = file?.let(::sha)
            when (CloudSaves.step(save.sha, sha, state.synced[save.name])) {
                Step.GET -> get += save
                Step.SAME -> state.synced[save.name] = save.sha
                Step.PUT -> put += Put(file!!, save.path, save.name, sha!!)
                Step.BOTH_CHANGED -> both += save to Put(file!!, save.path, save.name, sha!!)
                Step.DELETED -> {}
            }
        }
        val inCloud = cloud.map { it.name.lowercase() }.toSet()
        for ((key, file) in phone) if (key !in inCloud) {
            val sha = sha(file)
            if (CloudSaves.step(null, sha, state.synced[file.name]) == Step.PUT) put += Put(file, folder + file.name, file.name, sha)
        }
        state.save()
        for ((save, mine) in both) when (pick(save)) {
            Pick.STEAM -> get += save
            Pick.PHONE -> put += mine
            Pick.LATER -> later += save.title
        }

        val sent = upload(put, onProgress)
        val total = get.sumOf { it.size }.coerceAtLeast(1).toFloat()
        var done = 0L
        for (save in get) {
            download(save) { bytes -> onProgress("Downloading ${save.title}", (done + bytes) / total) }
            done += save.size
        }
        return Result(get.map { it.title }, sent.map { it.title }, later)
    }

    /** One batch for all of [puts]: Steam's own client closes every batch it opens, failed or not. */
    private fun upload(puts: List<Put>, onProgress: (String, Float?) -> Unit): List<Put> {
        if (puts.isEmpty()) return puts
        val batch = await(steam.cloud.beginAppUploadBatch(
            appId = FACTORIO, machineName = steam.deviceName, filesToUpload = puts.map { it.path },
            clientId = steam.instance, appBuildId = 0,
        ))
        var ok = false
        try {
            val total = puts.sumOf { it.file.length() }.coerceAtLeast(1).toFloat()
            var done = 0L
            for (put in puts) {
                send(put, batch.batchID) { bytes -> onProgress("Uploading ${put.title}", (done + bytes) / total) }
                done += put.file.length()
                state.synced[put.name] = put.sha
                state.save()
            }
            ok = true
        } finally {
            runCatching {
                await(steam.cloud.completeAppUploadBatch(FACTORIO, batch.batchID, if (ok) EResult.OK else EResult.Fail))
            }.onFailure { Log.w(TAG, "Steam Cloud batch left open", it) }
        }
        return puts
    }

    private fun send(put: Put, batch: Long, onBytes: (Long) -> Unit) {
        val size = put.file.length().toInt()
        val sha = CloudSaves.unhex(put.sha)
        val info = await(steam.cloud.beginFileUpload(
            appId = FACTORIO, fileSize = size, rawFileSize = size, fileSha = sha,
            timestamp = Date(put.file.lastModified()), filename = put.path, uploadBatchId = batch,
        ))
        // Steam has these exact bytes already. Committing them anyway comes back as not committed.
        if (info.blockRequests.isEmpty()) return
        var sent = false
        try {
            RandomAccessFile(put.file, "r").use { file ->
                var done = 0L
                for (block in info.blockRequests) {
                    sendBlock(block, file)
                    done += block.blockLength
                    onBytes(done)
                }
            }
            sent = true
        } finally {
            val committed = runCatching { await(steam.cloud.commitFileUpload(sent, FACTORIO, sha, put.path)) }
            if (sent && committed.getOrNull() != true) {
                throw IOException("Steam didn't keep ${put.file.name}", committed.exceptionOrNull())
            }
        }
    }

    private fun sendBlock(block: FileUploadBlockDetails, file: RandomAccessFile) {
        val url = (if (block.useHttps) "https://" else "http://") + block.urlHost + block.urlPath
        val headers = block.requestHeaders.associate { it.name to it.value }
            .filterKeys { !it.equals("Content-Length", ignoreCase = true) }
            .let { if (it.keys.any { name -> name.equals("Content-Type", ignoreCase = true) }) it
                   else it + ("Content-Type" to "application/octet-stream") }
        val method = if (block.httpMethod == HTTP_POST) "POST" else "PUT"
        // Steam can name the body itself instead of a piece of the file.
        val explicit = block.explicitBodyData.takeIf { it.isNotEmpty() }
        Http.send(url, method, headers, explicit?.size?.toLong() ?: block.blockLength.toLong()) { output ->
            if (explicit != null) return@send output.write(explicit)
            file.seek(block.blockOffset)
            val buffer = ByteArray(1 shl 16)
            var left = block.blockLength
            while (left > 0) {
                val read = file.read(buffer, 0, minOf(buffer.size, left))
                if (read < 0) throw IOException("The save got shorter while it was sent")
                output.write(buffer, 0, read)
                left -= read
            }
        }
    }

    fun download(save: CloudSave, onBytes: (Long) -> Unit = {}) {
        val info = await(steam.cloud.clientFileDownload(FACTORIO, save.path))
        if (info.urlHost.isEmpty()) throw IOException("Steam has no copy of ${save.name} to send")
        val url = (if (info.useHttps) "https://" else "http://") + info.urlHost + info.urlPath
        val part = File(saves, ".steam-download")
        saves.mkdirs()
        try {
            val digest = MessageDigest.getInstance("SHA-1")
            Http.stream(url, 0, info.requestHeaders.associate { it.name to it.value }).first.use { body ->
                // Steam zips a file on its way up when that makes it smaller.
                val raw = if (info.fileSize != info.rawFileSize) unzipped(body) else body
                DigestInputStream(raw, digest).use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(1 shl 16)
                        var written = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                            onBytes(written)
                        }
                    }
                }
            }
            if (CloudSaves.hex(digest.digest()) != save.sha) throw IOException("${save.name} came from Steam damaged")
            part.setLastModified(save.time)
            val target = File(saves, save.name)
            if (!part.renameTo(target)) throw IOException("Couldn't put ${save.name} in the saves folder")
            state.synced[save.name] = save.sha
            state.hashes[save.name] = "${target.length()}:${target.lastModified()}:${save.sha}"
            state.save()
        } finally {
            part.delete()
        }
    }

    private fun unzipped(body: InputStream): InputStream = ZipInputStream(body).also {
        it.nextEntry ?: throw IOException("Steam sent an empty zip")
    }

    private fun sha(file: File): String {
        val key = "${file.length()}:${file.lastModified()}"
        state.hashes[file.name]?.takeIf { it.startsWith("$key:") }?.let { return it.substringAfterLast(':') }
        val digest = MessageDigest.getInstance("SHA-1")
        DigestInputStream(file.inputStream(), digest).use { input -> input.copyTo(NOWHERE, 1 shl 16) }
        return CloudSaves.hex(digest.digest()).also { state.hashes[file.name] = "$key:$it" }
    }

    // OutputStream.nullOutputStream() is Android 13 and later.
    private object NOWHERE : java.io.OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
    }

    private companion object {
        const val TAG = "SteamCloud"
        // Steam's EHTTPMethod. PUT is the one it asks for, and what anything else falls back to.
        const val HTTP_POST = 3
    }
}
