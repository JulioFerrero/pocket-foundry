package app.pocketfoundry.core.drivers

import android.content.Context
import android.util.Log
import app.pocketfoundry.core.runtime.DebugEnv
import app.pocketfoundry.core.runtime.Runtime
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.X11Prefs
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

object Drivers {
    enum class Origin { APP, CATALOG, IMPORTED }

    class Driver(val id: String, val name: String, val origin: Origin, val note: String, val about: String = "",
                 val forGpus: String = "", val entry: Catalog.Entry? = null)

    enum class Outcome { RAN, STOPPED, DIDNT_START, FAILED }

    const val PHONE = "phone"
    const val CPU = "cpu"

    /** The app's Turnip until 0.8.18. */
    private const val OLD_TURNIP = "zink"

    fun all(context: Context): List<Driver> {
        val testing = Settings(context).testDrivers
        return app() + listed(context).filter { testing || !it.testing }.map(::fromCatalog) +
            DriverImport.all(Paths(context))
    }

    private fun listed(context: Context): List<Catalog.Entry> {
        val catalog = Catalog.get(context).drivers
        val rest = DriverImport.downloaded(Paths(context)) + BundledDrivers.entries(context)
        return catalog + rest.filter { entry -> catalog.none { it.id == entry.id } }.distinctBy { it.id }
    }

    private fun app() = listOf(
        Driver(PHONE, "Phone's Vulkan", Origin.APP, "Android's own, through libhybris",
               "Zink on the Vulkan driver your phone already has, loaded through libhybris. The way in for Mali, " +
               "PowerVR and Xclipse.", "Any GPU"),
    )

    private fun fromCatalog(entry: Catalog.Entry) =
        Driver(entry.id, entry.name, Origin.CATALOG, entry.version, entry.about, entry.forGpus, entry)

    fun find(context: Context, id: String?) = all(context).firstOrNull { it.id == id }

    fun name(context: Context, id: String) = find(context, id)?.name ?: id

    fun version(context: Context, driver: Driver): String {
        val build = when (driver.origin) {
            Origin.APP -> Gpu.driverVersion?.let(::makersVersion) ?: "Android's own"
            Origin.IMPORTED -> driver.note
            Origin.CATALOG -> (DriverImport.downloaded(Paths(context), driver.id) ?: driver.entry)
                ?.let { buildVersion(it.version, it.mesa, it.updated, LocalDate.now()) }.orEmpty()
        }
        return withEngine(Route.of(driver).engine, build)
    }

    internal fun withEngine(engine: String?, build: String) = when {
        engine == null -> build
        build.isEmpty() -> engine
        build.first().isDigit() -> "$engine $build"
        else -> "$engine · $build"
    }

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

    fun chosen(context: Context): String = playerChoice(context) ?: recommended(context)

    private fun playerChoice(context: Context) =
        DriverRecords.choice(context)?.takeIf { id -> find(context, id)?.let(::fits) == true }

    fun downloads(context: Context) = Settings(context).driverDownloads == Settings.ON

    fun recommended(context: Context): String = recommendation(context).pick.id

    private class Recommendation(val pick: Pick, val mobileGlues: String?, val rival: String?, val glesFaster: Boolean,
                                 val failedInGame: (String) -> Boolean)

    private fun recommendation(context: Context): Recommendation {
        val (fitting, gles) = line(context)
        val vulkan = Gpu.hasVulkan(context)
        val failedInGame = { id: String -> DriverRecords.outcome(context, id) == Outcome.FAILED }
        val passedOver = { id: String ->
            DriverRecords.outcome(context, id) == Outcome.DIDNT_START || DriverCheck.passed(context, id) == false
        }
        val rival = rival(fitting, vulkan, gles, isMali()) { passedOver(it) || failedInGame(it) }
        val glesFaster = rival != null && gles.firstOrNull()
            ?.let { faster(DriverCheck.speed(context, it), DriverCheck.speed(context, rival)) } == true
        return Recommendation(pick(fitting, vulkan, gles, glesFaster, failedInGame, passedOver), gles.firstOrNull(),
                              rival, glesFaster, failedInGame)
    }

    class Why(val byPlayer: Boolean, val words: String)

    /** By a game's end, one that failed has moved the app's pick on. */
    fun why(context: Context): Why {
        if (playerChoice(context) != null) return Why(true, "")
        val made = recommendation(context)
        val pick = made.pick.id
        val name = { id: String -> name(context, id) }
        val passedBy = made.pick.ahead.mapNotNull { id ->
            when {
                made.failedInGame(id) -> "${name(id)} failed in a game"
                DriverRecords.outcome(context, id) == Outcome.DIDNT_START -> "${name(id)} didn't start"
                DriverCheck.passed(context, id) == false -> "${name(id)}'s check: ${DriverCheck.brief(context, id)}"
                else -> null
            }
        }
        val raced = made.rival != null && made.mobileGlues != null && pick in listOf(made.rival, made.mobileGlues) &&
            DriverCheck.timed(context, made.rival) && DriverCheck.timed(context, made.mobileGlues)
        val speedTest = when {
            !raced -> null
            made.glesFaster -> "the speed test drew ${name(made.mobileGlues!!)} faster than ${name(made.rival!!)}"
            else -> "the speed test drew ${name(made.rival!!)} at least as fast as ${name(made.mobileGlues!!)}"
        }
        val reasons = listOfNotNull(speedTest) + passedBy
        return Why(false, reasons.ifEmpty { listOf("first in line for this GPU") }.joinToString("; "))
    }

    private fun isMali() = Gpu.name?.contains("Mali", ignoreCase = true) == true

    /**
     * A Redmi Note 10S's 4-core G76 played at 54-60 FPS on MobileGlues and 25-40 on the PanVK listed first for the G76,
     * which a Huawei P30's 10-core G76 plays at 60 (#85). Where the catalog lists MobileGlues for a GPU, its players'
     * games decided; Turnip and RADV play better than the phone's OpenGL ES.
     */
    internal fun rival(fitting: List<String>, vulkan: Boolean, gles: List<String>, mali: Boolean,
                       out: (String) -> Boolean): String? {
        val mobileGlues = gles.firstOrNull() ?: return null
        if (mobileGlues in fitting) return null
        val first = (fitting + listOfNotNull(PHONE.takeIf { vulkan })).firstOrNull { it !in gles && !out(it) }
        return first?.takeIf { it == PHONE || mali }
    }

    private fun line(context: Context): Pair<List<String>, List<String>> {
        val online = downloads(context)
        val paths = Paths(context)
        val listed = listed(context)
            .filter { !it.testing && (online || DriverImport.downloaded(paths, it.id) != null ||
                                      BundledDrivers.find(context, it.id) != null) }
            .sortedBy { it.priority }
        return listed.filter { Catalog.fits(it, Gpu.name, Catalog.android) }.map { it.id } to
            listed.filter { it.kind == Catalog.Kind.GLES }.map { it.id }
    }

    /** MobileGlues is timed through SDL, which drew the phone's Vulkan at half its GLX speed on a Xiaomi 12T. */
    internal fun faster(a: List<SpeedTest.Measured>, b: List<SpeedTest.Measured>): Boolean {
        val fine = a.maxByOrNull { it.pixels } ?: return false
        val other = b.firstOrNull { it.pixels == fine.pixels } ?: return false
        return fine.ms < other.ms
    }

    fun toTime(context: Context): String? {
        if (DriverRecords.choice(context) != null) return null
        val (fitting, gles) = line(context)
        val cantPlay = listOf(Outcome.DIDNT_START, Outcome.FAILED)
        val out = { id: String ->
            DriverCheck.passed(context, id) == false || DriverRecords.outcome(context, id) in cantPlay
        }
        val rival = rival(fitting, Gpu.hasVulkan(context), gles, isMali(), out) ?: return null
        val both = listOf(rival, gles.first())
        if (chosen(context) !in both || both.any(out)) return null
        return both.firstOrNull { !DriverCheck.timed(context, it) }
    }

    internal fun recommend(fitting: List<String>, vulkan: Boolean, gles: List<String>, glesFaster: Boolean = false,
                           failedInGame: (String) -> Boolean = { false }, passedOver: (String) -> Boolean): String =
        pick(fitting, vulkan, gles, glesFaster, failedInGame, passedOver).id

    internal class Pick(val id: String, val ahead: List<String>)

    internal fun pick(fitting: List<String>, vulkan: Boolean, gles: List<String>, glesFaster: Boolean = false,
                      failedInGame: (String) -> Boolean = { false }, passedOver: (String) -> Boolean): Pick {
        val phone = listOfNotNull(PHONE.takeIf { vulkan })
        val line = (if (glesFaster) gles + fitting + phone else fitting + phone + gles).distinct()
        // Drivers not in gles go through the same Mesa and Vulkan and likely fail the same way (#76: PanVK lost the
        // GPU, the phone's driver drew black textures, MobileGlues played).
        val usable = if (line.any { it !in gles && failedInGame(it) }) gles else line
        val id = usable.firstOrNull { !passedOver(it) && !failedInGame(it) } ?: CPU
        return Pick(id, line.takeWhile { it != id })
    }

    fun record(context: Context, id: String, outcome: Outcome) =
        switching(context) { DriverRecords.setOutcome(context, id, outcome) }

    fun cpu(context: Context) = chosen(context) == CPU

    fun isPhone(id: String) = id == PHONE

    fun pending(context: Context, id: String): Catalog.Entry? {
        val entry = Catalog.get(context).find(id) ?: return null
        return entry.takeIf { DriverImport.downloaded(Paths(context), id)?.sha256 != it.sha256 }
    }

    @Synchronized
    fun prepare(context: Context, onPercent: (name: String, percent: Int) -> Unit) {
        BundledDrivers.installMissing(context)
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
            download(context, entry) { onPercent(entry.name, it) }
        } catch (e: IOException) {
            if (installed) {
                Log.w(TAG, "Keeping the installed ${entry.name}: the newer one didn't download", e)
                return
            }
            throw IOException("${entry.name} didn't download: ${e.message}. Check the connection and try again.", e)
        }
    }

    fun download(context: Context, entry: Catalog.Entry, onPercent: (Int) -> Unit) {
        DriverImport.download(context, entry, onPercent)
        DriverRecords.forgetGames(context, entry.id)
    }

    enum class Compression { GPU, CPU, NONE }

    /**
     * Factorio's GPU compressor copies its blocks in from integer textures: PanVK's BC stand-in skipped those copies,
     * and a G610 faulted right after.
     */
    fun compression(paths: Paths, id: String, gpuCompression: Boolean?,
                    environment: Map<String, String> = emptyMap()) = when {
        // The GPU compressor crashed a Redmi 12's Mali-G52 (no BC) through MobileGlues. MobileGlues keeps BC as ASTC
        // (from its 2.3.0), or unpacks it where it can't. MG_BC_DECODE in Options acts as a GPU without BC: with ASTC
        // (astc), or unpacking all (1).
        Route.of(paths, id) == Route.MOBILEGLUES -> when {
            environment["MG_BC_DECODE"] == "1" -> Compression.NONE
            "BC" in Gpu.textureFormats && environment["MG_BC_DECODE"] != "astc" -> Compression.GPU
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
        DriverRecords.setChoice(context, id?.takeIf { it != recommended(context) })
    }

    fun remove(context: Context, id: String) {
        if (id == chosen(context)) choose(context, null)
        DriverImport.remove(Paths(context), id)
        DriverRecords.remove(context, id)
    }

    private fun switching(context: Context, change: () -> Unit) {
        val wasCpu = cpu(context)
        change()
        val cpu = cpu(context)
        if (cpu == wasCpu) return
        setGraphicsDefaults(context, cpu, onlyUnset = false)
    }

    /** Termux:X11's prefs aren't set up before the app's start. */
    fun setUp(context: Context) {
        DriverRecords.rename(context, OLD_TURNIP, "turnip")
        setGraphicsDefaults(context, cpu(context), onlyUnset = true)
        DriverRecords.moveOldOptions(context, chosen(context))
    }

    private fun setGraphicsDefaults(context: Context, cpu: Boolean, onlyUnset: Boolean) {
        val settings = Settings(context)
        val driver = chosen(context)
        val fit = if (cpu) null else SpeedTest.fit(context, DriverCheck.speed(context, driver), settings.frameRate)
        settings.setGraphicsDefaults(defaultSprites(context, driver, cpu), cpu || fit?.light == true, onlyUnset)
        val x11 = X11Prefs(context)
        if (!onlyUnset || !x11.hasResolutionScale) x11.resolutionScale = fit?.scale ?: x11.startingResolutionScale(cpu)
    }

    /** High ran a vivo X200 Ultra out of memory on MobileGlues, and the check can't measure it. */
    private fun defaultSprites(context: Context, driver: String, cpu: Boolean): String {
        val gles = Route.of(Paths(context), driver, Catalog.get(context).find(driver)) == Route.MOBILEGLUES
        val room = highSpritesFit(DriverCheck.freeMemory(context, driver), DriverCheck.textureCost(context, driver))
        return if (cpu || gles || !room) Settings.MEDIUM else Settings.HIGH
    }

    /** A driver not checked yet may well get High. */
    fun nextSprites(context: Context): String {
        val settings = Settings(context)
        val driver = chosen(context)
        if (settings.graphicsChosen || settings.graphicsDriver == driver) return settings.spriteQuality
        if (driver != CPU && DriverCheck.brief(context, driver) == null) return Settings.HIGH
        return defaultSprites(context, driver, driver == CPU)
    }

    fun useSpeedTest(context: Context, driver: String) {
        val settings = Settings(context)
        if (settings.graphicsDriver == driver) return
        if (!settings.graphicsChosen) setGraphicsDefaults(context, driver == CPU, onlyUnset = false)
        settings.graphicsDriver = driver
    }

    fun environment(context: Context, id: String): Map<String, String> {
        val paths = Paths(context)
        val installed = DriverImport.downloaded(paths, id)
        val fixes = installed?.let { Catalog.fixes(Catalog.get(context), id, Gpu.name, Catalog.android) }.orEmpty()
        return environment(paths, id, installed, fixes)
    }

    internal fun environment(paths: Paths, id: String, installed: Catalog.Entry?, fixes: Map<String, String>,
                             vndk: () -> String = { Runtime.properties["ro.vndk.version"].orEmpty() }):
            Map<String, String> {
        // Mesa looks for its drirc settings under the path a driver was built for, which may be another app id's
        // (pocket-foundry-drivers built for app.pocketfoundry, before 0.9).
        val base = mapOf("__EGL_VENDOR_LIBRARY_DIRS" to paths.eglVendors.path, "MESA_LOADER_DRIVER_OVERRIDE" to "zink",
                         "DRIRC_CONFIGDIR" to paths.drirc.path)
        return base + Route.of(id, installed).environment(paths, id, vndk) + installed?.env.orEmpty() + fixes
    }

    private const val X11_PREFIX = "TERMUX_X11_"

    /** Factorio's estimate of its textures at High, compressed, with Space Age: 1053 MB on a vivo X200 Ultra. */
    private const val HIGH_TEXTURES_MB = 1053
    /** A Tecno's PanVK held 1628 MB with those textures, then lost the GPU. */
    private const val REST_MB = 600
    private const val HEADROOM = 1.5

    internal fun highSpritesFit(freeMb: Int?, cost: Double) =
        freeMb != null && freeMb >= HEADROOM * (HIGH_TEXTURES_MB * cost + REST_MB)

    fun overrides(context: Context, id: String): Map<String, String> {
        val enabled = DriverRecords.settings(context, id)
        val settings = DriverImport.downloaded(Paths(context), id)?.settings.orEmpty().filter { it.id in enabled }
            .fold(emptyMap<String, String>()) { env, setting -> env + setting.env }
        return settings + parseOptions(DriverRecords.options(context, id)) + DebugEnv.read(context, "game")
    }

    fun xServerEnvironment(context: Context, id: String) = overrides(context, id).filterKeys { it.startsWith(X11_PREFIX) }

    internal fun parseOptions(text: String): Map<String, String> = text.split(Regex("\\s+"))
        .mapNotNull { OPTION.matchEntire(it)?.destructured }.associate { (name, value) -> name to value }

    private val OPTION = Regex("""([A-Za-z_][A-Za-z0-9_]*)=(\S*)""")
}
