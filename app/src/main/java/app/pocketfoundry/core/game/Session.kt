package app.pocketfoundry.core.game

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.system.OsConstants
import android.util.Log
import app.pocketfoundry.core.controller.InputBridge
import app.pocketfoundry.core.controller.gamepadConnected
import app.pocketfoundry.core.controller.Input
import app.pocketfoundry.core.controller.keyboardConnected
import app.pocketfoundry.core.drivers.DriverCheck
import app.pocketfoundry.core.drivers.DriverRecords
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Route
import app.pocketfoundry.core.logs.DetailedLogs
import app.pocketfoundry.core.logs.GameResults
import app.pocketfoundry.core.logs.MemoryWatch
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.runtime.DebugEnv
import app.pocketfoundry.core.runtime.Program
import app.pocketfoundry.core.runtime.Runtime
import app.pocketfoundry.core.runtime.Sdl
import app.pocketfoundry.core.saves.Saves
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.X11Prefs
import app.pocketfoundry.core.system.mainHandler
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.json.JSONObject

object Session {
    enum class State { STOPPED, RUNNING, PAUSED, QUITTING }

    class Ending(val driver: String, val exit: Program.Exit?, val noWindow: Boolean,
                 val failure: GameEnding.Failure? = null, val stage: GameEnding.Stage? = null,
                 val closedBy: String? = null, private val closedForMemory: Boolean = false,
                 val gameError: String? = null, val spritesLoweredTo: String? = null) {
        val spritesLowered get() = spritesLoweredTo != null
        val outOfMemory get() = closedForMemory || failure == GameEnding.Failure.OUT_OF_MEMORY
    }

    private val TOOL_NAME = Regex("[a-z0-9-]+")

    /** A Galaxy A03s's ART, without its boot image, needs 6 s to reach the X server's main. */
    private const val X_START_TIMEOUT_MS = 30_000L
    private const val X_POLL_MS = 50L
    private const val KILL_AFTER_MS = 10_000L
    private const val WINDOW_TIMEOUT_MS = 60_000L
    private const val LOG_POLL_MS = 250L
    private const val WINDOW_OPENED = "Initialised OpenGL"
    private const val DEVICE_LOST = "zink: DEVICE LOST!"
    private const val CRASHED = "Factorio crashed"
    private const val CRASH_DIALOG = "Unexpected error occurred"
    private const val CRASH_TRACE_MS = 20_000L
    private const val QUITTING = "Quitting: "
    private const val QUIT_HANG_MS = 10_000L
    private const val CRASH_TRACE_WAIT_MS = 5_000L
    private val MARKER_LENGTH = maxOf(DEVICE_LOST.length, CRASHED.length, CRASH_DIALOG.length, QUITTING.length)
    private const val DEVICE_POLL_MS = 1_000L
    /**
     * glibc keeps the blocks the game frees for later. Giving back those of 1 MB and more, loading the sprites peaked
     * 18% lower on a vivo X200 Ultra (1.69 GB -> 1.39), and the game held 23% less once loaded.
     */
    private val MEMORY = mapOf("GLIBC_TUNABLES" to
                                   "glibc.malloc.mmap_threshold=1048576:glibc.malloc.trim_threshold=1048576")
    private val NO_WINDOW = listOf("Failed to create an application window", "Failed to create OpenGL context",
                                   "Factorio crashed")

    class NoOpenGL(driverName: String) :
        IOException("$driverName gives the game no OpenGL on this phone: choose another in Settings -> Driver.")

    @Volatile var state = State.STOPPED
        private set
    val inGame get() = state != State.STOPPED
    val live get() = state == State.RUNNING || state == State.PAUSED
    /** Factorio can't change its input mode until it restarts. */
    @Volatile var input = Input.PAD
        private set
    val keyboard get() = input != Input.PAD
    @Volatile var lastGame: Ending? = null
        private set

    /** A new game may start before Android has said why the app went down, and write over its logs. */
    fun checkLastRun(context: Context) {
        val app = context.applicationContext
        thread(name = "pocketfoundry-last-run", isDaemon = true) {
            GameResults.sendKept(app)
            val ending = LastRun.check(app) ?: return@thread
            synchronized(this) {
                if (inGame) return@thread
                lastGame = ending
                GameResults.finish(app, Paths(app), ending.driver, GameResults.Outcome.APP_CLOSED, ending.closedBy)
            }
            mainHandler.post { listeners.forEach { it() } }
        }
    }

    private class Game(val program: Program, val driver: String, val testing: Boolean, val memory: MemoryWatch) {
        @Volatile var windowOpened = false
        @Volatile var noWindow = false
        @Volatile var deviceLost = false
        @Volatile var quitHung = false
        @Volatile var crashLogged = false
        val startedAt = SystemClock.elapsedRealtime()
    }

    private var xServer: Process? = null
    private var wm: Program? = null
    private var game: Game? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    val gamePid: Int? get() = game?.program?.pid

    fun addListener(listener: () -> Unit) = listeners.add(listener)
    fun removeListener(listener: () -> Unit) = listeners.remove(listener)

    @Synchronized
    fun start(context: Context, gameArgs: List<String>, onStep: (String, Float) -> Unit = { _, _ -> }) {
        if (inGame) return
        val paths = Paths(context)
        Runtime.prepare(context)
        ScreenLog.begin(context, Drivers.chosen(context))
        LastRun.opened(context, paths, Drivers.chosen(context))
        startBridges(context, paths)
        try {
            startXServer(context, paths)
            var failedCheck: String? = null
            val driver = AutoChanges.around(context, { failedCheck }) {
                setUpDriver(context, paths, onStep) { failedCheck = it }
            }
            ScreenLog.playing(driver)
            wm = Program.start(paths, listOf(paths.windowManager.path), paths.wmLog)
            launchGame(context, paths, driver, gameArgs)
        } catch (e: Exception) {
            // A game already launched: its ending says nothing about the driver.
            game?.let {
                game = null
                it.program.kill()
                setState(State.STOPPED)
            }
            stopServers()
            LastRun.closed(context)
            throw e
        }
    }

    @Synchronized
    fun setUpDriver(context: Context, onStep: (String, Float) -> Unit = { _, _ -> }): String {
        check(!inGame) { "Quit the game first." }
        val paths = Paths(context)
        var failedCheck: String? = null
        try {
            return AutoChanges.around(context, { failedCheck }) {
                setUpDriver(context, paths, onStep) { failedCheck = it }
            }
        } finally {
            stopServers()
        }
    }

    private fun setUpDriver(context: Context, paths: Paths, onStep: (String, Float) -> Unit,
                            onFailedCheck: (String) -> Unit): String {
        while (true) {
            Drivers.prepare(context) { name, percent -> onStep("Downloading $name", percent / 100f) }
            val driver = Drivers.chosen(context)
            val environment = gameEnvironment(context, paths, driver)
            if (DriverCheck.needed(context, paths, driver, environment)) {
                val found = checkNow(context, paths, driver, environment, onStep)
                val next = Drivers.chosen(context)
                if (next != driver) {
                    // Driver downloads may have been turned on while it was checked.
                    val name = Drivers.name(context, driver)
                    val nextName = Drivers.name(context, next)
                    Log.i(TAG, if (DriverCheck.passed(found)) "$name passed, but $nextName comes first now: " +
                                   DriverCheck.summary(found)
                               else "$name can't play here: ${DriverCheck.summary(found)}")
                    if (!DriverCheck.passed(found)) onFailedCheck("$name failed its check on this phone.")
                    continue
                }
            }
            val other = Drivers.toTime(context) ?: return driver
            checkNow(context, paths, other, gameEnvironment(context, paths, other), onStep)
            val faster = Drivers.chosen(context)
            if (faster == driver) return driver
            Log.i(TAG, "${Drivers.name(context, faster)} drew the speed test faster: chosen")
        }
    }

    private fun checkNow(context: Context, paths: Paths, driver: String, environment: Map<String, String>,
                         onStep: (String, Float) -> Unit): JSONObject {
        if (!Runtime.isInstalled(context)) onStep("Getting ready", 0f)
        Runtime.prepare(context)
        if (xServer == null) startXServer(context, paths)
        val name = Drivers.name(context, driver)
        return DriverCheck.check(context, paths, driver, environment) { step, done ->
            onStep("Checking $name: $step", done)
        }
    }

    @Synchronized
    fun checkDriver(context: Context, driver: String, onStep: (String, Float) -> Unit = { _, _ -> }): JSONObject {
        check(!inGame) { "Quit the game first." }
        val paths = Paths(context)
        try {
            return checkNow(context, paths, driver, gameEnvironment(context, paths, driver), onStep)
        } finally {
            stopServers()
        }
    }

    @Synchronized
    fun pause() {
        if (state != State.RUNNING) return
        game?.program?.signal(OsConstants.SIGSTOP)
        ScreenLog.add("game paused: the app is in the background")
        setState(State.PAUSED)
    }

    @Synchronized
    fun resume() {
        if (state != State.PAUSED) return
        game?.program?.signal(OsConstants.SIGCONT)
        ScreenLog.add("game resumed")
        setState(State.RUNNING)
    }

    /** Factorio quits cleanly on SIGTERM, in a few seconds, but doesn't save. */
    @Synchronized
    fun quit() {
        val game = game?.program ?: return
        if (state == State.QUITTING || !game.isAlive) return
        game.signal(OsConstants.SIGCONT)
        game.signal(OsConstants.SIGTERM)
        setState(State.QUITTING)
        // A game hung in the GPU driver ignores SIGTERM.
        mainHandler.postDelayed({ if (game.isAlive) game.kill() }, KILL_AFTER_MS)
    }

    /**
     * Some phones' cleaners (OPPO's, realme's, Xiaomi's) kill the app a second or two later, before the game has ended.
     */
    @Synchronized
    fun quitBySwipe(context: Context) {
        val game = game ?: return
        LastRun.quit(context)
        if (game.windowOpened && !game.testing) GameResults.keep(context, game.driver)
        quit()
    }

    fun runTool(context: Context, name: String): Program {
        require(name.matches(TOOL_NAME)) { "Tool names are plain words" }
        val paths = Paths(context)
        Runtime.prepare(context)
        startBridges(context, paths)
        return Program.start(paths, listOf(paths.program(name).path), paths.toolLog(name), Sdl.environment(paths))
    }

    private fun startBridges(context: Context, paths: Paths) {
        AudioBridge.start(paths)
        InputBridge.start(context.applicationContext)
    }

    private fun launchGame(context: Context, paths: Paths, driver: String, gameArgs: List<String>) {
        Saves.deleteInterrupted(paths)
        val controller = gamepadConnected(context)
        input = when {
            keyboardConnected(context) && !controller -> Input.KEYBOARD
            !controller && (Settings(context).controls == Settings.KEYS ||
                            DebugEnv.read(context, "app")["keyboard"] == "1") -> Input.KEYS
            else -> Input.PAD
        }
        val testProgram = DebugEnv.read(context, "test")["program"]?.takeIf { it.matches(TOOL_NAME) }
        val testing = testProgram != null
        val command = if (testProgram != null) listOf(paths.program(testProgram).path)
                      else listOf(paths.gameBinary.path, "--config", paths.config.path) + gameArgs
        val environment = gameEnvironment(context, paths, driver)
        val applied = if (testing) DriverCheck.Applied(environment)
                      else DriverCheck.apply(context, paths, driver, environment)
        if (!applied.opens) {
            val name = Drivers.name(context, driver)
            AutoChanges.around(context, { "$name gives no OpenGL on this phone." }) {
                Drivers.record(context, driver, Drivers.Outcome.DIDNT_START)
                // Before 0.8.17 Mesa fell back to the CPU on its own, so a player may have picked one that "worked".
                if (DriverRecords.choice(context) == driver) Drivers.choose(context, null)
            }
            ScreenLog.add("not started: the driver gives no OpenGL, the next game skips it")
            throw NoOpenGL(name)
        }
        // The game's config and its UI scale follow the graphics and resolution.
        if (!testing) Drivers.useSpeedTest(context, driver)
        val atlasCache = Settings(context).fastStart && applied.keepsCache
        val low = Settings(context).spriteQuality == Settings.LOW
        val maker = DriverCheck.cacheMaker(context, driver)
        AtlasCache.prepare(context, paths, if (low) LowSprites.cacheMaker(maker) else maker, atlasCache)
        val compression = Drivers.compression(paths, driver, applied.gpuCompression, applied.environment)
        FactorioConfig.write(context, paths, keyboard, if (low) LowSprites.compression(compression) else compression,
                             atlasCache, Route.of(paths, driver) == Route.MOBILEGLUES)
        val launched = if (low) LowSprites.over(applied.environment, paths.lowSprites.path) else applied.environment
        val uiScale = "%.4f".format(Locale.ROOT, X11Prefs(context).uiScale)
        val started = Program.start(paths, command, paths.gameLog,
                                    Sdl.environment(paths) + launched +
                                        ("SDL_VIDEO_X11_SCALING_FACTOR" to uiScale),
                                    Route.of(paths, driver).libraryPath(paths, driver))
        LastRun.launched(context, driver)
        val game = Game(started, driver, testing, MemoryWatch.start(paths, started))
        this.game = game
        lastGame = null
        ScreenLog.add("game started")
        if (!testing) GameResults.start(context, paths, driver, input)
        setState(State.RUNNING)
        val app = context.applicationContext
        thread(name = "pocketfoundry-game-exit", isDaemon = true) { onGameExit(app, game, started.waitFor()) }
        watchForNoWindow(game, paths.gameLog)
        watchForFailure(game, paths.gameLog)
        keepAlive(context)
    }

    fun keepAlive(context: Context) {
        if (!inGame) return
        try {
            context.startForegroundService(Intent(context, GameService::class.java))
        } catch (e: IllegalStateException) {
            // Android 12 refuses a foreground service started from the background: the player left during the driver
            // check.
            Log.w(TAG, "The game's notification waits for the app to be seen", e)
        }
    }

    private fun gameEnvironment(context: Context, paths: Paths, driver: String): Map<String, String> {
        return Drivers.environment(context, driver) + PerformanceHints.environment(context, paths) + MEMORY +
               DetailedLogs.environment(context) + Drivers.overrides(context, driver)
    }

    /**
     * Termux:X11 runs its X server in a Java VM of its own (app_process), 40 MB more for a server that only needs Java
     * to announce itself to the screen.
     */
    private fun startXServer(context: Context, paths: Paths) {
        // A server that died with the app leaves these behind.
        paths.xSocket.delete()
        paths.xLock.delete()
        paths.screenSocket.delete()
        val pb = ProcessBuilder(paths.xServer.path, ":${Paths.DISPLAY}", "-ac")
        pb.environment().apply {
            remove("LD_PRELOAD")
            put("TMPDIR", paths.tmp.path)
            put("XKB_CONFIG_ROOT", paths.xkb.path)
            put("XLORIE_LIB", paths.xlorie.path)
            put("LORIE_SOCKET", paths.screenSocket.path)
            putAll(Drivers.xServerEnvironment(context, Drivers.chosen(context)))
            putAll(DetailedLogs.environment(context))
            putAll(DebugEnv.read(context, "x11"))
        }
        val server = pb.redirectErrorStream(true).start()
        xServer = server
        keepXServerLog(server, paths.x11Log)
        val deadline = System.currentTimeMillis() + X_START_TIMEOUT_MS
        while (!paths.xSocket.exists()) {
            if (!server.isAlive) throw IOException("The X server exited (${Program.Exit(server.exitValue())}); " +
                                                   "see ${paths.x11Log.name}")
            if (System.currentTimeMillis() > deadline) {
                // On a Galaxy A03s one still starting outlived destroy()'s SIGTERM and slowed the next start.
                server.destroyForcibly()
                throw IOException("The X server didn't start in ${X_START_TIMEOUT_MS / 1000} s")
            }
            Thread.sleep(X_POLL_MS)
        }
        ScreenLog.add("X server started")
    }

    private fun keepXServerLog(server: Process, log: File) = thread(name = "pocketfoundry-x11-log", isDaemon = true) {
        log.printWriter().use { out ->
            try {
                server.inputStream.bufferedReader().forEachLine {
                    if (ScreenLog.isScreenLine(it)) ScreenLog.add(it)
                    else {
                        out.println(it)
                        out.flush()
                    }
                }
            } catch (e: IOException) {
                // destroy() closes the X server's output while it's read.
            }
        }
    }

    private fun stopServers() {
        wm?.signal(OsConstants.SIGTERM)
        xServer?.destroy()
        wm = null
        xServer = null
    }

    @Synchronized
    private fun onGameExit(context: Context, game: Game, exit: Program.Exit) {
        if (game !== this.game) return
        LastRun.closed(context)
        val unstarted = if (game.noWindow && exit.signal != null) " as it opened no window" else ""
        val memory = game.memory.last?.takeIf { exit.status != 0 }?.let { "; last memory: $it" } ?: ""
        ScreenLog.add("game exited ($exit$unstarted)$memory")
        val quit = state == State.QUITTING || game.quitHung
        val failed = !quit && exit.status != 0
        stopServers()
        this.game = null
        // A game killed by a signal before its window opened had its driver crash starting.
        val noWindow = game.noWindow || failed && !game.windowOpened && exit.signal != null
        val log = if (failed && !noWindow) runCatching { Paths(context).gameLog.readText() }.getOrDefault("") else ""
        val failure = if (failed && !noWindow) GameEnding.failure(game.deviceLost, exit.signal, log) else null
        val stage = failure?.let { GameEnding.stage(log) }
        val settings = Settings(context)
        val name = Drivers.name(context, game.driver)
        val why = when {
            failure != null -> GameEnding.sentence(name, failure, stage)
            noWindow -> "$name didn't start."
            else -> null
        }
        val (lowered, outcome) = AutoChanges.around(context, { why }) {
            val lowered = GameEnding.lowerSprites(settings.spriteQuality, stage, failure)
            if (lowered != null) {
                ScreenLog.add("the game ${failure?.words} with ${Settings.spriteName(settings.spriteQuality)} sprites, " +
                              "${stage?.words}: the next game loads ${Settings.spriteName(lowered)} sprites on the same driver")
                settings.spriteQuality = lowered
            } else if (failure != null) ScreenLog.add("the driver ${failure.words}, ${stage?.words}: the next game passes it over")
            val outcome = when {
                game.testing -> null
                noWindow -> Drivers.Outcome.DIDNT_START
                lowered != null -> Drivers.Outcome.STOPPED
                failure != null -> Drivers.Outcome.FAILED
                failed -> Drivers.Outcome.STOPPED
                game.windowOpened -> Drivers.Outcome.RAN
                else -> null
            }
            outcome?.let { Drivers.record(context, game.driver, it) }
            lowered to outcome
        }
        val gameError = if (failed && !noWindow && failure == null) GameEnding.gameError(log) else null
        lastGame = Ending(game.driver, exit.takeIf { failed }, noWindow, failure, stage, gameError = gameError,
                          spritesLoweredTo = lowered)
        if (outcome == Drivers.Outcome.RAN) settings.played = true
        val quitLoading = if (!quit || noWindow || game.testing) null
            else GameEnding.quitLoading(GameEnding.stage(Paths(context).gameLog),
                                        (SystemClock.elapsedRealtime() - game.startedAt) / 1000)
        val result = if (quitLoading != null) GameResults.Outcome.QUIT_LOADING else outcome?.let(GameResults.Outcome::of)
        if (result != null) {
            val words = quitLoading ?: failure?.let {
                GameEnding.sentence(Drivers.name(context, game.driver), it, stage)
                    .let { ended -> lowered?.let { GameEnding.spritesLowered(ended, it) } ?: ended }
            } ?: gameError
            GameResults.finish(context, Paths(context), game.driver, result, words)
        }
        setState(State.STOPPED)
    }

    /**
     * Without a window or GL context Factorio doesn't exit: it spins with nothing on screen, deaf to SIGTERM.
     * Crashing before it has one (a driver failing as it starts), it symbolizes its stack trace for a minute or more,
     * in the dark.
     */
    private fun watchForNoWindow(game: Game, log: File) = thread(name = "pocketfoundry-game-window", isDaemon = true) {
        val deadline = System.currentTimeMillis() + WINDOW_TIMEOUT_MS
        while (game.program.isAlive && System.currentTimeMillis() < deadline) {
            val text = runCatching { log.readText() }.getOrDefault("")
            if (WINDOW_OPENED in text) {
                game.windowOpened = true
                return@thread
            }
            if (NO_WINDOW.any { it in text }) {
                game.noWindow = true
                if (CRASHED in text) logCrashFrames(game, log)
                game.program.kill()
                return@thread
            }
            Thread.sleep(LOG_POLL_MS)
        }
    }

    /**
     * Once Zink has lost the GPU, Factorio goes on with nothing to draw with: a black or frozen screen, and memory
     * growing by gigabytes (a Mali-G52 on PanVK-kbase went from 2 to 5.6 GB in 20 s). Once Factorio has crashed, it
     * writes its stack trace, then waits on a small desktop dialog over a black screen ("Unexpected error occurred
     * ... open the folder containing the log file?") that players can't make sense of. Quit from its own menu, Factorio
     * can hang instead of exiting (a Redmi Note 12 Pro on Turnip, still there 48 s after "Quitting: user-quit.").
     */
    private fun watchForFailure(game: Game, log: File) = thread(name = "pocketfoundry-game-failure", isDaemon = true) {
        var read = 0L
        var tail = ""
        var crashedAt = 0L
        var quittingAt = 0L
        while (game.program.isAlive) {
            if (quittingAt > 0 && state != State.QUITTING && System.currentTimeMillis() - quittingAt > QUIT_HANG_MS) {
                ScreenLog.add("Factorio quit but hadn't exited ${QUIT_HANG_MS / 1000} s later" +
                              waits(game.program.pid).let { if (it.isEmpty()) "" else " (its threads waiting in $it)" } +
                              ": game stopped")
                game.quitHung = true
                game.program.kill()
                return@thread
            }
            if (crashedAt > 0 && System.currentTimeMillis() - crashedAt > CRASH_TRACE_MS) {
                logCrashFrames(game, log)
                ScreenLog.add("Factorio crashed: game stopped")
                game.program.kill()
                return@thread
            }
            val new = runCatching {
                RandomAccessFile(log, "r").use { file ->
                    if (file.length() < read) read = 0
                    ByteArray((file.length() - read).toInt()).also { file.seek(read); file.readFully(it) }
                }
            }.getOrNull()
            if (new != null) {
                read += new.size
                // A line can be written across two polls.
                val text = tail + String(new)
                if (DEVICE_LOST in text) {
                    game.deviceLost = true
                    ScreenLog.add("the graphics driver lost the GPU: game stopped")
                    game.program.kill()
                    return@thread
                }
                if (crashedAt == 0L && CRASHED in text) crashedAt = System.currentTimeMillis()
                if (quittingAt == 0L && QUITTING in text) quittingAt = System.currentTimeMillis()
                if (crashedAt > 0 && CRASH_DIALOG in text) {
                    logCrashFrames(game, log)
                    ScreenLog.add("Factorio crashed: game stopped")
                    game.program.kill()
                    return@thread
                }
                tail = text.takeLast(MARKER_LENGTH)
            }
            Thread.sleep(DEVICE_POLL_MS)
        }
    }

    private fun logCrashFrames(game: Game, log: File) {
        synchronized(game) {
            if (game.crashLogged) return
            game.crashLogged = true
        }
        val deadline = System.currentTimeMillis() + CRASH_TRACE_WAIT_MS
        var text = runCatching { log.readText() }.getOrDefault("")
        while (CrashFrames.TRACE_DONE !in text && game.program.isAlive && System.currentTimeMillis() < deadline) {
            Thread.sleep(LOG_POLL_MS)
            text = runCatching { log.readText() }.getOrDefault("")
        }
        val maps = runCatching { File("/proc/${game.program.pid}/maps").readText() }.getOrDefault("")
        val frames = CrashFrames.frames(text, maps)
        if (frames.isNotEmpty()) ScreenLog.add("Factorio crashed in: " + frames.joinToString(" · "))
    }

    private fun waits(pid: Int): String = runCatching {
        File("/proc/$pid/task").listFiles().orEmpty()
            .mapNotNull { task -> runCatching { File(task, "wchan").readText().trim() }.getOrNull() }
            .filter { it.isNotEmpty() && it != "0" }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
            .joinToString(", ") { "${it.key} ${it.value}" }
    }.getOrDefault("")

    private fun setState(new: State) {
        state = new
        mainHandler.post { listeners.forEach { it() } }
    }
}
