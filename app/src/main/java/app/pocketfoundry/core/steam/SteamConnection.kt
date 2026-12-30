package app.pocketfoundry.core.steam

import android.os.Build
import app.pocketfoundry.core.system.Cancel
import `in`.dragonbra.javasteam.base.ClientMsgProtobuf
import `in`.dragonbra.javasteam.enums.EMsg
import `in`.dragonbra.javasteam.enums.EPersonaState
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesAuthSteamclient.CAuthentication_Token_Revoke_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesAuthSteamclient.EAuthTokenRevokeAction
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserver.CMsgClientGamesPlayed
import `in`.dragonbra.javasteam.rpc.service.Authentication
import `in`.dragonbra.javasteam.steam.authentication.AuthSessionDetails
import `in`.dragonbra.javasteam.steam.authentication.AuthenticationException
import `in`.dragonbra.javasteam.steam.authentication.IAuthenticator
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.SteamCloud
import `in`.dragonbra.javasteam.steam.handlers.steamfriends.SteamFriends
import `in`.dragonbra.javasteam.steam.handlers.steamunifiedmessages.SteamUnifiedMessages
import `in`.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuserstats.SteamUserStats
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackMsg
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback
import `in`.dragonbra.javasteam.types.SteamID
import `in`.dragonbra.javasteam.types.GameID
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/** Steam Guard's questions, answered on the screen. */
interface SteamGuard {
    /** A code from the Steam app, or from the email to [email]. */
    fun code(email: String?, wrong: Boolean): CompletableFuture<String>
    fun approveInApp()
}

/** Steam turned the sign-in down: [again] when only a new sign-in fixes it. */
class SteamRefused(val result: EResult) : IOException("Steam said $result") {
    val again get() = result in AGAIN

    private companion object {
        val AGAIN = setOf(EResult.InvalidPassword, EResult.AccessDenied, EResult.Expired, EResult.Revoked,
                          EResult.InvalidSignature, EResult.AccountLogonDenied, EResult.InvalidLoginAuthCode,
                          EResult.ExpiredLoginAuthCode, EResult.TwoFactorCodeMismatch, EResult.RequirePasswordReEntry)
    }
}

class SteamOffline(message: String) : IOException(message)

/** One trip to Steam, the way its own client talks: connect, sign in, use it, close. */
class SteamConnection(cancel: Cancel? = null) : Closeable {
    private val client = SteamClient()
    private val callbacks = CallbackManager(client)
    private val connected = CompletableFuture<Unit>()
    private val loggedOn = CompletableFuture<LoggedOnCallback>()
    val closed = CompletableFuture<Unit>()
    @Volatile private var open = true

    init {
        cancel?.check()
        client.addHandler(UserStatsWriter())
        callbacks.subscribe(ConnectedCallback::class.java) { connected.complete(Unit) }
        callbacks.subscribe(LoggedOnCallback::class.java) { loggedOn.complete(it) }
        callbacks.subscribe(DisconnectedCallback::class.java) { lost() }
        thread(name = "pocketfoundry-steam", isDaemon = true) {
            try {
                while (open) callbacks.runWaitCallbacks(500)
            } catch (e: CancellationException) {
                if (open) throw e
            }
        }
        client.connect()
        cancel?.onAsk(::close)
        try {
            await(connected)
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    /** The password goes to Steam alone; what comes back signs in from now on. */
    fun signIn(name: String, password: String, guardData: String?, guard: SteamGuard): Pair<SteamState.Account, String?> {
        val details = AuthSessionDetails().apply {
            username = name
            this.password = password
            this.guardData = guardData
            persistentSession = true
            deviceFriendlyName = deviceName
            authenticator = object : IAuthenticator {
                override fun getDeviceCode(previousCodeWasIncorrect: Boolean) = guard.code(null, previousCodeWasIncorrect)
                override fun getEmailCode(email: String?, previousCodeWasIncorrect: Boolean) =
                    guard.code(email.orEmpty(), previousCodeWasIncorrect)
                override fun acceptDeviceConfirmation(): CompletableFuture<Boolean> {
                    guard.approveInApp()
                    return CompletableFuture.completedFuture(true)
                }
            }
        }
        val session = await(client.authentication.beginAuthSessionViaCredentials(details))
        // Waits on the player: an approval in the Steam app, or a code.
        val result = await(session.pollingWaitForResult(), APPROVAL_SECONDS)
        return SteamState.Account(result.accountName, result.refreshToken) to result.newGuardData
    }

    /** Signs in with [account]'s token, and hands back the account with a renewed one when Steam gives it. */
    fun logOn(account: SteamState.Account, loginId: Int, renew: Boolean = true): SteamState.Account {
        client.getHandler(SteamUser::class.java)!!.logOn(LogOnDetails().apply {
            username = account.name
            accessToken = account.token
            shouldRememberPassword = true
            loginID = loginId
        })
        val result = await(loggedOn)
        if (result.result != EResult.OK) throw SteamRefused(result.result)
        if (!renew) return account
        val renewed = runCatching {
            await(client.authentication.generateAccessTokenForApp(result.clientSteamID!!, account.token, true)).refreshToken
        }.getOrNull()
        return if (renewed.isNullOrEmpty() || renewed == account.token) account
        else SteamState.Account(account.name, renewed)
    }

    /** Steam stops taking [account]'s token, from this phone or anywhere it was copied to. */
    fun revoke(account: SteamState.Account, loginId: Int) {
        logOn(account, loginId, renew = false)
        val auth = unified.createService(Authentication::class.java)
        val request = CAuthentication_Token_Revoke_Request.newBuilder()
            .setToken(account.token)
            .setRevokeAction(EAuthTokenRevokeAction.k_EAuthTokenRevokePermanent)
        val response = await(auth.revokeToken(request.build()).toFuture())
        if (response.result != EResult.OK) throw SteamRefused(response.result)
    }

    val cloud: SteamCloud get() = client.getHandler(SteamCloud::class.java)!!

    val friends: SteamFriends get() = client.getHandler(SteamFriends::class.java)!!

    val user: SteamUser get() = client.getHandler(SteamUser::class.java)!!

    val unified: SteamUnifiedMessages get() = client.getHandler(SteamUnifiedMessages::class.java)!!

    val userStats: SteamUserStats get() = client.getHandler(SteamUserStats::class.java)!!

    val userStatsWriter: UserStatsWriter get() = client.getHandler(UserStatsWriter::class.java)!!

    val steamId: SteamID? get() = runCatching { loggedOn.getNow(null) }.getOrNull()?.clientSteamID

    val cellId: Int get() = client.cellID ?: 0

    /** This sign-in's own number, once signed in. */
    val instance: Long get() = runCatching { loggedOn.getNow(null) }.getOrNull()?.clientInstanceId ?: 0L

    val deviceName get() = "Pocket Foundry on ${Build.MODEL}"

    fun <T : CallbackMsg> on(type: Class<T>, handler: (T) -> Unit) {
        callbacks.subscribe(type) { if (open) handler(it) }
    }

    fun setOnline() {
        friends.setPersonaState(EPersonaState.Online)
    }

    /** Tells Steam which game this session is playing, or clears the list when [appId] is null. */
    fun setGamePlaying(appId: Int?) {
        val request = ClientMsgProtobuf<CMsgClientGamesPlayed.Builder>(
            CMsgClientGamesPlayed::class.java,
            EMsg.ClientGamesPlayed
        )
        if (appId != null) {
            request.body.addGamesPlayed(
                CMsgClientGamesPlayed.GamePlayed.newBuilder().setGameId(GameID(appId).toUInt64())
            )
        }
        client.send(request)
    }

    fun logOff() {
        runCatching { user.logOff() }
    }

    override fun close() {
        open = false
        lost()
        runCatching { client.close() }
    }

    private fun lost() {
        val lost = SteamOffline("Steam closed the connection")
        connected.completeExceptionally(lost)
        loggedOn.completeExceptionally(lost)
        closed.complete(Unit)
    }

    companion object {
        private const val TIMEOUT_SECONDS = 30L
        private const val APPROVAL_SECONDS = 600L

        fun <T> await(future: CompletableFuture<T>, seconds: Long = TIMEOUT_SECONDS): T = try {
            future.get(seconds, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            throw SteamOffline("Steam didn't answer in $seconds seconds")
        } catch (e: CancellationException) {
            throw SteamOffline("Steam closed the connection")
        } catch (e: ExecutionException) {
            when (val cause = e.cause) {
                is AuthenticationException -> throw SteamRefused(cause.result ?: EResult.Fail)
                is IOException -> throw cause
                else -> throw IOException(cause?.message ?: "Steam's answer broke off", cause)
            }
        }
    }
}
