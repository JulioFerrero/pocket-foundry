package app.pocketfoundry.core.steam

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.util.Log
import app.pocketfoundry.core.game.Session
import app.pocketfoundry.core.runtime.Runtime
import app.pocketfoundry.core.saves.Saves
import app.pocketfoundry.core.system.Cancel
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.background
import app.pocketfoundry.core.system.mainHandler
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException

object SteamSync {
    sealed interface Status {
        data object SignedOut : Status
        data object SignInAgain : Status
        data object NotChecked : Status
        class Working(val text: String, val done: Float?, val collectingData: Boolean = false) : Status
        class Synced(val result: CloudSync.Result) : Status
        class Choose(val result: CloudSync.Result) : Status
        class Heavy(val bytes: Long) : Status
        data object Offline : Status
        class Failed(val message: String) : Status
    }

    private class Trip {
        val cancel = Cancel()
        val finished = CountDownLatch(1)
        @Volatile var connection: SteamConnection? = null

        fun stop() {
            cancel.ask()
            connection?.close()
        }
    }

    @Volatile private var trip: Trip? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val waitingForNetwork = AtomicBoolean()
    private val loading = AtomicBoolean()
    private var checkedAt: Long? = null
    private var checkedSaves: List<String>? = null

    var status: Status = Status.NotChecked
        private set(value) {
            field = value
            listeners.forEach { it() }
        }

    val running get() = trip != null

    fun addListener(listener: () -> Unit) = listeners.add(listener)
    fun removeListener(listener: () -> Unit) = listeners.remove(listener)

    fun keepSynced(context: Context) {
        val state = SteamState.loaded ?: return load(context)
        if (state.account == null) {
            if (status != Status.SignedOut && status != Status.SignInAgain && trip == null) status = Status.SignedOut
            return
        }
        if (trip != null || Session.inGame) return
        val since = checkedAt?.let { SystemClock.elapsedRealtime() - it }
        val unfinished = status == Status.Offline || status is Status.Failed
        if (due(since, unfinished) { savesNow(context) != checkedSaves }) sync(context)
    }

    private fun load(context: Context) {
        if (!loading.compareAndSet(false, true)) return
        val app = context.applicationContext
        background("steam-state", { SteamState.of(app) }) { listeners.forEach { it() } }
    }

    internal fun due(sinceMs: Long?, unfinished: Boolean, savesChanged: () -> Boolean) = when {
        sinceMs == null -> true
        unfinished -> sinceMs >= RETRY_MS
        else -> sinceMs >= CHECK_MS || savesChanged()
    }

    fun sync(
        context: Context,
        picks: Map<String, CloudSync.Pick> = emptyMap(),
        anySize: Boolean = false,
        achievementActions: Map<String, AchievementSync.Action> = emptyMap(),
    ) {
        val app = context.applicationContext
        val state = SteamState.of(app)
        val account = state.account ?: return
        if (trip != null || Session.inGame) return
        val now = Trip().also { trip = it }
        val limit = if (anySize || !metered(app)) null else MOBILE_DATA_BYTES
        status = Status.Working("Connecting to Steam", null)
        var told: Pair<String, Int?>? = null
        background("steam-sync", {
            try {
                SteamConnection(now.cancel).also { now.connection = it }.use { steam ->
                    state.account = steam.logOn(account, state.loginId)
                    state.save()
                    val paths = Paths(app)
                    val achievementFiles = CloudSync.AchievementFiles(
                        paths.achievements,
                        paths.achievementsSnapshot,
                        paths.achievementsQueue,
                        paths.gameReadData,
                        paths.achievementsPrototypes,
                    ) { onDump ->
                        AchievementPrototypes.loadOrDump(paths, now.cancel, onDump = {
                            mainHandler.post {
                                if (trip === now) status = Status.Working("Reading achievement definitions", null, collectingData = true)
                            }
                            onDump()
                            Runtime.prepare(app)
                        })
                    }
                    CloudSync(steam, state, paths.saves, now.cancel, paths.gameData, achievementFiles = achievementFiles)
                        .run(picks, limit, { text, done ->
                            val percent = done?.let { (it * 100).toInt() }
                            if (text to percent != told) {
                                told = text to percent
                                mainHandler.post {
                                    if (trip === now) {
                                        val collecting = (status as? Status.Working)?.collectingData == true &&
                                            text == "Reading achievement definitions"
                                        status = Status.Working(text, done, collectingData = collecting)
                                    }
                                }
                            }
                        }, achievementActions).also {
                            state.lastSync = System.currentTimeMillis()
                            state.save()
                        }
                }
            } finally {
                now.finished.countDown()
            }
        }) { result ->
            trip = null
            checkedAt = SystemClock.elapsedRealtime()
            checkedSaves = savesNow(app)
            result.exceptionOrNull()?.takeUnless { now.cancel.asked }?.let { Log.w(TAG, "Steam Cloud sync", it) }
            val ended = if (now.cancel.asked) Status.NotChecked else result.fold(::ended, ::ended)
            if (ended == Status.SignInAgain) {
                state.account = null
                state.save()
            }
            if (ended == Status.Offline) tellWhenOnline(app)
            status = ended
        }
    }

    /** Cancels any running Steam sync or headless Factorio data dump. */
    fun cancel() {
        trip?.stop()
    }

    /** Leaves pending achievements in the unlock queue until the next sync without re-opening the prompt. */
    fun postponeAchievements(result: CloudSync.Result) {
        status = Status.Synced(
            CloudSync.Result(
                result.got,
                result.sent,
                result.later,
                result.achievements,
                pendingAchievements = emptyList(),
                postponedAchievements = result.postponedAchievements + result.pendingAchievements.size,
                achievementWarning = result.achievementWarning,
            )
        )
    }

    fun signedIn(context: Context) {
        checkedAt = null
        status = Status.NotChecked
        sync(context)
    }

    fun signedOut() {
        checkedAt = null
        status = Status.SignedOut
    }

    fun finishWithin(ms: Long) {
        val now = trip ?: return
        if (now.finished.await(ms, TimeUnit.MILLISECONDS)) return
        now.stop()
        now.finished.await(STOPPING_MS, TimeUnit.MILLISECONDS)
    }

    internal fun ended(result: CloudSync.Result): Status =
        if (result.later.any { !it.save.autosave } || result.pendingAchievements.isNotEmpty()) Status.Choose(result)
        else Status.Synced(result)

    internal fun ended(error: Throwable): Status = when {
        error is SteamRefused && error.again -> Status.SignInAgain
        error is CloudSync.TooHeavy -> Status.Heavy(error.bytes)
        error is SteamOffline || error is SocketException || error is SocketTimeoutException ||
            error is UnknownHostException || error is SSLException -> Status.Offline
        else -> Status.Failed((error as? IOException)?.message ?: "The sync stopped on an error. See Logs.")
    }

    private fun savesNow(context: Context): List<String> {
        val paths = Paths(context)
        val saves = Saves.all(paths).map { "${it.name}:${it.length()}:${it.lastModified()}" }
        val blueprints = listOfNotNull(CloudBlueprints.localFile(paths.gameData))
            .map { "${it.name}:${it.length()}:${it.lastModified()}" }
        return saves + blueprints
    }

    private fun metered(context: Context) = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    private fun tellWhenOnline(context: Context) {
        if (!waitingForNetwork.compareAndSet(false, true)) return
        val networks = context.getSystemService(ConnectivityManager::class.java)
        networks.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                networks.unregisterNetworkCallback(this)
                waitingForNetwork.set(false)
                mainHandler.postDelayed({
                    checkedAt = null
                    listeners.forEach { it() }
                }, SETTLING_MS)
            }
        })
    }

    private const val CHECK_MS = 5 * 60_000L
    private const val RETRY_MS = 30_000L
    private const val SETTLING_MS = 2_000L
    private const val STOPPING_MS = 5_000L
    private const val MOBILE_DATA_BYTES = 20_000_000L
}
