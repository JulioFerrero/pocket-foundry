package app.pocketfoundry.core.steam

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.random.Random

/** Keeps a secret unreadable outside this app on this phone. */
interface Vault {
    fun seal(secret: String): String
    /** Null when the key is gone: a new install, or Android dropped it. */
    fun open(sealed: String): String?
}

/** AES-GCM with a key in Android's keystore, which never hands the key out: a copied steam.json is no use. */
object Keystore : Vault {
    private const val ALIAS = "steam-sign-in"
    private const val IV = 12

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                     .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                     .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                     .setKeySize(256)
                     .build())
            generateKey()
        }
    }

    override fun seal(secret: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(secret.toByteArray()), Base64.NO_WRAP)
    }

    override fun open(sealed: String): String? = runCatching {
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV))
        String(cipher.doFinal(bytes, IV, bytes.size - IV))
    }.getOrNull()
}

/** The Steam sign-in and what the last sync left on both sides. */
class SteamState(private val file: File, private val vault: Vault = Keystore) {
    class Account(val name: String, val token: String)

    private val lock = Any()

    @Volatile var lastAccount: String? = null
        private set
    @Volatile var account: Account? = null
        set(value) {
            field = value
            if (value != null) lastAccount = value.name
        }
    /** Steam ends any other session signed in with the same id: the PC's included. */
    var loginId = 0
        private set
    val presenceLoginId get() = loginId + 1
    var lastSync = 0L
    /** Each save's, achievement file's, or blueprint library's local .dat SHA-1 when the phone and Steam last held the same file. */
    val synced = HashMap<String, String>()
    /** Each blueprint library's cloud (.zstd) SHA-1 when the phone and Steam last held the same file. */
    val syncedCloud = HashMap<String, String>()
    /** SHA-1s of the phone's saves, blueprint files, and achievement files, by name, size and time: a save is tens of MB. */
    val hashes = HashMap<String, String>()
    private val guards = HashMap<String, String>()

    init {
        val json = runCatching { JSONObject(file.readText()) }.getOrNull()
        if (json != null) {
            json.optJSONObject("guards")?.let { g ->
                g.keys().forEach { name ->
                    vault.open(g.getString(name))?.let { guards[name.lowercase(Locale.ROOT)] = it }
                }
            }
            val accountJson = json.optJSONObject("account")
            val savedAccountName = accountJson?.optString("name")?.ifEmpty { null }
            account = accountJson?.let {
                val name = it.getString("name")
                it.optString("guard").ifEmpty { null }?.let(vault::open)?.let { guard -> keepGuard(name, guard) }
                Account(name, vault.open(it.optString("token")) ?: return@let null)
            }
            lastAccount = account?.name ?: json.optString("lastAccount").ifEmpty { null } ?: savedAccountName
            loginId = json.optInt("loginId")
            lastSync = json.optLong("lastSync")
            load(synced, json.optJSONObject("synced"))
            load(syncedCloud, json.optJSONObject("syncedCloud"))
            load(hashes, json.optJSONObject("hashes"))
        }
        if (loginId == 0) loginId = Random.nextInt(1, Int.MAX_VALUE)
    }

    private fun load(into: HashMap<String, String>, json: JSONObject?) {
        val clashes = HashSet<String>()
        json?.keys()?.forEach { name ->
            val key = CloudSaves.key(name)
            val value = json.getString(name)
            into.put(key, value)?.takeIf { it != value }?.let { clashes += key }
        }
        into.keys -= clashes
    }

    fun guard(name: String): String? = synchronized(lock) { guards[name.lowercase(Locale.ROOT)] }

    fun keepGuard(name: String, guard: String) = synchronized(lock) {
        guards[name.lowercase(Locale.ROOT)] = guard
    }

    fun save() = synchronized(lock) {
        val json = JSONObject()
            .put("loginId", loginId)
            .put("lastSync", lastSync)
            .put("synced", JSONObject(synced as Map<*, *>))
            .put("syncedCloud", JSONObject(syncedCloud as Map<*, *>))
            .put("hashes", JSONObject(hashes as Map<*, *>))
            .put("guards", JSONObject(guards.mapValues { vault.seal(it.value) }))
        lastAccount?.let { json.put("lastAccount", it) }
        account?.let { json.put("account", JSONObject().put("name", it.name).put("token", vault.seal(it.token))) }
        val part = File(file.path + ".part")
        part.writeText(json.toString())
        part.renameTo(file)
    }

    /**
     * Records a signed-in [account] and optional [guard]. When switching from a different previous account
     * (including after `SignInAgain`), clears the previous account's sync history and guard tokens, invokes
     * [onSwitch] before publishing the new [account], and returns `true`.
     */
    fun signIn(account: Account, guard: String? = null, onSwitch: () -> Unit = {}): Boolean = synchronized(lock) {
        val switched = lastAccount != null && !lastAccount.equals(account.name, ignoreCase = true)
        if (switched) {
            lastSync = 0
            synced.clear()
            syncedCloud.clear()
            guards.clear()
            onSwitch()
        }
        this.account = account
        guard?.let { guards[account.name.lowercase(Locale.ROOT)] = it }
        save()
        switched
    }

    /** Another account's saves are another history. */
    fun signOut() = synchronized(lock) {
        account = null
        lastAccount = null
        lastSync = 0
        synced.clear()
        syncedCloud.clear()
        hashes.clear()
        guards.clear()
        save()
    }

    companion object {
        @Volatile private var shared: SteamState? = null

        // Out of Android's backups, which couldn't open it anyway: the key stays on the phone.
        val loaded get() = shared

        fun of(context: Context) = shared ?: synchronized(this) {
            shared ?: SteamState(File(context.noBackupFilesDir, "steam.json")).also { shared = it }
        }
    }
}
