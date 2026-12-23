package app.pocketfoundry.core.system

import android.content.Context
import java.io.File

/** glibc and Mesa were built for files/usr. */
class Paths(val files: File, nativeLibs: File) {
    constructor(context: Context) : this(context.filesDir, File(context.applicationInfo.nativeLibraryDir))

    val prefix = File(files, "usr")
    val lib = File(prefix, "lib")
    val tmp = File(prefix, "tmp")
    val runtimeVersion = File(prefix, ".version")
    /** libhybris can't read Android's properties itself. */
    val androidProperties = File(prefix, "etc/android.prop")
    /** glibc reads files/usr/etc/resolv.conf, which Android doesn't have. */
    val resolvConf = File(prefix, "etc/resolv.conf")
    val xkb = File(prefix, "share/X11/xkb")
    val xLocales = File(prefix, "share/X11/locale")
    val gconv = File(lib, "gconv")
    val sdl = File(lib, "libSDL3.so.0")
    val eglVendors = File(prefix, "share/glvnd/egl_vendor.d")
    val drirc = File(prefix, "share/drirc.d")
    val hybris = File(lib, "hybris")
    val hybrisLinker = File(hybris, "libhybris/linker")
    val glLayer = File(lib, "libpocketfoundry-low.so")
    val coldMemory = File(lib, "libpocketfoundry-cold.so")
    val hybrisIcd = File(hybris, "hybris_icd.json")

    fun program(name: String) = File(prefix, "bin/$name")
    val windowManager = program("pocketfoundry-wm")
    val driverCheck = program("pocketfoundry-drivercheck")
    val speedTest = program("pocketfoundry-speedtest")
    val speedTestSdl = program("pocketfoundry-speedtest-sdl")

    val shipped get() = listOf(xkb, xLocales, gconv, sdl, eglVendors, drirc, hybris, hybrisIcd, glLayer, coldMemory,
                               windowManager, driverCheck, speedTest, speedTestSdl)

    /** No /tmp on Android. */
    val xSocket = File(tmp, ".X11-unix/X$DISPLAY")
    val xLock = File(tmp, ".X$DISPLAY-lock")
    val audioSocket = File(tmp, "pocketfoundry-audio")
    val inputSocket = File(tmp, "pocketfoundry-input")
    val screenSocket = File(tmp, "pocketfoundry-screen")
    val frameRate = File(tmp, "pocketfoundry-frame-rate")
    val frames = File(tmp, "pocketfoundry-frames")
    val gpuMemory = File(tmp, "pocketfoundry-gpu-memory")
    /** Out of backups: the game's sounds and fonts, written again at every start. */
    val coldFiles = File(files.parentFile, "no_backup/cold")
    /** In Android's cache folder, which it may empty when storage runs low: the layer makes the blocks again. */
    val astcCache = File(files.parentFile, "cache/astc")

    val game = File(files, "game")
    val gameBinary = File(game, "bin/arm64/factorio")
    val gameReadData = File(game, "data")
    val gameInfo = File(gameReadData, "base/info.json")
    val baseGraphics = File(gameReadData, "base/graphics")
    val coreGraphics = File(gameReadData, "core/graphics")
    val gameStaging = File(files, "game.importing")
    val gameReplaced = File(files, "game.replaced")

    val gameData = File(files, "factorio")
    val config = File(gameData, "config/config.ini")
    val atlasCache = File(gameData, "atlas-cache.dat")
    val atlasCacheNames = File(gameData, "atlas-cache.dat.astc")
    val saves = File(gameData, "saves")
    val mods = File(gameData, "mods")
    val achievements = File(gameData, "achievements.dat")
    val achievementsSnapshot = File(files, "achievements.before.dat")
    val achievementsQueue = File(files, "achievements.queue")
    val achievementsPrototypes = File(files, "achievements-prototypes.json")
    val achievementDumpDir = File(tmp, "achievements-dump")

    val drivers = File(files, "drivers")
    val catalog = File(files, "catalog.json")
    val driverStaging = File(files, "driver.importing")
    val debugEnv = File(files, "debug.env")
    val home = File(files, "home")

    val logs = File(files, "logs")
    val gameLog = File(logs, "game.log")
    val wmLog = File(logs, "wm.log")
    val screenLog = File(logs, "screen.log")
    val lastMemory = File(logs, "last-memory.txt")
    val unsentResult = File(logs, "unsent-result.json")
    val x11Log = File(logs, "x11.log")
    val driverCheckLog = File(logs, "drivercheck.log")
    val benchmarkLog = File(logs, "benchmark.log")
    val achievementDumpLog = File(logs, "achievements-dump.log")
    fun toolLog(name: String) = File(logs, "$name.log")

    val loader = File(nativeLibs, "libld-linux.so")
    val xlorie = File(nativeLibs, "libXlorie.so")
    val xServer = File(nativeLibs, "libXlorie-server.so")

    companion object {
        const val DISPLAY = 0
    }
}
