package app.pocketfoundry.core.drivers

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import app.pocketfoundry.core.runtime.DebugEnv
import app.pocketfoundry.core.runtime.Runtime
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.TAG
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

object Drivers {
    enum class Origin { APP, CATALOG, IMPORTED }

    class Driver(val id: String, val name: String, val origin: Origin, val about: String = "", val forGpus: String = "",
                 val entry: Catalog.Entry? = null, val file: String = "")

    enum class Outcome { RAN, STOPPED, DIDNT_START, FAILED }

    const val PHONE = "phone"
    const val CPU = "cpu"
    private const val BETA_FAILED = "betaFailed."

    /** The app's Turnip until 0.8.18. */
    private const val OLD_TURNIP = "zink"

    fun all(context: Context): List<Driver> {
        val testing = Settings(context).testDrivers
        return app() + listed(context).filter { testing || !it.testing }.map(::fromCatalog) +
            DriverImport.all(Paths(context))
    }

    internal fun listed(context: Context): List<Catalog.Entry> {
        val catalog = Catalog.get(context).drivers.map { channel(context, it) }
        val rest = DriverImport.downloaded(Paths(context)) + DriverImport.bundled(context)
        return catalog + rest.filter { entry -> catalog.none { it.id == entry.id } }.distinctBy { it.id }
    }

    private fun app() = listOf(
        Driver(PHONE, "Phone's Vulkan", Origin.APP,
               "Zink on the Vulkan driver your phone already has, loaded through libhybris. The way in for Mali, " +
               "PowerVR and Xclipse.", "Any GPU"),
    )

    internal fun fromCatalog(entry: Catalog.Entry) =
        Driver(entry.id, entry.name, Origin.CATALOG, entry.about, entry.forGpus, entry)

    fun find(context: Context, id: String?) = all(context).firstOrNull { it.id == id }

    fun name(context: Context, id: String) = find(context, id)?.name ?: id

    fun version(context: Context, driver: Driver): String {
        val build = when (driver.origin) {
            Origin.APP -> Gpu.driverVersion?.let(::makersVersion) ?: "Android's own"
            Origin.IMPORTED -> driver.file
            Origin.CATALOG -> (DriverImport.downloaded(Paths(context), driver.id) ?: driver.entry)
                ?.let { catalogVersion(it, LocalDate.now()) }.orEmpty()
        }
        return withEngine(Route.of(driver).engine, build)
    }

    internal fun withEngine(engine: String?, build: String) = when {
        engine == null -> build
        build.isEmpty() -> engine
        build.first().isDigit() -> "$engine $build"
        else -> "$engine · $build"
    }

    internal fun catalogVersion(entry: Catalog.Entry, today: LocalDate) =
        buildVersion(entry.version, entry.mesa, entry.updated, today) + if (entry.isBeta) " · beta" else ""

    internal fun buildVersion(version: String, mesa: String, built: String, today: LocalDate): String {
        val own = if (version.isEmpty() || version == mesa) "Mesa ${mesa.substringBefore('.')}" else version
        return listOf(own, shortDate(built, today)).filter { it.isNotEmpty() && it != "Mesa " }.joinToString(" · ")
    }

    internal fun makersVersion(gl: String): String {
        Regex("""V@(\d+\.\d+)""").find(gl)?.let { return "Qualcomm ${it.groupValues[1]}" }
        Regex("""\b(r\d+p\d+)""").find(gl)?.let { return "Arm ${it.groupValues[1]}" }
        return gl.removePrefix("OpenGL ES ").substringAfter(' ').trim().take(24).ifEmpty { gl }
    }

    internal fun shortDate(day: String, today: LocalDate): String = runCatching {
        val date = LocalDate.parse(day)
        date.format(DateTimeFormatter.ofPattern(if (date.year == today.year) "d MMM" else "MMM yyyy", Locale.ENGLISH))
    }.getOrDefault(day)

    fun forThisGpu(driver: Driver) = driver.entry?.let { Catalog.fits(it, Gpu.name, Catalog.android) } == true

    fun toTry(driver: Driver) = driver.entry?.let { Catalog.mightFit(it, Gpu.name, Catalog.android) } == true

    fun fits(driver: Driver) =
        driver.origin != Origin.CATALOG || Route.of(driver).anyGpu || forThisGpu(driver) || toTry(driver)

    fun chosen(context: Context): String = playerChoice(context) ?: Recommender.recommended(context)

    internal fun playerChoice(context: Context) =
        playerChoice(DriverRecords(context).choice(), { find(context, it) }, ::fits)

    internal fun playerChoice(choice: String?, find: (String) -> Driver?, fits: (Driver) -> Boolean) =
        choice?.takeIf { id -> find(id)?.let(fits) == true }

    fun downloads(context: Context) = Settings(context).driverDownloads == Settings.Consent.ON

    fun record(context: Context, id: String, outcome: Outcome) =
        switching(context) { DriverRecords(context).setOutcome(id, outcome) }

    fun cpu(context: Context) = chosen(context) == CPU

    fun isPhone(id: String) = id == PHONE

    fun pending(context: Context, id: String): Catalog.Entry? {
        val entry = Catalog.get(context).find(id)?.let { channel(context, it) } ?: return null
        return entry.takeIf { DriverImport.downloaded(Paths(context), id)?.sha256 != it.sha256 }
    }

    fun channel(context: Context, entry: Catalog.Entry) =
        channel(entry, Settings(context).betaDrivers, Settings.prefs(context).getString(BETA_FAILED + entry.id, null))

    internal fun channel(entry: Catalog.Entry, betas: Boolean, failedBeta: String?): Catalog.Entry {
        val beta = entry.beta ?: return entry
        return if (betas && beta.sha256 != failedBeta) beta else entry
    }

    fun playingBeta(context: Context, id: String): Catalog.Entry? =
        DriverImport.downloaded(Paths(context), id)?.takeIf { it.isBeta }

    /** Until a newer beta: one that failed a game here would most likely fail the next. */
    fun dropBeta(context: Context, beta: Catalog.Entry) =
        Settings.prefs(context).edit { putString(BETA_FAILED + beta.id, beta.sha256) }

    fun keepBeta(context: Context, id: String) = Settings.prefs(context).edit { remove(BETA_FAILED + id) }

    fun testedVersion(context: Context, id: String): String? =
        Catalog.get(context).find(id)?.let { catalogVersion(it, LocalDate.now()) }

    fun droppedBeta(context: Context, id: String) =
        playingBeta(context, id)?.let { Settings.prefs(context).getString(BETA_FAILED + id, null) == it.sha256 } == true

    @Synchronized
    fun prepare(context: Context, onPercent: (name: String, percent: Int) -> Unit) {
        DriverImport.installBundled(context)
        val id = chosen(context)
        val online = downloads(context)
        if (find(context, id) == null) throw IOException(
            if (online) "No driver list yet. Check the connection and try again."
            else "None of the drivers here can play on this phone, and driver downloads are off: turn them on in " +
                "Settings for one that can.")
        val entry = pending(context, id) ?: return
        val installed = DriverImport.downloaded(Paths(context), id) != null
        if (!online) {
            if (installed) return
            throw IOException("${entry.name} isn't downloaded, and driver downloads are off: turn them on in Settings.")
        }
        try {
            DriverImport.download(context, entry) { onPercent(entry.name, it) }
        } catch (e: IOException) {
            if (installed) {
                Log.w(TAG, "Keeping the installed ${entry.name}: the newer one didn't download", e)
                return
            }
            throw IOException("${entry.name} didn't download: ${e.message}. Check the connection and try again.", e)
        }
    }

    enum class Compression { GPU, CPU, NONE, ASTC }

    /**
     * Factorio's GPU compressor copies its blocks in from integer textures: PanVK's BC stand-in skipped those copies,
     * and a G610 faulted right after.
     */
    fun compression(paths: Paths, id: String, gpuCompression: Boolean?,
                    environment: Map<String, String> = emptyMap()) = when {
        // The GPU compressor crashed a Redmi 12's Mali-G52 (no BC) through MobileGlues. Without BC the layer makes ASTC
        // from the game's own sprites: BC made into ASTC (MobileGlues from its 2.3.0) is BC's loss and ASTC's together.
        // MobileGlues unpacks BC where there's no ASTC either. MG_BC_DECODE in Options acts as a GPU without BC: with
        // ASTC (astc), or unpacking all (1).
        Route.of(paths, id).gles -> when {
            environment["MG_BC_DECODE"] == "1" -> Compression.NONE
            "BC" in Gpu.textureFormats && environment["MG_BC_DECODE"] != "astc" -> Compression.GPU
            "ASTC" in Gpu.textureFormats -> Compression.ASTC
            else -> Compression.CPU
        }
        gpuCompression == false -> Compression.CPU
        else -> Compression.GPU
    }

    fun textureWay(paths: Paths, id: String, environment: Map<String, String>, name: String) =
        Route.of(paths, id).textureWays(paths, environment).firstOrNull { it.saved == name }?.environment.orEmpty()

    fun refreshCatalog(context: Context) = switching(context) {
        if (!downloads(context)) return@switching
        runCatching { Catalog.refresh(context) }.onFailure { Log.w(TAG, "No driver list: ${it.message}") }
    }

    /** The recommended driver changes with the catalog. */
    fun choose(context: Context, id: String?) = switching(context) {
        DriverRecords(context).setChoice(id?.takeIf { it != Recommender.recommended(context) })
    }

    fun remove(context: Context, id: String) {
        if (id == chosen(context)) choose(context, null)
        DriverImport.remove(Paths(context), id)
        DriverRecords(context).remove(id)
    }

    private fun switching(context: Context, change: () -> Unit) {
        val wasCpu = cpu(context)
        change()
        val cpu = cpu(context)
        if (cpu == wasCpu) return
        GraphicsDefaults.set(context, cpu, onlyUnset = false)
    }

    /**
     * Termux:X11 draws at the screen's own resolution until its prefs say otherwise, and a new install's say nothing.
     */
    fun setUp(context: Context) {
        DriverRecords(context).rename(OLD_TURNIP, "turnip")
        GraphicsDefaults.set(context, cpu(context), onlyUnset = true)
        DriverRecords(context).moveOldOptions(chosen(context))
    }

    fun environment(context: Context, id: String): Map<String, String> {
        val paths = Paths(context)
        val installed = DriverImport.downloaded(paths, id)
        val fixes = installed?.let { Catalog.fixes(Catalog.get(context), id, Gpu.name, Catalog.android) }.orEmpty()
        return environment(paths, id, installed, fixes)
    }

    internal fun environment(paths: Paths, id: String, installed: Catalog.Entry?, fixes: Map<String, String>,
                             vndk: () -> String = { Runtime.vndk }):
            Map<String, String> {
        // Mesa looks for its drirc settings under the path a driver was built for, which may be another app id's
        // (pocket-foundry-drivers built for app.pocketfoundry, before 0.9).
        val base = mapOf("__EGL_VENDOR_LIBRARY_DIRS" to paths.eglVendors.path, "MESA_LOADER_DRIVER_OVERRIDE" to "zink",
                         "DRIRC_CONFIGDIR" to paths.drirc.path)
        return base + Route.of(id, installed).environment(paths, id, vndk) + installed?.env.orEmpty() + fixes
    }

    private const val X11_PREFIX = "TERMUX_X11_"

    fun overrides(context: Context, id: String): Map<String, String> =
        overrides(DriverRecords(context), id, DriverImport.downloaded(Paths(context), id)?.settings.orEmpty(),
                  DebugEnv.read(context, "game"))

    internal fun overrides(records: DriverRecords, id: String, settings: List<Catalog.Setting>,
                           debug: Map<String, String>): Map<String, String> {
        val enabled = records.settings(id)
        val ticked = settings.filter { it.id in enabled }
            .fold(emptyMap<String, String>()) { env, setting -> env + setting.env }
        return ticked + parseOptions(records.options(id)) + debug
    }

    fun xServerEnvironment(context: Context, id: String) = overrides(context, id).filterKeys { it.startsWith(X11_PREFIX) }

    internal fun parseOptions(text: String): Map<String, String> = text.split(Regex("\\s+"))
        .mapNotNull { OPTION.matchEntire(it)?.destructured }.associate { (name, value) -> name to value }

    private val OPTION = Regex("""([A-Za-z_][A-Za-z0-9_]*)=(\S*)""")
}
