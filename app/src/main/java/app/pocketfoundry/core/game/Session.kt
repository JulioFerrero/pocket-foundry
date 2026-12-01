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
import app.pocketfoundry.core.drivers.CheckRecord
import app.pocketfoundry.core.drivers.DriverCheck
import app.pocketfoundry.core.drivers.DriverRecords
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.GraphicsDefaults
import app.pocketfoundry.core.drivers.Recommender
import app.pocketfoundry.core.drivers.Route
import app.pocketfoundry.core.game.GameLogWatch.Stop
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
import app.pocketfoundry.core.system.Settings.ScreenControls
import app.pocketfoundry.core.system.Settings.SpriteQuality
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.X11Prefs
import app.pocketfoundry.core.system.mainHandler
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

object Session {
    enum class State { STOPPED, RUNNING, PAUSED, QUITTING }

    private val TOOL_NAME = Regex("[a-z0-9-]+")

    private const val KILL_AFTER_MS = 10_000L
    /**
     * glibc keeps the blocks the game frees for later. Giving back those of 1 MB and more, loading the sprites peaked
     * 18% lower on a vivo X200 Ultra (1.69 GB -> 1.39), and the game held 23% less once loaded.
     */
    private val MEMORY = mapOf("GLIBC_TUNABLES" to
                                   "glibc.malloc.mmap_threshold=1048576:glibc.malloc.trim_threshold=1048576")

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
    @Volatile var lastGame: GameEnding.Ending? = null
        private set

    private class Game(val program: Program, val driver: String, val testing: Boolean, val memory: MemoryWatch) {
        val startedAt = SystemClock.elapsedRealtime()
        val watch = GameLogWatch(startedAt)
    }

    /** A driver check takes minutes, and Android calls a main thread that waits 5 s not responding (ANR). */
    private val setup = Any()
    private val lock = Any()
    @Volatile private var game: Game? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    val gamePid: Int? get() = game?.program?.pid

    private val playing: Game? get() = game?.takeIf { state != State.STOPPED }

    fun addListener(listener: () -> Unit) = listeners.add(listener)
    fun removeListener(listener: () -> Unit) = listeners.remove(listener)

    /** A new game may start before Android has said why the app went down, and write over its logs. */
    fun checkLastRun(context: Context) {
        val app = context.applicationContext
        thread(name = "pocketfoundry-last-run", isDaemon = true) {
            GameResults.sendKept(app)
            val ending = LastRun.check(app) ?: return@thread
            synchronized(setup) {
                if (inGame) return@thread
                lastGame = ending
                GameResults.finish(app, Paths(app), ending.driver, GameResults.Outcome.APP_CLOSED, ending.closedBy)
            }
            mainHandler.post { listeners.forEach { it() } }
        }
    }

    fun start(context: Context, gameArgs: List<String>, onStep: (String, Float) -> Unit = { _, _ -> }) {
        synchronized(setup) {
            if (inGame) return
            val paths = Paths(context)
            Runtime.prepare(context)
            ScreenLog.begin(context, Drivers.chosen(context))
            LastRun.opened(context, paths, Drivers.chosen(context))
            startBridges(context, paths)
            try {
                XServer.start(paths, xServerEnvironment(context))
                val driver = driverForGame(context, paths, onStep)
                ScreenLog.playing(driver)
                XServer.startWindowManager(paths)
                launchGame(context, paths, driver, gameArgs)
            } catch (e: Exception) {
                // A game already launched: its ending says nothing about the driver.
                synchronized(lock) {
                    game?.let {
                        game = null
                        it.program.kill()
                        setState(State.STOPPED)
                    }
                }
                XServer.stop()
                LastRun.closed(context)
                throw e
            }
        }
    }

    fun setUpDriver(context: Context, onStep: (String, Float) -> Unit = { _, _ -> }): String = synchronized(setup) {
        check(!inGame) { "Quit the game first." }
        try {
            driverForGame(context, Paths(context), onStep)
        } finally {
            XServer.stop()
        }
    }

    private fun driverForGame(context: Context, paths: Paths, onStep: (String, Float) -> Unit): String {
        var failedCheck: String? = null
        return AutoChanges.around(context, { failedCheck }) {
            findDriver(context, paths, onStep) { failedCheck = it }
        }
    }

    private fun findDriver(context: Context, paths: Paths, onStep: (String, Float) -> Unit,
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
                    Log.i(TAG, if (found.passed) "$name passed, but $nextName comes first now: ${found.summary}"
                               else "$name can't play here: ${found.summary}")
                    if (!found.passed) onFailedCheck("$name failed its check on this phone.")
                    continue
                }
            }
            val other = Recommender.toTime(context) ?: return driver
            checkNow(context, paths, other, gameEnvironment(context, paths, other), onStep)
            val faster = Drivers.chosen(context)
            if (faster == driver) return driver
            Log.i(TAG, "${Drivers.name(context, faster)} drew the speed test faster: chosen")
        }
    }

    private fun checkNow(context: Context, paths: Paths, driver: String, environment: Map<String, String>,
                         onStep: (String, Float) -> Unit): CheckRecord {
        if (!Runtime.isInstalled(context)) onStep("Getting ready", 0f)
        Runtime.prepare(context)
        if (!XServer.running) XServer.start(paths, xServerEnvironment(context))
        val name = Drivers.name(context, driver)
        return DriverCheck.runCheck(context, paths, driver, environment) { step, done ->
            onStep("Checking $name: $step", done)
        }
    }

    fun checkDriver(context: Context, driver: String, onStep: (String, Float) -> Unit = { _, _ -> }): CheckRecord =
        synchronized(setup) {
            check(!inGame) { "Quit the game first." }
            val paths = Paths(context)
            try {
                checkNow(context, paths, driver, gameEnvironment(context, paths, driver), onStep)
            } finally {
                XServer.stop()
            }
        }

    fun pause() {
        synchronized(lock) {
            val game = playing ?: return
            if (state != State.RUNNING) return
            game.program.signal(OsConstants.SIGSTOP)
            ScreenLog.add("game paused: the app is in the background")
            setState(State.PAUSED)
        }
    }

    fun resume() {
        synchronized(lock) {
            val game = playing ?: return
            if (state != State.PAUSED) return
            game.program.signal(OsConstants.SIGCONT)
            ScreenLog.add("game resumed")
            setState(State.RUNNING)
        }
    }

    /** Factorio quits cleanly on SIGTERM, in a few seconds, but doesn't save. */
    fun quit() {
        synchronized(lock) {
            val game = playing?.program ?: return
            if (state == State.QUITTING || !game.isAlive) return
            game.signal(OsConstants.SIGCONT)
            game.signal(OsConstants.SIGTERM)
            setState(State.QUITTING)
            // A game hung in the GPU driver ignores SIGTERM.
            mainHandler.postDelayed({ if (game.isAlive) game.kill() }, KILL_AFTER_MS)
        }
    }

    /**
     * Some phones' cleaners (OPPO's, realme's, Xiaomi's) kill the app a second or two later, before the game has ended.
     */
    fun quitBySwipe(context: Context) {
        synchronized(lock) {
            val game = playing ?: return
            LastRun.quit(context)
            if (game.watch.windowOpened && !game.testing) GameResults.keep(context, game.driver)
            quit()
        }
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
        val settings = Settings(context)
        input = inputMode(context, settings)
        val testProgram = DebugEnv.read(context, "test")["program"]?.takeIf { it.matches(TOOL_NAME) }
        val testing = testProgram != null
        val command = if (testProgram != null) listOf(paths.program(testProgram).path)
                      else listOf(paths.gameBinary.path, "--config", paths.config.path) + gameArgs
        val route = Route.of(paths, driver)
        val applied = withCheck(context, paths, driver, testing)
        // The game's config and its UI scale follow the graphics and resolution.
        if (!testing) GraphicsDefaults.useSpeedTest(context, driver)
        val low = settings.spriteQuality == SpriteQuality.LOW
        writeConfig(context, paths, driver, route, applied, settings.fastStart, low)
        val environment = if (low) LowSprites.over(applied.environment, paths.lowSprites.path) else applied.environment
        val uiScale = "%.4f".format(Locale.ROOT, X11Prefs(context).uiScale)
        val started = Program.start(paths, command, paths.gameLog,
                                    Sdl.environment(paths) + environment + ("SDL_VIDEO_X11_SCALING_FACTOR" to uiScale),
                                    route.libraryPath(paths, driver))
        val game = Game(started, driver, testing, MemoryWatch.start(paths, started))
        // Known before anything else can fail, so that the failed start stops it.
        synchronized(lock) { this.game = game }
        LastRun.launched(context, driver)
        ScreenLog.add("game started")
        if (!testing) GameResults.start(context, paths, driver, input)
        synchronized(lock) {
            lastGame = null
            setState(State.RUNNING)
        }
        val app = context.applicationContext
        thread(name = "pocketfoundry-game-exit", isDaemon = true) { onGameExit(app, game, started.waitFor()) }
        game.watch.start(started, paths.gameLog) { state == State.QUITTING }
        keepAlive(context)
    }

    private fun inputMode(context: Context, settings: Settings): Input {
        val controller = gamepadConnected(context)
        return when {
            keyboardConnected(context) && !controller -> Input.KEYBOARD
            !controller && (settings.controls == ScreenControls.MOUSE_AND_KEYS ||
                            DebugEnv.read(context, "app")["keyboard"] == "1") -> Input.KEYS
            else -> Input.PAD
        }
    }

    private fun withCheck(context: Context, paths: Paths, driver: String, testing: Boolean): DriverCheck.Applied {
        val environment = gameEnvironment(context, paths, driver)
        if (testing) return DriverCheck.Applied(environment)
        val applied = DriverCheck.applied(context, paths, driver, environment)
        if (applied.opens) return applied
        val name = Drivers.name(context, driver)
        AutoChanges.around(context, { "$name gives no OpenGL on this phone." }) {
            Drivers.record(context, driver, Drivers.Outcome.DIDNT_START)
            // Before 0.8.17 Mesa fell back to the CPU on its own, so a player may have picked one that "worked".
            if (DriverRecords.choice(context) == driver) Drivers.choose(context, null)
        }
        ScreenLog.add("not started: the driver gives no OpenGL, the next game skips it")
        throw NoOpenGL(name)
    }

    private fun writeConfig(context: Context, paths: Paths, driver: String, route: Route,
                            applied: DriverCheck.Applied, fastStart: Boolean, low: Boolean) {
        val atlasCache = fastStart && applied.keepsCache
        val maker = DriverCheck.cacheMaker(context, driver)
        AtlasCache.prepare(context, paths, if (low) LowSprites.cacheMaker(maker) else maker, atlasCache)
        val compression = Drivers.compression(paths, driver, applied.gpuCompression, applied.environment)
        FactorioConfig.write(context, paths, keyboard, if (low) LowSprites.compression(compression) else compression,
                             atlasCache, route == Route.MOBILEGLUES)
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

    private fun xServerEnvironment(context: Context) = Drivers.xServerEnvironment(context, Drivers.chosen(context)) +
        DetailedLogs.environment(context) + DebugEnv.read(context, "x11")

    private fun onGameExit(context: Context, game: Game, exit: Program.Exit) {
        synchronized(setup) {
            val quit = claim(game) ?: return
            LastRun.closed(context)
            val noWindow = game.watch.stopped == Stop.NO_WINDOW
            val unstarted = if (noWindow && exit.signal != null) " as it opened no window" else ""
            val memory = game.memory.last?.takeIf { exit.status != 0 }?.let { "; last memory: $it" } ?: ""
            ScreenLog.add("game exited ($exit$unstarted)$memory")
            XServer.stop()
            val paths = Paths(context)
            val settings = Settings(context)
            val played = GameEnding.Played(exit, quit, game.testing, game.watch.windowOpened, noWindow,
                                           deviceLost = game.watch.stopped == Stop.LOST_GPU)
            val verdict = GameEnding.verdict(game.driver, played, settings.spriteQuality) {
                runCatching { paths.gameLog.readText() }.getOrDefault("")
            }
            val name = Drivers.name(context, game.driver)
            AutoChanges.around(context, { GameEnding.cause(verdict.ending, name) }) { react(context, verdict, settings) }
            lastGame = verdict.ending
            if (verdict.outcome == Drivers.Outcome.RAN) settings.played = true
            report(context, paths, game, verdict, quit, name)
            setState(State.STOPPED)
        }
    }

    private fun claim(game: Game): Boolean? = synchronized(lock) {
        if (game !== this.game) return null
        this.game = null
        state == State.QUITTING || game.watch.stopped == Stop.QUIT_HUNG
    }

    private fun react(context: Context, verdict: GameEnding.Verdict, settings: Settings) {
        val ending = verdict.ending
        val failure = ending.failure
        val lowered = ending.spritesLoweredTo
        if (lowered != null) {
            ScreenLog.add("the game ${failure?.words} with ${settings.spriteQuality.label} sprites, " +
                          "${ending.stage?.words}: the next game loads ${lowered.label} sprites on the " +
                          "same driver")
            settings.spriteQuality = lowered
        } else if (failure != null) {
            ScreenLog.add("the driver ${failure.words}, ${ending.stage?.words}: the next game passes it over")
        }
        verdict.outcome?.let { Drivers.record(context, ending.driver, it) }
    }

    private fun report(context: Context, paths: Paths, game: Game, verdict: GameEnding.Verdict, quit: Boolean,
                       driverName: String) {
        val quitLoading = if (!quit || verdict.ending.noWindow || game.testing) null
            else GameEnding.quitLoading(GameEnding.stage(paths.gameLog),
                                        (SystemClock.elapsedRealtime() - game.startedAt) / 1000)
        val result = when {
            quitLoading != null -> GameResults.Outcome.QUIT_LOADING
            else -> verdict.outcome?.let(GameResults.Outcome::of)
        } ?: return
        GameResults.finish(context, paths, game.driver, result,
                           quitLoading ?: GameEnding.describe(verdict.ending, driverName))
    }

    private fun setState(new: State) {
        state = new
        mainHandler.post { listeners.forEach { it() } }
    }
}
