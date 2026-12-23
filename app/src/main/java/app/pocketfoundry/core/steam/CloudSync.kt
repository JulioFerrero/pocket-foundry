package app.pocketfoundry.core.steam

import android.util.Log
import app.pocketfoundry.core.steam.CloudSaves.FACTORIO
import app.pocketfoundry.core.steam.CloudSaves.Step
import app.pocketfoundry.core.steam.SteamConnection.Companion.await
import app.pocketfoundry.core.system.Cancel
import app.pocketfoundry.core.system.Http
import app.pocketfoundry.core.system.NativeZstdCodec
import app.pocketfoundry.core.system.ZstdCodec
import com.google.protobuf.ByteString
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.enums.ESteamRealm
import `in`.dragonbra.javasteam.protobufs.steamclient.Enums.ECloudStoragePersistState
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_BeginAppUploadBatch_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_ClientBeginFileUpload_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_ClientCommitFileUpload_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_ClientFileDownload_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_CompleteAppUploadBatch_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_GetAppFileChangelist_Request
import `in`.dragonbra.javasteam.rpc.service.Cloud
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.AppFileChangeList
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.FileDownloadInfo
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.FileUploadBlockDetails
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.FileUploadInfo
import `in`.dragonbra.javasteam.steam.handlers.steamunifiedmessages.callback.ServiceMethodResponse
import `in`.dragonbra.javasteam.types.AsyncJobSingle
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Paths
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Brings saves and global blueprints both ways between this phone and Factorio's Steam Cloud. Nothing is ever deleted on either side. */
class CloudSync(private val steam: SteamConnection, private val state: SteamState, private val saves: File,
                private val cancel: Cancel, private val gameData: File? = null,
                private val zstd: ZstdCodec = NativeZstdCodec,
                private val achievementFiles: AchievementFiles? = null) {
    enum class Pick { PHONE, STEAM, LATER }

    class Conflict(val save: CloudSave, val file: File)

    class AchievementFiles(
        val current: File,
        val snapshot: File,
        val queue: File,
        val gameReadData: File? = null,
        val prototypesCache: File? = null,
        val syncToSteam: Boolean = true,
        val needsInit: Boolean = false,
        val onInitialized: () -> Unit = {},
        val loadPrototypes: (onDump: () -> Unit) -> Map<String, AchievementPrototypes.Prototype>,
    )

    class Result(
        val got: List<String>,
        val sent: List<String>,
        val later: List<Conflict>,
        val achievements: Int = 0,
        val pendingAchievements: List<AchievementSync.Item> = emptyList(),
        val postponedAchievements: Int = 0,
        val achievementWarning: String? = null,
        val clearedAchievements: Int = 0,
        val uploadPhoneAchievements: Boolean = false,
        val achievementNote: String? = null,
    )

    class TooHeavy(val bytes: Long) : IOException("$bytes bytes to move")

    /**
     * A file on its way up, under [path] in Steam Cloud. [name] keeps the cloud's spelling when it has one.
     * For blueprints, [file] is the temporary `.zstd`, [sha] its SHA-1, and [localSha] the uncompressed `.dat` SHA-1.
     */
    private class Put(val file: File, val path: String, val name: String, val sha: String,
                      val localSha: String = sha, val isBlueprint: Boolean = false,
                      val isAchievement: Boolean = false) {
        val title get() = CloudSaves.title(name)
        val isVanillaAchievement get() = isAchievement && !CloudAchievements.isModded(name)
    }

    private val service = steam.unified.createService(Cloud::class.java)

    /**
     * [picks] says, by [CloudSaves.key], which side wins for a file changed on both since the last sync; one it
     * doesn't name stays as it is on both. More than [limit] bytes to move throws [TooHeavy] before any moves.
     * [onProgress] has no fraction for a wait of no known length.
     */
    fun run(
        picks: Map<String, Pick>,
        limit: Long?,
        onProgress: (String, Float?) -> Unit,
        achievementChoice: AchievementSync.Choice = AchievementSync.Choice.NONE,
    ): Result {
        onProgress("Checking Steam Cloud", null)
        val list = AppFileChangeList(call(service.getAppFileChangelist(
            CCloud_GetAppFileChangelist_Request.newBuilder().setAppid(FACTORIO).setSyncedChangeNumber(0).build()
        )).body)
        val persisted = list.files
            .filter { it.persistState == ECloudStoragePersistState.k_ECloudStoragePersistStatePersisted }
            .map { file ->
                val prefix = list.pathPrefixes.getOrNull(file.pathPrefixIndex)?.takeIf { file.hasPathPrefixIndex }.orEmpty()
                val path = Paths.get(prefix, file.filename).toString()
                file to path
            }
        val cloud = persisted
            .mapNotNull { (file, path) ->
                CloudSaves.saveName(path)?.let {
                    CloudSave(it, path, CloudSaves.hex(file.shaFile), file.timestamp.time, file.rawFileSize.toUInt().toLong())
                }
            }
            .groupBy { CloudSaves.key(it.name) }.values.map { same -> same.maxBy { it.time } }
        val cloudBlueprint = persisted
            .mapNotNull { (file, path) ->
                CloudBlueprints.localName(path)?.let {
                    CloudSave(it, path, CloudSaves.hex(file.shaFile), file.timestamp.time, file.rawFileSize.toUInt().toLong())
                }
            }
            .maxByOrNull { it.time }
        val cloudAchievements = persisted
            .mapNotNull { (file, path) ->
                CloudAchievements.localName(path)?.let {
                    CloudSave(it, path, CloudSaves.hex(file.shaFile), file.timestamp.time, file.rawFileSize.toUInt().toLong())
                }
            }
            .groupBy { CloudSaves.key(it.name) }.values.map { same -> same.maxBy { it.time } }
            .associateBy { CloudSaves.key(it.name) }

        saves.listFiles { file -> file.name.startsWith(PART) }?.forEach { it.delete() }
        gameData?.listFiles { file -> file.name.startsWith(PART) || file.name.startsWith(BP_UPLOAD) }?.forEach { it.delete() }
        val phone = saves.listFiles().orEmpty().filter { it.isFile && CloudSaves.isSave(it.name) }
            .associateBy { CloudSaves.key(it.name) }
        // Where the PC keeps its saves, so a new one lands next to them.
        val folder = cloud.maxByOrNull { it.time }?.let { it.path.dropLast(it.name.length) } ?: CloudSaves.FOLDER

        val get = ArrayList<Pair<CloudSave, File>>()
        val put = ArrayList<Put>()
        val toPack = ArrayList<Put>()
        val later = ArrayList<Conflict>()
        val both = ArrayList<Pair<CloudSave, Put>>()
        for (save in cloud.sortedByDescending { it.time }) {
            val key = CloudSaves.key(save.name)
            val file = phone[key]
            val sha = file?.let(::sha)
            when (CloudSaves.step(save.sha, sha, state.synced[key])) {
                Step.GET -> get += save to (file ?: File(saves, save.name))
                Step.SAME -> state.synced[key] = save.sha
                Step.PUT -> put += Put(file!!, save.path, save.name, sha!!)
                Step.BOTH_CHANGED -> both += save to Put(file!!, save.path, save.name, sha!!)
                Step.DELETED -> {}
            }
        }
        val inCloud = cloud.map { CloudSaves.key(it.name) }.toSet()
        for ((key, file) in phone) if (key !in inCloud) {
            val sha = sha(file)
            if (CloudSaves.step(null, sha, state.synced[key]) == Step.PUT) put += Put(file, folder + file.name, file.name, sha)
        }
        if (gameData != null) {
            val file = CloudBlueprints.localFile(gameData)
            if (cloudBlueprint != null || file != null) {
                val key = CloudSaves.key(CloudBlueprints.FILE)
                val phoneSha = file?.let(::sha)
                val setAside = CloudBlueprints.setAside(gameData)?.let(::sha)
                when (CloudBlueprints.step(cloudBlueprint?.sha, phoneSha, state.syncedCloud[key], state.synced[key], setAside)) {
                    Step.GET -> get += cloudBlueprint!! to File(gameData, CloudBlueprints.FILE)
                    Step.SAME -> if (cloudBlueprint != null && phoneSha != null) {
                        state.synced[key] = phoneSha
                        state.syncedCloud[key] = cloudBlueprint.sha
                    }
                    Step.PUT -> toPack += Put(
                        file!!,
                        cloudBlueprint?.path ?: CloudBlueprints.CLOUD,
                        CloudBlueprints.FILE,
                        phoneSha!!,
                        localSha = phoneSha,
                        isBlueprint = true,
                    )
                    Step.BOTH_CHANGED -> both += cloudBlueprint!! to Put(
                        file!!,
                        cloudBlueprint.path,
                        CloudBlueprints.FILE,
                        phoneSha!!,
                        localSha = phoneSha,
                        isBlueprint = true,
                    )
                    Step.DELETED -> {}
                }
            }
            val syncAchievementFiles = achievementFiles?.syncToSteam == true
            val initAchievements = syncAchievementFiles && achievementFiles.needsInit
            if (syncAchievementFiles && !initAchievements) {
                for (fileName in CloudAchievements.FILES) {
                    val key = CloudSaves.key(fileName)
                    val cloudFile = cloudAchievements[key]
                    val localFile = File(gameData, fileName).takeIf { it.isFile }
                    if (cloudFile == null && localFile == null) continue
                    val phoneSha = localFile?.let(::sha)
                    when (CloudSaves.step(cloudFile?.sha, phoneSha, state.synced[key])) {
                        Step.GET -> get += cloudFile!! to File(gameData, fileName)
                        Step.SAME -> if (cloudFile != null) state.synced[key] = cloudFile.sha
                        Step.PUT -> put += Put(
                            localFile!!,
                            cloudFile?.path ?: fileName,
                            fileName,
                            phoneSha!!,
                            localSha = phoneSha,
                            isAchievement = true,
                        )
                        Step.BOTH_CHANGED -> both += cloudFile!! to Put(
                            localFile!!,
                            cloudFile.path,
                            fileName,
                            phoneSha!!,
                            localSha = phoneSha,
                            isAchievement = true,
                        )
                        Step.DELETED -> {}
                    }
                }
            }
        }
        state.save()
        val keepSteams = ArrayList<CloudSave>()
        val keepPhones = ArrayList<Put>()
        var vanillaFromConflict = false
        for ((save, mine) in both) {
            when (picks[CloudSaves.key(save.name)] ?: Pick.LATER) {
                Pick.STEAM -> {
                    get += save to mine.file
                    if (mine.isBlueprint || mine.isAchievement) keepPhones += mine
                }
                Pick.PHONE -> if (mine.isBlueprint) {
                    toPack += mine
                    keepSteams += save
                } else if (mine.isAchievement) {
                    put += mine
                    keepSteams += save
                    if (mine.isVanillaAchievement) vanillaFromConflict = true
                } else {
                    put += mine
                }
                Pick.LATER -> later += Conflict(save, mine.file)
            }
        }

        // When Steam achievements are enabled, hold back vanilla achievements.dat until Steam unlocks succeed.
        val deferVanilla = achievementFiles?.syncToSteam == true
        val vanillaPut = if (deferVanilla) put.firstOrNull { it.isVanillaAchievement } else null
        val vanillaCloudBackup = if (vanillaPut != null) {
            keepSteams.firstOrNull { it.isAchievement && !CloudAchievements.isModded(it.name) }
        } else null
        val initialKeepSteams = if (vanillaCloudBackup != null) keepSteams.filterNot { it === vanillaCloudBackup } else keepSteams

        val tempUploads = ArrayList<File>()
        try {
            if (gameData != null) {
                for (bp in toPack) {
                    onProgress("Packing ${bp.title}", null)
                    val packed = packBlueprint(bp, gameData)
                    tempUploads += packed.file
                    put += packed
                }
            }
            val finalInitialPut = if (vanillaPut != null) put.filterNot { it === vanillaPut } else put
            val bytes = put.sumOf { it.file.length() } + get.sumOf { it.first.size } + keepSteams.sumOf { it.size }
            if (limit != null && bytes > limit) throw TooHeavy(bytes)

            if (gameData != null) {
                for (mine in keepPhones) keepPhone(gameData, mine)
                for (save in initialKeepSteams) {
                    val backup = backupSteam(gameData, save)
                    bring(save, backup) { onProgress("Keeping Steam's ${save.title.lowercase()}", null) }
                }
            }
            val gotTitles = get.map { it.first.title }.toMutableList()
            val sentTitles = upload(finalInitialPut, onProgress).map { it.title }.toMutableList()
            val total = get.sumOf { it.first.size }.coerceAtLeast(1).toFloat()
            var done = 0L
            for ((save, target) in get) {
                download(save, target) { moved -> onProgress("Downloading ${save.title}", (done + moved) / total) }
                done += save.size
            }
            val updatedAchievementsFromCloud = get.any { (save, _) ->
                save.isAchievement && !CloudAchievements.isModded(save.name)
            }
            val achievementsConflicted = later.any { conflict ->
                conflict.save.isAchievement && !CloudAchievements.isModded(conflict.save.name)
            }
            val plan = achievementPlan(
                hasFiles = achievementFiles != null,
                downloadedVanilla = updatedAchievementsFromCloud,
                conflictedVanilla = achievementsConflicted,
                syncToSteam = achievementFiles?.syncToSteam == true,
                needsInit = achievementFiles?.needsInit == true,
                discarding = achievementChoice == AchievementSync.Choice.DISCARD,
                postponing = achievementChoice == AchievementSync.Choice.POSTPONE,
            )
            var uploadPhoneAchievements = false
            val synced = when (plan) {
                AchievementPlan.SKIP -> AchievementSync.Outcome(0)
                AchievementPlan.INIT_FROM_CLOUD -> {
                    val files = achievementFiles!!
                    if (gameData == null) {
                        AchievementSync.Outcome(0, warning = "Couldn't find Factorio's data folder to initialize achievements.")
                    } else {
                        val warnings = ArrayList<String>()
                        var downloadedAny = false
                        var backedUpAny = false
                        for (fileName in CloudAchievements.FILES) {
                            val key = CloudSaves.key(fileName)
                            val cloudFile = cloudAchievements[key]
                            val localFile = File(gameData, fileName)
                            if (cloudFile != null) {
                                if (localFile.isFile) {
                                    CloudAchievements.keep(gameData, localFile)
                                    backedUpAny = true
                                }
                                download(cloudFile, localFile) { onProgress("Downloading ${cloudFile.title}", null) }
                                gotTitles += cloudFile.title
                                downloadedAny = true
                            } else {
                                val hadLocal = localFile.isFile
                                val outcome = discardWithoutCloud(gameData, localFile)
                                if (hadLocal && outcome.warning == null) backedUpAny = true
                                outcome.warning?.let { warnings += it }
                                state.synced.remove(key)
                                state.hashes.remove(key)
                            }
                        }
                        state.save()
                        val reset = AchievementQueue.resetToCurrent(files.current, files.snapshot, files.queue)
                        reset.warning?.let { warnings += it }
                        val warning = warnings.takeIf { it.isNotEmpty() }?.joinToString(" ")
                        if (warning == null) files.onInitialized()
                        val note = when {
                            warning != null -> null
                            downloadedAny -> "Initialized achievements from Steam Cloud."
                            backedUpAny -> "No achievements in Steam Cloud; started empty (local copy backed up)."
                            else -> "No achievements in Steam Cloud; started empty."
                        }
                        AchievementSync.Outcome(0, warning = warning, cleared = reset.cleared, note = note)
                    }
                }
                AchievementPlan.DISCARD_FROM_CLOUD -> {
                    val files = achievementFiles!!
                    val cloudAch = cloudAchievements[CloudSaves.key(CloudAchievements.FILE)]
                    if (cloudAch != null && gameData != null) {
                        if (files.current.isFile) CloudAchievements.keep(gameData, files.current)
                        val target = File(gameData, CloudAchievements.FILE)
                        download(cloudAch, target) { onProgress("Restoring ${cloudAch.title}", null) }
                        gotTitles += cloudAch.title
                        val reset = AchievementQueue.resetToCurrent(files.current, files.snapshot, files.queue)
                        AchievementSync.Outcome(0, warning = reset.warning, cleared = reset.cleared)
                    } else {
                        discardWithoutCloud(gameData, files.current, files.snapshot, files.queue)
                    }
                }
                AchievementPlan.RESET_FROM_CLOUD -> {
                    val reset = AchievementQueue.resetToCurrent(
                        achievementFiles!!.current,
                        achievementFiles.snapshot,
                        achievementFiles.queue,
                    )
                    AchievementSync.Outcome(0, warning = reset.warning, cleared = reset.cleared)
                }
                AchievementPlan.SYNC_TO_STEAM -> {
                    cancel.check()
                    onProgress("Checking achievements", null)
                    val outcome = AchievementSync.sync(
                        achievementFiles!!.current,
                        achievementFiles.snapshot,
                        achievementFiles.queue,
                        { achievementFiles.loadPrototypes { onProgress("Reading achievement definitions", null) } },
                        steam,
                        cancel,
                        achievementChoice,
                        achievementFiles.gameReadData,
                        achievementFiles.prototypesCache,
                    )
                    if (vanillaPut != null && outcome.readyToUploadFile) {
                        if (gameData != null && vanillaCloudBackup != null) {
                            val backup = backupSteam(gameData, vanillaCloudBackup)
                            bring(vanillaCloudBackup, backup) {
                                onProgress("Keeping Steam's ${vanillaCloudBackup.title.lowercase()}", null)
                            }
                        }
                        sentTitles += upload(listOf(vanillaPut), onProgress).map { it.title }
                    } else if (vanillaPut != null && vanillaFromConflict) {
                        uploadPhoneAchievements = true
                    }
                    outcome
                }
            }
            return Result(
                gotTitles,
                sentTitles,
                later,
                synced.sent,
                synced.pending,
                synced.postponed,
                synced.warning,
                synced.cleared,
                uploadPhoneAchievements,
                synced.note,
            )
        } finally {
            tempUploads.forEach { it.delete() }
        }
    }

    private fun keepPhone(gameData: File, mine: Put) {
        if (mine.isBlueprint) CloudBlueprints.keep(gameData, mine.file)
        else if (mine.isAchievement) CloudAchievements.keep(gameData, mine.file)
    }

    private fun backupSteam(gameData: File, save: CloudSave): File =
        if (save.isBlueprint) CloudBlueprints.backup(gameData, CloudBlueprints.STEAM, save.time)
        else CloudAchievements.backup(gameData, save.name, CloudAchievements.STEAM, save.time)

    private fun packBlueprint(bp: Put, dir: File): Put {
        dir.mkdirs()
        val temp = File.createTempFile(BP_UPLOAD, ".zstd", dir)
        try {
            val digest = MessageDigest.getInstance("SHA-1")
            DigestOutputStream(temp.outputStream(), digest).use { out ->
                zstd.compress(out, bp.file.length()).use { compressed ->
                    bp.file.inputStream().use { input ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            cancel.check()
                            val read = input.read(buffer)
                            if (read < 0) break
                            compressed.write(buffer, 0, read)
                        }
                    }
                }
            }
            temp.setLastModified(bp.file.lastModified())
            return Put(temp, bp.path, bp.name, CloudSaves.hex(digest.digest()), localSha = bp.localSha, isBlueprint = true)
        } catch (e: Throwable) {
            temp.delete()
            throw e
        }
    }

    /** One batch for all of [puts]: Steam's own client closes every batch it opens, failed or not. */
    private fun upload(puts: List<Put>, onProgress: (String, Float?) -> Unit): List<Put> {
        if (puts.isEmpty()) return puts
        val batch = call(service.beginAppUploadBatch(CCloud_BeginAppUploadBatch_Request.newBuilder()
            .setAppid(FACTORIO).setMachineName(steam.deviceName).addAllFilesToUpload(puts.map { it.path })
            .setClientId(steam.instance).setAppBuildId(0).build())).body.batchId
        var ok = false
        try {
            val total = puts.sumOf { it.file.length() }.coerceAtLeast(1).toFloat()
            var done = 0L
            for (put in puts) {
                send(put, batch) { bytes -> onProgress("Uploading ${put.title}", (done + bytes) / total) }
                done += put.file.length()
                val key = CloudSaves.key(put.name)
                state.synced[key] = put.localSha
                if (put.isBlueprint) state.syncedCloud[key] = put.sha
                state.save()
            }
            ok = true
        } finally {
            runCatching {
                call(service.completeAppUploadBatchBlocking(CCloud_CompleteAppUploadBatch_Request.newBuilder()
                    .setAppid(FACTORIO).setBatchId(batch).setBatchEresult((if (ok) EResult.OK else EResult.Fail).code())
                    .build()))
            }.onFailure { Log.w(TAG, "Steam Cloud batch left open", it) }
        }
        return puts
    }

    private fun send(put: Put, batch: Long, onBytes: (Long) -> Unit) {
        val size = put.file.length().toInt()
        val sha = CloudSaves.unhex(put.sha)
        val info = FileUploadInfo(call(service.clientBeginFileUpload(CCloud_ClientBeginFileUpload_Request.newBuilder()
            .setAppid(FACTORIO).setFileSize(size).setRawFileSize(size).setFileSha(ByteString.copyFrom(sha))
            .setTimeStamp(put.file.lastModified() / 1000).setFilename(put.path).setPlatformsToSync(-1)
            .setCellId(steam.cellId).setCanEncrypt(false).setIsSharedFile(false).setUploadBatchId(batch)
            .build())).body)
        // Steam has these exact bytes already. Committing them anyway comes back as not committed.
        if (info.blockRequests.isEmpty()) return
        var sent = false
        try {
            if (info.encryptFile) throw IOException("Steam asked for ${put.file.name} encrypted, which Pocket Foundry can't do")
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
            val committed = runCatching {
                call(service.clientCommitFileUpload(CCloud_ClientCommitFileUpload_Request.newBuilder()
                    .setTransferSucceeded(sent).setAppid(FACTORIO).setFileSha(ByteString.copyFrom(sha))
                    .setFilename(put.path).build())).body.fileCommitted
            }
            if (sent && committed.getOrNull() != true) {
                throw IOException("Steam didn't keep ${put.name}", committed.exceptionOrNull())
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
        Http.send(url, method, headers, explicit?.size?.toLong() ?: block.blockLength.toLong(), cancel) { output ->
            if (explicit != null) return@send output.write(explicit)
            file.seek(block.blockOffset)
            val buffer = ByteArray(1 shl 16)
            var left = block.blockLength
            while (left > 0) {
                cancel.check()
                val read = file.read(buffer, 0, minOf(buffer.size, left))
                if (read < 0) throw IOException("The file got shorter while it was sent")
                output.write(buffer, 0, read)
                left -= read
            }
        }
    }

    private fun download(save: CloudSave, target: File, onBytes: (Long) -> Unit) {
        val localSha = bring(save, target, onBytes)
        val key = CloudSaves.key(save.name)
        state.synced[key] = localSha
        if (save.isBlueprint) state.syncedCloud[key] = save.sha
        state.hashes[key] = "${target.length()}:${target.lastModified()}:$localSha"
        state.save()
    }

    /** Puts Steam's copy at [target], unpacked, and gives its SHA-1 there. */
    private fun bring(save: CloudSave, target: File, onBytes: (Long) -> Unit): String {
        val info = FileDownloadInfo(call(service.clientFileDownload(CCloud_ClientFileDownload_Request.newBuilder()
            .setAppid(FACTORIO).setFilename(save.path).setRealm(ESteamRealm.SteamGlobal.code()).build())).body)
        if (info.encrypted) throw IOException("Steam keeps ${save.title} encrypted, which Pocket Foundry can't read")
        if (info.urlHost.isEmpty()) throw IOException("Steam has no copy of ${save.title} to send")
        val url = (if (info.useHttps) "https://" else "http://") + info.urlHost + info.urlPath
        val dir = target.parentFile!!.apply { mkdirs() }
        val part = File.createTempFile(PART, null, dir)
        var unpacked: File? = null
        try {
            val digest = MessageDigest.getInstance("SHA-1")
            Http.stream(url, 0, info.requestHeaders.associate { it.name to it.value }, cancel).first.use { body ->
                // Steam zips a file on its way up when that makes it smaller.
                val raw = if (info.fileSize != info.rawFileSize) unzipped(body) else body
                DigestInputStream(raw, digest).use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(1 shl 16)
                        var written = 0L
                        while (true) {
                            cancel.check()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                            onBytes(written)
                        }
                    }
                }
            }
            if (CloudSaves.hex(digest.digest()) != save.sha) throw IOException("${save.title} came from Steam damaged")
            val (ready, localSha) = if (save.isBlueprint) {
                val dat = File.createTempFile(PART, ".dat", dir).also { unpacked = it }
                unpackBlueprint(part, dat, save.title)
            } else {
                part to save.sha
            }
            ready.setLastModified(save.time)
            cancel.check()
            val where = if (save.isGameFile) "Factorio's folder" else "the saves folder"
            if (!ready.renameTo(target)) throw IOException("Couldn't put ${save.title} in $where")
            return localSha
        } finally {
            part.delete()
            unpacked?.delete()
        }
    }

    private fun unpackBlueprint(packed: File, target: File, title: String): Pair<File, String> = try {
        val digest = MessageDigest.getInstance("SHA-1")
        zstd.decompress(packed.inputStream()).use { input ->
            DigestOutputStream(target.outputStream(), digest).use { output ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    cancel.check()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
            }
        }
        target to CloudSaves.hex(digest.digest())
    } catch (e: IOException) {
        throw IOException("Couldn't unpack $title from Steam Cloud: ${e.message}", e)
    }

    private fun <R : ServiceMethodResponse<*>> call(job: AsyncJobSingle<R>): R {
        val response = await(job.toFuture())
        if (response.result != EResult.OK) throw IOException("Steam Cloud said ${response.result}")
        return response
    }

    private fun unzipped(body: InputStream): InputStream = ZipInputStream(body).also {
        it.nextEntry ?: throw IOException("Steam sent an empty zip")
    }

    private fun sha(file: File): String {
        val key = "${file.length()}:${file.lastModified()}"
        state.hashes[CloudSaves.key(file.name)]?.takeIf { it.startsWith("$key:") }?.let { return it.substringAfterLast(':') }
        val digest = MessageDigest.getInstance("SHA-1")
        DigestInputStream(file.inputStream(), digest).use { input -> input.copyTo(NOWHERE, 1 shl 16) }
        return CloudSaves.hex(digest.digest()).also { state.hashes[CloudSaves.key(file.name)] = "$key:$it" }
    }

    // OutputStream.nullOutputStream() is Android 13 and later.
    private object NOWHERE : java.io.OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
    }

    internal enum class AchievementPlan { SKIP, INIT_FROM_CLOUD, DISCARD_FROM_CLOUD, RESET_FROM_CLOUD, SYNC_TO_STEAM }

    internal companion object {
        const val TAG = "SteamCloud"
        const val PART = ".steam-download"
        const val BP_UPLOAD = ".steam-upload"
        // Steam's EHTTPMethod. PUT is the one it asks for, and what anything else falls back to.
        const val HTTP_POST = 3

        fun achievementPlan(
            hasFiles: Boolean,
            downloadedVanilla: Boolean,
            conflictedVanilla: Boolean,
            syncToSteam: Boolean,
            needsInit: Boolean = false,
            discarding: Boolean = false,
            postponing: Boolean = false,
        ): AchievementPlan = when {
            !hasFiles || !syncToSteam -> AchievementPlan.SKIP
            needsInit -> AchievementPlan.INIT_FROM_CLOUD
            downloadedVanilla -> AchievementPlan.RESET_FROM_CLOUD
            discarding -> AchievementPlan.DISCARD_FROM_CLOUD
            conflictedVanilla -> AchievementPlan.SKIP
            postponing -> AchievementPlan.SKIP
            else -> AchievementPlan.SYNC_TO_STEAM
        }

        internal fun discardWithoutCloud(
            gameData: File?,
            current: File,
            snapshot: File? = null,
            queue: File? = null,
            deleteLocal: (File) -> Boolean = File::delete,
        ): AchievementSync.Outcome {
            var deleteWarning: String? = null
            var removed = false
            if (current.isFile) {
                if (gameData != null) CloudAchievements.keep(gameData, current)
                if (deleteLocal(current)) {
                    removed = true
                } else {
                    deleteWarning = "Couldn't remove local ${current.name} after discarding."
                }
            }
            val reset = if (snapshot != null && queue != null) {
                AchievementQueue.resetToCurrent(current, snapshot, queue)
            } else {
                AchievementQueue.ResetResult(0)
            }
            val note = when {
                deleteWarning != null -> null
                removed -> "No ${current.name} in Steam Cloud; backed up and removed local copy."
                else -> "No ${current.name} in Steam Cloud to restore from."
            }
            val warning = listOfNotNull(deleteWarning, reset.warning).takeIf { it.isNotEmpty() }?.joinToString(" ")
            return AchievementSync.Outcome(0, warning = warning, cleared = reset.cleared, note = note)
        }
    }
}
