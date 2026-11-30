package app.pocketfoundry.core.drivers

import android.content.Context
import android.os.Build
import android.util.Log
import app.pocketfoundry.core.system.Http
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.objects
import app.pocketfoundry.core.system.strings
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object Catalog {
    enum class Kind { VULKAN, OPENGL, CPU, GLES }

    class Setting(val id: String, val label: String, val about: String, val env: Map<String, String>)

    /** An older app would pass the X server's settings (TERMUX_X11_*, Session) to the game instead. */
    internal val APP_SETTINGS = mapOf(
        // Termux:X11 copies each frame of a driver whose buffers it imported: 48 FPS at 3168x1440 on the vivo, 60
        // shown directly. Upstream says "it does not work fine with turnip", from before the app's Mesa waited for a
        // frame before presenting it. Untested on other phones.
        "turnip" to listOf(Setting("flip", "Show frames directly",
                                   "Faster at high resolutions: the screen shows the game's frames itself instead of " +
                                   "copying each one. Turn it off if the screen flashes.",
                                   mapOf("TERMUX_X11_FORCE_FLIP" to "1"))),
    )

    class Test(val phone: String, val gpu: String, val android: Int?, val result: String, val fps: String?)

    class Entry(val json: JSONObject) {
        val id: String = json.getString("id")
        val name: String = json.getString("name")
        val kind = Kind.valueOf(json.getString("kind").uppercase())
        val about = json.optString("about")
        val madeBy = json.optString("madeBy")
        val priority = json.optInt("priority", 100)
        val forGpus = json.optString("for")
        val gpus = json.optJSONArray("gpus")?.strings().orEmpty()
        val family = json.optJSONObject("family")?.optString("name").orEmpty()
        val familyGpus = json.optJSONObject("family")?.optJSONArray("gpus")?.strings().orEmpty()
        val androidMin = json.optJSONObject("android")?.optInt("min") ?: 0
        val env = json.optJSONObject("env").toMap()
        val settings = json.optJSONArray("settings")?.objects().orEmpty().map {
            Setting(it.getString("id"), it.getString("label"), it.optString("about"), it.optJSONObject("env").toMap())
        }.let { listed -> listed + APP_SETTINGS[id].orEmpty().filter { own -> listed.none { it.id == own.id } } }
        val testing = json.optBoolean("testing")
        val tested = json.optJSONArray("tested")?.objects().orEmpty().map {
            Test(it.getString("phone"), it.optString("gpu"), it.optInt("android").takeIf { a -> a > 0 },
                 it.optString("result"), it.optString("fps").ifEmpty { null })
        }
        val version = json.optString("version")
        val mesa = json.optString("mesa")
        val source = json.optString("source")
        val updated = json.optString("updated")
        val url: String = json.getJSONObject("file").getString("url")
        val sha256: String = json.getJSONObject("file").getString("sha256")
        val size = json.getJSONObject("file").optLong("size")
    }

    class Fix(val id: String, val name: String, val drivers: List<String>, val gpus: List<String>, val androidMin: Int,
              val env: Map<String, String>)

    class Contents(val drivers: List<Entry>, val fixes: List<Fix>) {
        fun find(id: String) = drivers.firstOrNull { it.id == id }
    }

    private const val RELEASE = "https://github.com/JulioFerrero/pocket-foundry-drivers/releases/download/catalog"
    internal const val KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE89VvMl3NpuWlOXjxOXHsT4xAOi7kYZOaKzrOQBFYpR8NTCA/" +
        "UiXqSJLcqjH7bFcwUEU3oXRK2wE310agm1oubg=="

    @Volatile private var contents: Contents? = null

    @Volatile var status: String? = null
        private set

    val fetched get() = status?.startsWith(FETCHED) == true

    fun get(context: Context): Contents = contents ?: read(Paths(context)).also { contents = it }

    private fun read(paths: Paths): Contents = try {
        if (paths.catalog.exists()) parse(paths.catalog.readText()) else Contents(emptyList(), emptyList())
    } catch (e: Exception) {
        Log.w(TAG, "The saved driver catalog is unreadable", e)
        Contents(emptyList(), emptyList())
    }

    fun refresh(context: Context): Contents {
        val paths = Paths(context)
        val time = LocalTime.now().format(TIME)
        try {
            // The start waits for it. 5 s was too short on a Galaxy S20 right after the app was installed.
            val data = Http.get("$RELEASE/catalog.json", timeoutMs = 10_000)
            val signature = Http.get("$RELEASE/catalog.json.sig", timeoutMs = 10_000)
            if (!verify(data, signature, publicKey(KEY))) throw IOException("its signature doesn't match")
            val parsed = parse(data.decodeToString())
            val staged = File(paths.files, "catalog.json.new")
            staged.writeBytes(data)
            if (!staged.renameTo(paths.catalog)) throw IOException("it couldn't be kept")
            contents = parsed
            status = "$FETCHED at $time, ${parsed.drivers.size} drivers"
            return parsed
        } catch (e: Exception) {
            status = "not fetched at $time: ${e.javaClass.simpleName}: ${e.message}"
            throw e
        }
    }

    private const val FETCHED = "fetched"
    private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

    internal fun publicKey(base64: String): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(base64)))

    internal fun verify(data: ByteArray, signature: ByteArray, key: PublicKey): Boolean = try {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(data)
            verify(signature)
        }
    } catch (e: java.security.SignatureException) {
        false
    }

    /** A newer catalog could break an older app. */
    internal fun parse(text: String): Contents {
        val json = JSONObject(text)
        val drivers = json.optJSONArray("drivers")?.objects().orEmpty()
            .mapNotNull { runCatching { Entry(it) }.getOrNull() }
        val fixes = json.optJSONArray("fixes")?.objects().orEmpty().mapNotNull {
            runCatching {
                Fix(it.getString("id"), it.optString("name"), it.getJSONArray("drivers").strings(),
                    it.getJSONArray("gpus").strings(), it.optJSONObject("android")?.optInt("min") ?: 0,
                    it.getJSONObject("env").toMap())
            }.getOrNull()
        }
        return Contents(drivers, fixes)
    }

    fun fits(entry: Entry, gpu: String?, android: Int) =
        gpu != null && android >= entry.androidMin && entry.gpus.any { matches(it, gpu) }

    fun mightFit(entry: Entry, gpu: String?, android: Int) =
        gpu != null && android >= entry.androidMin && !fits(entry, gpu, android) &&
            entry.familyGpus.any { matches(it, gpu) }

    fun fixesFor(contents: Contents, driver: String, gpu: String?, android: Int): List<Fix> =
        contents.fixes.filter { fix ->
            driver in fix.drivers && gpu != null && android >= fix.androidMin && fix.gpus.any { matches(it, gpu) }
        }

    fun fixes(contents: Contents, driver: String, gpu: String?, android: Int): Map<String, String> =
        fixesFor(contents, driver, gpu, android).fold(emptyMap()) { env, fix -> env + fix.env }

    private val globs = ConcurrentHashMap<String, Regex>()

    internal fun matches(pattern: String, name: String): Boolean = globs.getOrPut(pattern) {
        Regex(pattern.split('*').joinToString(".*") { part -> part.split('?').joinToString(".") { Regex.escape(it) } })
    }.matches(name)

    val android: Int get() = Build.VERSION.RELEASE.substringBefore('.').toIntOrNull() ?: (Build.VERSION.SDK_INT - 20)

    private fun JSONObject?.toMap(): Map<String, String> =
        this?.keys()?.asSequence()?.associateWith { getString(it) }.orEmpty()
}
