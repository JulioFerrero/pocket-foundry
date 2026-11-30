package app.pocketfoundry.core.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.untarXz
import java.io.File

object Runtime {
    @Volatile private var bundledVersion: String? = null

    fun version(context: Context): String =
        bundledVersion ?: asset(context, "runtime.version").also { bundledVersion = it }

    private fun asset(context: Context, name: String) =
        context.assets.open(name).bufferedReader().use { it.readText() }.trim()

    /**
     * The runtime's glibc and drivers' paths point where it was built to be unpacked, elsewhere for a second Android
     * user, a work profile, or another app id.
     */
    fun misplaced(context: Context): String? {
        val built = asset(context, "runtime.prefix")
        val here = Paths(context).prefix
        return if (File(built).canonicalPath == here.canonicalPath) null else "built for $built, unpacked at $here"
    }

    fun isInstalled(context: Context): Boolean {
        val stamp = Paths(context).runtimeVersion
        return stamp.exists() && stamp.readText().trim() == version(context)
    }

    @Synchronized
    fun prepare(context: Context) {
        val paths = Paths(context)
        if (!isInstalled(context)) install(context, paths)
        paths.home.mkdirs()
        paths.logs.mkdirs()
        writeProperties(paths)
        writeResolvConf(context, paths)
        writeFrameRate(context)
    }

    private fun install(context: Context, paths: Paths) {
        paths.prefix.deleteRecursively()
        context.assets.open("runtime.tar.xz").use { untarXz(it, paths.files) }
        paths.tmp.mkdirs()
        paths.runtimeVersion.writeText(version(context))
    }

    /** Android's ro. properties don't change. */
    val properties: Map<String, String> by lazy {
        val property = Regex("""\[([^\]]*)]: \[(.*)]""")
        runCatching {
            ProcessBuilder("/system/bin/getprop").start().inputStream.bufferedReader().useLines { output ->
                output.mapNotNull { property.matchEntire(it)?.destructured }
                    .associate { (name, value) -> name to value }
            }
        }.onFailure { Log.w(TAG, "Couldn't read Android's properties", it) }.getOrDefault(emptyMap())
    }

    val vndk: String get() = properties["ro.vndk.version"].orEmpty()

    /**
     * On its own libhybris sees only /system/build.prop's properties, and Android's Vulkan loader, which it runs, finds
     * the phone's driver by properties that can be elsewhere (ro.board.platform on a Huawei P40).
     */
    private fun writeProperties(paths: Paths) {
        paths.androidProperties.writeText(properties.entries.joinToString("") { "${it.key}=${it.value}\n" })
    }

    private fun writeResolvConf(context: Context, paths: Paths) {
        val servers = runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            cm.activeNetwork?.let { cm.getLinkProperties(it)?.dnsServers }.orEmpty().mapNotNull { it.hostAddress }
        }.onFailure { Log.w(TAG, "Couldn't read the DNS servers", it) }.getOrDefault(emptyList())
            .ifEmpty { listOf("1.1.1.1", "8.8.8.8") }
        paths.resolvConf.writeText(servers.joinToString("") { "nameserver $it\n" })
    }

    fun setFrameRate(context: Context, fps: Int) {
        Settings(context).frameRate = fps
        writeFrameRate(context)
    }

    private fun writeFrameRate(context: Context) {
        val file = Paths(context).frameRate
        if (file.parentFile?.isDirectory == true) file.writeText("${Settings(context).frameRate}\n")
    }
}
