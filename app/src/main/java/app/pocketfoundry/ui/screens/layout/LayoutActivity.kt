package app.pocketfoundry.ui.screens.layout

import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import app.pocketfoundry.core.controller.Input
import app.pocketfoundry.core.game.FrameCounter
import app.pocketfoundry.core.stats.StatsSampler
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.ui.controller.ControllerView
import app.pocketfoundry.ui.kit.Backdrop
import app.pocketfoundry.ui.kit.Dropdown
import app.pocketfoundry.ui.kit.MATCH
import app.pocketfoundry.ui.kit.edgeToEdge
import app.pocketfoundry.ui.kit.immersive
import app.pocketfoundry.ui.kit.onBack
import app.pocketfoundry.ui.kit.shown
import app.pocketfoundry.ui.screens.game.OverlayView

// The game's screen is Android's own size and edge to edge.
class LayoutActivity : ComponentActivity() {
    private lateinit var view: ControllerView
    private val location = IntArray(2)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        edgeToEdge()
        val settings = Settings(this)
        val input = when (settings.controls) {
            Settings.ScreenControls.GAMEPAD -> Input.PAD
            Settings.ScreenControls.MOUSE_AND_KEYS -> Input.KEYS
        }
        val backdrop = Backdrop(this)
        val overlay = OverlayView(this, StatsSampler(FrameCounter(Paths(this).frames), gamePid = { null },
                                                     temperature = { null }, gpuLoad = null)).apply {
            keys = input == Input.KEYS
            shown = settings.overlayStyle != Settings.Overlay.OFF
            style = settings.overlayStyle
            stats = settings.overlayStats
        }
        view = ControllerView(this, input, overlay) { overlay.sprites = it }
        view.onEditorDone = ::finish
        setContentView(FrameLayout(this).apply {
            addView(backdrop.view, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                                                  Gravity.TOP or Gravity.START))
        })
        if (overlay.shown) overlay.post(overlay::place)
        view.startEditing()
        backdrop.load()
        onBack {
            back()
            true
        }
    }

    override fun onResume() {
        super.onResume()
        immersive()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (view.panelOpen) return super.dispatchTouchEvent(event)
        view.getLocationInWindow(location)
        val index = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
                view.pointerDown(event.getPointerId(index), event.getX(index) - location[0], event.getY(index) - location[1])
            MotionEvent.ACTION_MOVE -> for (i in 0 until event.pointerCount) {
                view.pointerMove(event.getPointerId(i), event.getX(i) - location[0], event.getY(i) - location[1])
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> view.pointerUp(event.getPointerId(index))
            MotionEvent.ACTION_CANCEL -> view.releaseAll()
        }
        return true
    }

    private fun back() {
        when {
            Dropdown.dismissOpen() -> {}
            view.panelOpen -> view.closePanel()
            else -> view.finishEditing()
        }
    }
}
