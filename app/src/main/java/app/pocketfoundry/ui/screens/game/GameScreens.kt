package app.pocketfoundry.ui.screens.game

import app.pocketfoundry.ui.controller.KeyNames
import app.pocketfoundry.ui.controller.KeyOut
import app.pocketfoundry.ui.controller.KeySets
import app.pocketfoundry.core.controller.Input
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import com.termux.x11.MainActivity
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.ui.controller.ControllerView
import app.pocketfoundry.core.controller.Gamepads
import app.pocketfoundry.core.controller.InputBridge
import app.pocketfoundry.core.controller.InputUse
import app.pocketfoundry.core.controller.SteamController
import app.pocketfoundry.core.controller.keyboardConnected
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.game.CpuBoost
import app.pocketfoundry.core.game.FrameCounter
import app.pocketfoundry.core.stats.StatsSampler
import app.pocketfoundry.core.stats.batteryTemperature
import app.pocketfoundry.core.game.Session
import app.pocketfoundry.ui.controller.InputRouter
import app.pocketfoundry.ui.controller.PointerGestures
import app.pocketfoundry.ui.controller.TypingIntent
import app.pocketfoundry.core.system.mainHandler
import app.pocketfoundry.ui.kit.Backdrop
import app.pocketfoundry.ui.kit.MATCH
import app.pocketfoundry.ui.kit.dpi
import app.pocketfoundry.ui.kit.shown
import java.lang.ref.WeakReference
import java.util.WeakHashMap

object GameScreens : Application.ActivityLifecycleCallbacks {
    private const val CONNECT_TIMEOUT_MS = 20_000L
    private const val CONNECT_POLL_MS = 250L
    private val screens = WeakHashMap<Activity, GameScreen>()
    private var resumed = WeakReference<Activity>(null)

    fun openEditor() {
        editorRequested = true
    }

    private var editorRequested = false

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(this)
        Session.addListener {
            if (Session.inGame) return@addListener
            editorRequested = false
            // The game has its own task: finishing it alone wouldn't bring the launcher back.
            resumed.get()?.let { toLauncher(it) }
            screens.keys.toList().forEach { it.finish() }
        }
    }

    override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) {
        if (activity !is MainActivity) return
        // Back from Recents after the game ended in the background: the X server went with it.
        if (!Session.inGame) {
            ScreenLog.add("game screen opened after the game ended; back to the launcher")
            toLauncher(activity)
            activity.finish()
            return
        }
        screens[activity] = GameScreen(activity)
        ScreenLog.add("game screen opened")
        watchConnection(activity)
    }

    private fun watchConnection(activity: MainActivity) {
        val since = SystemClock.uptimeMillis()
        fun check() {
            if (activity.isDestroyed) return
            if (activity.lorieView.connected()) return ScreenLog.add("game screen connected")
            if (SystemClock.uptimeMillis() - since > CONNECT_TIMEOUT_MS) {
                val socket = Paths(activity).screenSocket.exists()
                return ScreenLog.add("game screen still not connected after ${CONNECT_TIMEOUT_MS / 1000} s; " +
                                     "the X server's socket " + if (socket) "is there" else "isn't there")
            }
            mainHandler.postDelayed(::check, CONNECT_POLL_MS)
        }
        mainHandler.post(::check)
    }

    override fun onActivityStarted(activity: Activity) {
        if (activity !is MainActivity) return
        Session.resume()
        screens[activity]?.view?.reload()
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity !is MainActivity) return
        resumed = WeakReference(activity)
        ScreenLog.add("game screen shown")
        Session.keepAlive(activity)
        CpuBoost.start(activity)
        val screen = screens[activity]
        screen?.resume()
        screen?.keyboardBackOnResume(activity)
        screen?.border?.apply()
        screen?.showOverlay(activity)
        if (editorRequested) {
            editorRequested = false
            screen?.view?.startEditing()
        }
    }

    override fun onActivityPaused(activity: Activity) {
        if (activity is MainActivity) ScreenLog.add("game screen hidden")
        if (resumed.get() === activity) resumed.clear()
        if (activity is MainActivity) CpuBoost.stop()
        screens[activity]?.pause()
    }

    override fun onActivityStopped(activity: Activity) {
        if (activity is MainActivity && Settings(activity).pauseInBackground) Session.pause()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {
        screens.remove(activity)?.close()
    }
}

private const val KEYBOARD_BACK_MS = 300L
/** A slow phone's Factorio can take a second to open the box a tap or a button asked for. */
private const val TYPING_AFTER_INPUT_MS = 2000L

private class GameScreen(activity: MainActivity) {
    private val input = Session.input
    private val settings = Settings(activity)
    private var keyboardBack = Runnable {}
    private val typing = TypingIntent(TYPING_AFTER_INPUT_MS)
    private var keyboardUp = false
    private val overlay = OverlayView(activity, StatsSampler(FrameCounter(Paths(activity).frames), gamePid = { Session.gamePid },
                                                             temperature = { batteryTemperature(activity.applicationContext) },
                                                             gpuMemory = Paths(activity).gpuMemory))
        .apply { keys = input == Input.KEYS }
    val view = ControllerView(activity, input, overlay) { overlay.sprites = it }
    private val gestures = PointerGestures(activity, input, view.gestureOut) {
        if (settings.vibration) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }
    private val launcher = { toLauncher(activity) }
    private var padsInHand = false
    private var steamInHand = false
    private val pads = Gamepads(activity, launcher) { padsInHand = it; inHand() }
    private val steam = SteamController(activity, launcher) { steamInHand = it; inHand() }
    val border = GameBorder(activity)

    init {
        activity.addContentView(view, ViewGroup.LayoutParams(MATCH, MATCH))
        activity.addContentView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                                                                  ViewGroup.LayoutParams.WRAP_CONTENT,
                                                                  Gravity.TOP or Gravity.START))
        overlay.shown = false
        view.onKeyboard = { activity.lorieView.toggleKeyboardVisible() }
        InputBridge.onTextInput = { on -> mainHandler.post { textInput(activity, on) } }
        keyboardBack = Runnable { if (InputBridge.textInputOn) showKeyboard(activity, true) }
        if (input == Input.KEYS) {
            val keys = KeyOut { code, down ->
                // X takes a button's place from the pointer's.
                if (KeyNames.isMouse(code)) activity.lorieView.sendMouseEvent(0f, 0f, KeyNames.button(code), down, false)
                else activity.lorieView.sendKeyEvent(0, code, down)
            }
            view.keyOut = keys
            // In a window filling the screen, a tooltip of what the cursor was on stays, and the overlay covers the
            // window's title.
            gestures.parkAfterTap = { view.windowOpen }
            view.onSetShown = {
                overlay.aside = it == KeySets.WINDOW
                if (it == KeySets.WINDOW) gestures.parkCursor()
            }
        }
        // A real keyboard's keys reach X before the window.
        takeKeysFirst(activity) { event -> InputUse.key(event); pads.key(event) }
        activity.window.callback = InputRouter(activity.window.callback, view, gestures, pads::key, pads::motion, launcher,
                                               panelOpen = { view.panelOpen }, closePanel = view::closePanel,
                                               onGameTouch = ::keyboardAfterTouch,
                                               onInput = { typing.input(SystemClock.uptimeMillis()) })
    }

    fun showOverlay(activity: MainActivity) = overlay.show(settings, activity.dpi(settings.border))

    fun resume() = steam.start()

    private fun inHand() {
        view.padInHand = padsInHand || steamInHand
    }

    // Lizard mode back on outside the game: the controller is the mouse and keyboard there.
    fun pause() {
        view.releaseAll()
        gestures.cancel()
        pads.release()
        steam.stop()
    }

    // A tap that takes the focus off the box turns text input off a frame or two later: shown at once, the keyboard
    // would flash.
    private fun keyboardAfterTouch() {
        if (!InputBridge.textInputOn) return
        mainHandler.removeCallbacks(keyboardBack)
        mainHandler.postDelayed(keyboardBack, KEYBOARD_BACK_MS)
    }

    private fun textInput(activity: MainActivity, on: Boolean) {
        if (on && !typing.asked(SystemClock.uptimeMillis())) return
        showKeyboard(activity, on)
    }

    // Android drops a keyboard asked for before the window has focus, which comes after onResume.
    fun keyboardBackOnResume(activity: MainActivity) {
        if (!InputBridge.textInputOn || !keyboardUp) return
        val lorie = activity.lorieView
        if (lorie.hasWindowFocus()) return showKeyboard(activity, true)
        lorie.viewTreeObserver.addOnWindowFocusChangeListener(object : ViewTreeObserver.OnWindowFocusChangeListener {
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                if (!hasFocus) return
                lorie.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                if (InputBridge.textInputOn) showKeyboard(activity, true)
            }
        })
    }

    fun showKeyboard(activity: MainActivity, visible: Boolean) {
        keyboardUp = visible
        if (input == Input.KEYBOARD || keyboardConnected(activity)) return
        activity.lorieView.setKeyboardVisible(visible)
    }

    fun close() {
        InputBridge.onTextInput = null
        mainHandler.removeCallbacks(keyboardBack)
        pads.close()
        steam.stop()
    }

    /**
     * Termux:X11 sends keys to X before the window sees them (LorieView.dispatchKeyEventPreIme -> mLorieKeyListener).
     */
    private fun takeKeysFirst(activity: MainActivity, look: (KeyEvent) -> Boolean) {
        val keys = activity.mLorieKeyListener
        val ours = View.OnKeyListener { view, code, event -> look(event) || keys.onKey(view, code, event) }
        activity.mLorieKeyListener = ours
        activity.lorieView.setOnKeyListener(ours)
    }
}

private class GameBorder(private val activity: MainActivity) {
    private val frame: FrameLayout = activity.findViewById(com.termux.x11.R.id.frame)
    private val game = activity.lorieView
    private val backdrop = Backdrop(activity, DIM, soft = true)

    init {
        backdrop.view.shown = false
        frame.addView(backdrop.view, 0, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    fun apply() {
        val border = activity.dpi(Settings(activity).border)
        val params = game.layoutParams as FrameLayout.LayoutParams
        if (params.leftMargin != border) {
            params.setMargins(border, border, border, border)
            game.layoutParams = params
        }
        backdrop.view.shown = border > 0
        if (border > 0) backdrop.load()
    }

    private companion object {
        const val DIM = 0x80000000.toInt()
    }
}

private fun toLauncher(activity: Activity) = activity.startActivity(Intent(activity, LauncherActivity::class.java)
    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
