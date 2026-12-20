package app.pocketfoundry.ui.controller

import android.os.SystemClock
import android.view.ViewConfiguration
import app.pocketfoundry.core.controller.Input
import app.pocketfoundry.core.controller.PadAxis
import app.pocketfoundry.core.controller.PadButton
import app.pocketfoundry.core.controller.VirtualPad
import app.pocketfoundry.core.controller.VirtualPad.Source.GESTURES
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.mainHandler
import app.pocketfoundry.ui.kit.dp
import com.termux.x11.MainActivity
import com.termux.x11.input.InputStub
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sign

/** In controller mode Factorio's mouse clicks only in menus. */
class PointerGestures(activity: MainActivity, input: Input, out: GestureOut, private val onLongPress: () -> Unit) {
    private val settings = Settings(activity)
    private val lorie = activity.lorieView
    /** Termux:X11 letterboxes the X screen in its view. */
    private val renderData = activity.mInputHandler.mRenderData
    private val config = ViewConfiguration.get(lorie.context)
    private val slop = config.scaledTouchSlop.toFloat()
    /** Android's slop let a nudge of a belt or two snap back and click (#96). */
    private val tapSlop = slop / 2
    private val doubleTapSlop = config.scaledDoubleTapSlop.toFloat()
    private val doubleTapMs = ViewConfiguration.getDoubleTapTimeout().toLong()
    private val scrollStep = lorie.context.dp(SCROLL_STEP_DP)
    private val location = IntArray(2)
    private val mapped = FloatArray(2)

    private val target = when (input) {
        Input.PAD -> PadTarget()
        Input.KEYS -> KeysTarget(out)
        Input.KEYBOARD -> MouseTarget()
    }
    /** While a window fills the screen, the cursor would keep the tooltip of what it was left on. */
    var parkAfterTap: (() -> Boolean)? = null
    private val park = Runnable {
        lorie.getLocationInWindow(location)
        moveTo(location[0].toFloat(), location[1].toFloat())
    }

    private val fingers = ArrayList<Int>(ControllerView.POINTER_IDS)
    private val xs = FloatArray(ControllerView.POINTER_IDS)
    private val ys = FloatArray(ControllerView.POINTER_IDS)
    private var downX = 0f
    private var downY = 0f
    private var heldMouse = InputStub.BUTTON_UNDEFINED
    private val holding get() = heldMouse != InputStub.BUTTON_UNDEFINED || target.holding
    private var lastTapAt = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var mode = Mode.ONE
    private var twoFingerStart = 0L
    private var spanRef = 0f
    private var midStartX = 0f
    private var midStartY = 0f
    private var scrollRef = 0f

    private var trackpad = false
    private var speed = 1f
    private var cursorX = -1f
    private var cursorY = -1f
    private var cursorDownX = 0f
    private var cursorDownY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragged = false
    private var carrying = false
    private val aimX get() = if (trackpad) cursorX else downX
    private val aimY get() = if (trackpad) cursorY else downY
    private val canHold get() = fingers.size == 1 && !holding && mode == Mode.ONE

    private val longPress = Runnable {
        if (canHold && target.longPress()) onLongPress()
    }

    /**
     * After a tap that picks an item from the quickbar, a finger straight back down to move the cursor away put the
     * item back when the button was held at once (#96).
     */
    private val doubleTapHold = Runnable {
        if (canHold && target.holdAfterDoubleTap()) onLongPress()
    }

    fun parkCursor() {
        if (settings.touch == Settings.Touch.TRACKPAD || fingers.isNotEmpty()) return
        mainHandler.removeCallbacks(park)
        park.run()
    }

    fun down(id: Int, x: Float, y: Float, box: Boolean = false) {
        fingers += id
        xs[id] = x
        ys[id] = y
        when {
            fingers.size == 1 -> firstFingerDown(x, y, box)
            fingers.size == 2 && !holding && mode == Mode.ONE -> secondFingerDown()
            fingers.size == 3 && mode == Mode.UNDECIDED && target.takesThreeFingers -> mode = Mode.THREE
        }
    }

    fun move(id: Int, x: Float, y: Float) {
        if (id !in fingers) return
        xs[id] = x
        ys[id] = y
        if (mode != Mode.ONE) {
            if (fingers.size >= 2 && mode != Mode.THREE) twoFingerMove()
            return
        }
        if (fingers.size != 1) return
        if (trackpad) {
            trackpadMove(x, y)
        } else if (holding || carrying) {
            moveTo(x, y)
        } else if (hypot(x - downX, y - downY) > slop) {
            stopWaiting()
            press(InputStub.BUTTON_LEFT, downX, downY)
            moveTo(x, y)
        }
    }

    fun up(id: Int, x: Float, y: Float) {
        xs[id] = x
        ys[id] = y
        when {
            mode == Mode.THREE -> threeFingerUp()
            mode != Mode.ONE -> twoFingerUp()
            fingers.size == 1 -> oneFingerUp(x, y)
        }
        fingers -= id
        if (fingers.isEmpty()) mode = Mode.ONE
    }

    fun cancel() {
        stopWaiting()
        mainHandler.removeCallbacks(park)
        release()
        target.cancel()
        fingers.clear()
        mode = Mode.ONE
        carrying = false
    }

    private fun firstFingerDown(x: Float, y: Float, box: Boolean) {
        mainHandler.removeCallbacks(park)
        downX = x
        downY = y
        trackpad = box || settings.touch == Settings.Touch.TRACKPAD
        speed = settings.trackpadSpeed / 100f
        val buttons = target.heldButtons()
        carrying = buttons.isNotEmpty()
        when {
            trackpad -> trackpadDown(x, y)
            carrying -> carryTo(x, y, buttons)
            else -> moveTo(x, y)
        }
        if (carrying) return
        val doubleTap =
            SystemClock.uptimeMillis() - lastTapAt < doubleTapMs &&
            hypot(x - lastTapX, y - lastTapY) < doubleTapSlop
        if (doubleTap) {
            lastTapAt = 0
            if (target.doubleTapped()) return
        }
        if (settings.longPress > 0) mainHandler.postDelayed(longPress, settings.longPress.toLong())
    }

    private fun stopWaiting() {
        mainHandler.removeCallbacks(longPress)
        mainHandler.removeCallbacks(doubleTapHold)
    }

    private fun secondFingerDown() {
        stopWaiting()
        mode = Mode.UNDECIDED
        twoFingerStart = SystemClock.uptimeMillis()
        spanRef = span()
        midStartX = midX()
        midStartY = midY()
    }

    private fun oneFingerUp(x: Float, y: Float) {
        stopWaiting()
        if (carrying) {
            // Parked, the cursor would drag the keys' held buttons across.
            carrying = false
            return
        }
        if (holding) {
            release()
        } else if (trackpad) {
            if (dragged) return
            moveCursor(cursorDownX, cursorDownY)   // a tap wobbles
            tapped(x, y)
        } else {
            moveTo(x, y)
            tapped(x, y)
        }
        // The game takes the click where the cursor was first.
        if (!trackpad && parkAfterTap?.invoke() == true) mainHandler.postDelayed(park, PARK_MS)
    }

    private fun tapped(x: Float, y: Float) {
        click(InputStub.BUTTON_LEFT)
        lastTapAt = SystemClock.uptimeMillis()
        lastTapX = x
        lastTapY = y
    }

    private fun twoFingerUp() {
        if (mode == Mode.UNDECIDED && quick()) target.twoFingerTap()
        mode = Mode.LIFTED   // the other finger's lift would tap again
    }

    private fun threeFingerUp() {
        if (quick()) target.threeFingerTap()
        mode = Mode.LIFTED
    }

    private fun quick() = SystemClock.uptimeMillis() - twoFingerStart < TAP_MS

    private fun twoFingerMove() {
        val span = span()
        val midX = midX()
        val midY = midY()
        if (mode == Mode.UNDECIDED) {
            val threshold = 2 * slop
            mode = when {
                abs(span - spanRef) > threshold -> Mode.PINCH
                hypot(midX - midStartX, midY - midStartY) > threshold -> Mode.SCROLL
                else -> return
            }
            spanRef = span
            scrollRef = midY
            if (!trackpad) moveTo(midX, midY)   // the map view zooms around the pointer
        }
        when (mode) {
            Mode.PINCH -> {
                val steps = (ln(span / spanRef) / ln(ZOOM_STEP)).toInt()
                if (steps != 0) {
                    target.zoom(steps)
                    spanRef *= ZOOM_STEP.pow(steps)
                }
            }
            Mode.SCROLL -> {
                val steps = ((scrollRef - midY) / scrollStep).toInt()
                if (steps != 0) {
                    wheel(steps)
                    scrollRef -= steps * scrollStep
                }
            }
            else -> {}
        }
    }

    private fun trackpadDown(x: Float, y: Float) {
        lastX = x
        lastY = y
        dragged = false
        if (cursorX < 0) {
            lorie.getLocationInWindow(location)
            moveCursor(location[0] + lorie.width / 2f, location[1] + lorie.height / 2f)
        }
        cursorDownX = cursorX
        cursorDownY = cursorY
    }

    private fun trackpadMove(x: Float, y: Float) {
        if (!dragged && hypot(x - downX, y - downY) > tapSlop) {
            dragged = true
            stopWaiting()
        }
        moveCursor(cursorX + (x - lastX) * speed, cursorY + (y - lastY) * speed)
        lastX = x
        lastY = y
    }

    /** A jump with [buttons] held lays a belt from where the cursor was. */
    private fun carryTo(x: Float, y: Float, buttons: IntArray) {
        for (b in buttons) lorie.sendMouseEvent(0f, 0f, KeyNames.button(b), false, false)
        moveTo(x, y)
        for (b in buttons) lorie.sendMouseEvent(0f, 0f, KeyNames.button(b), true, false)
    }

    private fun moveCursor(x: Float, y: Float) {
        lorie.getLocationInWindow(location)
        cursorX = x.coerceIn(location[0].toFloat(), (location[0] + lorie.width - 1).toFloat())
        cursorY = y.coerceIn(location[1].toFloat(), (location[1] + lorie.height - 1).toFloat())
        moveTo(cursorX, cursorY)
    }

    private fun span() = hypot(xs[fingers[0]] - xs[fingers[1]], ys[fingers[0]] - ys[fingers[1]])
    private fun midX() = (xs[fingers[0]] + xs[fingers[1]]) / 2
    private fun midY() = (ys[fingers[0]] + ys[fingers[1]]) / 2

    private fun moveTo(x: Float, y: Float) {
        cursorX = x
        cursorY = y
        lorie.getLocationInWindow(location)
        renderData.mapScreenPoint(x - location[0], y - location[1], mapped)
        lorie.sendMouseEvent(mapped[0], mapped[1], InputStub.BUTTON_UNDEFINED, false, false)
    }

    private fun press(button: Int, x: Float, y: Float) {
        moveTo(x, y)
        lorie.sendMouseEvent(0f, 0f, button, true, false)
        heldMouse = button
    }

    private fun release() {
        if (heldMouse != InputStub.BUTTON_UNDEFINED) lorie.sendMouseEvent(0f, 0f, heldMouse, false, false)
        heldMouse = InputStub.BUTTON_UNDEFINED
        target.release()
    }

    private fun click(button: Int) {
        lorie.sendMouseEvent(0f, 0f, button, true, false)
        lorie.sendMouseEvent(0f, 0f, button, false, false)
    }

    /** The X server counts 120 a notch. */
    private fun wheel(notches: Int) = lorie.sendMouseWheelEvent(0f, notches * 120f)

    private fun wheelZoom(steps: Int) = wheel(-steps)   // wheel up zooms in

    private enum class Mode { ONE, UNDECIDED, THREE, PINCH, SCROLL, LIFTED }

    private interface GestureTarget {
        val holding: Boolean get() = false
        val takesThreeFingers: Boolean get() = false

        fun heldButtons(): IntArray = NO_BUTTONS

        fun longPress(): Boolean

        fun doubleTapped(): Boolean = false

        fun holdAfterDoubleTap(): Boolean = false

        fun twoFingerTap()

        fun threeFingerTap() {}

        fun zoom(steps: Int)

        fun release() {}

        fun cancel() {}
    }

    private inner class PadTarget : GestureTarget {
        private val presses = PadPresses()
        private var held: PadButton? = null
        override val holding get() = held != null

        override fun longPress(): Boolean {
            moveTo(aimX, aimY)
            hold(PadButton.WEST)
            return true
        }

        override fun doubleTapped(): Boolean {
            mainHandler.postDelayed(doubleTapHold, DOUBLE_TAP_HOLD_MS)
            return false
        }

        override fun holdAfterDoubleTap(): Boolean {
            hold(PadButton.SOUTH)
            return true
        }

        override fun twoFingerTap() = presses.tap(PadButton.EAST)

        override fun zoom(steps: Int) = presses.zoom(steps)

        override fun release() {
            held?.let { presses.release(it) }
            held = null
        }

        override fun cancel() = presses.cancel()

        private fun hold(button: PadButton) {
            presses.hold(button)
            held = button
        }
    }

    private inner class KeysTarget(private val gestureOut: GestureOut) : GestureTarget {
        private var held: IntArray? = null
        override val holding get() = held != null
        override val takesThreeFingers get() = true

        override fun heldButtons() = gestureOut.heldButtons()

        override fun longPress() = hold(Gesture.LONG_PRESS)

        override fun doubleTapped(): Boolean {
            mainHandler.postDelayed(doubleTapHold, DOUBLE_TAP_HOLD_MS)
            return false
        }

        override fun holdAfterDoubleTap() = hold(Gesture.DOUBLE_TAP_HOLD)

        override fun twoFingerTap() = tap(Gesture.TWO_FINGER_TAP)

        override fun threeFingerTap() = tap(Gesture.THREE_FINGER_TAP)

        override fun zoom(steps: Int) = wheelZoom(steps)

        override fun release() {
            held?.let { gestureOut.release(it) }
            held = null
        }

        private fun tap(gesture: Gesture) {
            val codes = gestureOut.sends(gesture)
            if (codes.isEmpty()) return
            if (!trackpad && codes.any(KeyNames::isMouse)) moveTo(midX(), midY())
            gestureOut.tap(codes)
        }

        private fun hold(gesture: Gesture): Boolean {
            val codes = gestureOut.sends(gesture)
            if (codes.isEmpty()) return false
            moveTo(aimX, aimY)
            gestureOut.press(codes)
            held = codes
            return true
        }
    }

    private inner class MouseTarget : GestureTarget {
        override fun longPress(): Boolean {
            press(InputStub.BUTTON_RIGHT, aimX, aimY)
            return true
        }

        override fun twoFingerTap() {
            if (!trackpad) moveTo(midX(), midY())
            click(InputStub.BUTTON_RIGHT)
        }

        override fun zoom(steps: Int) = wheelZoom(steps)
    }

    companion object {
        private val NO_BUTTONS = IntArray(0)
        private const val PARK_MS = 150L
        private const val TAP_MS = 300L
        private const val DOUBLE_TAP_HOLD_MS = 150L
        private const val ZOOM_STEP = 1.18f
        private const val SCROLL_STEP_DP = 36f
    }
}

/**
 * The game misses a press held under [MIN_HOLD_MS], and zooms only with RT held and D-pad up (in) or down (out), one
 * press per notch.
 */
private class PadPresses {
    private val pressedAt = LongArray(PadButton.entries.size)
    /** Each release would allocate. */
    private val releases = PadButton.entries.map { Runnable { VirtualPad.button(GESTURES, it, false) } }
    private var pending = 0
    private var zooming = false
    private var notch = PadButton.DPAD_UP
    private val endNotch = Runnable {
        VirtualPad.button(GESTURES, notch, false)
        VirtualPad.axis(GESTURES, PadAxis.RIGHT_TRIGGER, 0)
        mainHandler.postDelayed(nextNotch, ZOOM_GAP_MS)
    }
    private val nextNotch = Runnable(::nextZoom)

    fun hold(button: PadButton) {
        mainHandler.removeCallbacks(releases[button.ordinal])
        VirtualPad.button(GESTURES, button, true)
        pressedAt[button.ordinal] = SystemClock.uptimeMillis()
    }

    fun release(button: PadButton) {
        val at = pressedAt[button.ordinal] + MIN_HOLD_MS
        mainHandler.postAtTime(releases[button.ordinal], maxOf(at, SystemClock.uptimeMillis()))
    }

    fun tap(button: PadButton) {
        hold(button)
        release(button)
    }

    fun zoom(notches: Int) {
        pending += notches
        if (!zooming) nextZoom()
    }

    fun cancel() {
        releases.forEach(mainHandler::removeCallbacks)
        mainHandler.removeCallbacks(endNotch)
        mainHandler.removeCallbacks(nextNotch)
        pending = 0
        zooming = false
        VirtualPad.release(GESTURES)
    }

    private fun nextZoom() {
        zooming = pending != 0
        if (!zooming) return
        notch = if (pending > 0) PadButton.DPAD_UP else PadButton.DPAD_DOWN
        pending -= pending.sign
        VirtualPad.axis(GESTURES, PadAxis.RIGHT_TRIGGER, VirtualPad.AXIS_MAX)
        VirtualPad.button(GESTURES, notch, true)
        mainHandler.postDelayed(endNotch, MIN_HOLD_MS)
    }

    companion object {
        /** The game may miss a press under three ticks. */
        private const val MIN_HOLD_MS = 50L
        /** The game needs over two ticks to see D-pad and RT up before the next press. */
        private const val ZOOM_GAP_MS = 40L
    }
}
