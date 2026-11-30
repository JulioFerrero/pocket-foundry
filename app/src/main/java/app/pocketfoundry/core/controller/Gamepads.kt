package app.pocketfoundry.core.controller

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.Vibrator
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import app.pocketfoundry.core.controller.VirtualPad.Source.GAMEPAD
import app.pocketfoundry.core.system.mainHandler
import kotlin.math.abs

/**
 * No dead zone here: the game applies its own. A pad is in the player's hands ([onInUse]) from first use until the
 * last one is unplugged.
 */
class Gamepads(private val context: Context, private val onHome: () -> Unit,
               private val onInUse: (Boolean) -> Unit) : InputManager.InputDeviceListener {
    private val input = context.getSystemService(InputManager::class.java)
    private val buttons = ButtonMap(context)
    private var inUse = false
    private var hat = 0
    /** The gamepad whose sticks and hat [motion] is reading. */
    private var moving: InputDevice? = null

    init {
        input.registerInputDeviceListener(this, mainHandler)
        // A handheld's own controls are in hand from the start.
        if (gamepads(context).any { !it.isExternal }) inHand()
    }

    fun key(event: KeyEvent): Boolean {
        val device = event.device?.takeIf(::isGamepad) ?: return false
        val target = buttons.target(device.descriptor, event.keyCode) ?: return false
        val down = event.action == KeyEvent.ACTION_DOWN
        if (target == PadTarget.HOME) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onHome()
            return true
        }
        target.trigger?.let { trigger ->
            // An analog trigger also sends an axis: its own key only stands in when there is none.
            val analog = when (event.keyCode) {
                KeyEvent.KEYCODE_BUTTON_L2 -> analogLeft(device)
                KeyEvent.KEYCODE_BUTTON_R2 -> analogRight(device)
                else -> false
            }
            if (event.repeatCount == 0 && !analog) {
                if (down) used(device)
                VirtualPad.axis(GAMEPAD, trigger, if (down) VirtualPad.AXIS_MAX else 0)
            }
            return true
        }
        val button = target.button ?: return false
        if (event.repeatCount > 0) return true
        if (down) used(device)
        VirtualPad.button(GAMEPAD, button, down)
        return true
    }

    fun motion(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.actionMasked != MotionEvent.ACTION_MOVE) return false
        val device = event.device?.takeIf(::isGamepad) ?: return false
        val rightStickOnZ = device.getMotionRange(MotionEvent.AXIS_Z) != null
        moving = device
        tilt(PadAxis.LEFT_X, event.getAxisValue(MotionEvent.AXIS_X))
        tilt(PadAxis.LEFT_Y, event.getAxisValue(MotionEvent.AXIS_Y))
        tilt(PadAxis.RIGHT_X, event.getAxisValue(if (rightStickOnZ) MotionEvent.AXIS_Z else MotionEvent.AXIS_RX))
        tilt(PadAxis.RIGHT_Y, event.getAxisValue(if (rightStickOnZ) MotionEvent.AXIS_RZ else MotionEvent.AXIS_RY))
        // A trigger without an analog axis is driven by its key: a zero here would release it.
        if (analogLeft(device)) tilt(PadAxis.LEFT_TRIGGER, maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
                                                                 event.getAxisValue(MotionEvent.AXIS_BRAKE)))
        if (analogRight(device)) tilt(PadAxis.RIGHT_TRIGGER, maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
                                                                   event.getAxisValue(MotionEvent.AXIS_GAS)))
        setHat(DpadDir.state(event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_HAT_Y), 0.5f))
        return true
    }

    fun release() {
        hat = 0
        VirtualPad.release(GAMEPAD)
    }

    fun close() {
        input.unregisterInputDeviceListener(this)
        release()
    }

    override fun onInputDeviceAdded(deviceId: Int) {}
    override fun onInputDeviceChanged(deviceId: Int) {}
    override fun onInputDeviceRemoved(deviceId: Int) {
        if (!inUse || gamepadConnected(context)) return
        inUse = false
        release()
        onInUse(false)
    }

    /** A button of [device] pressed: counted for the results (InputUse), and the pad steps aside. */
    private fun used(device: InputDevice) {
        InputUse.count(InputUse.With.GAMEPAD, device)
        inHand()
    }

    private fun inHand() {
        if (inUse) return
        inUse = true
        onInUse(true)
    }

    private fun tilt(axis: PadAxis, value: Float) {
        if (abs(value) > 0.5f) moving?.let { InputUse.saw(it); inHand() }
        VirtualPad.axis(GAMEPAD, axis, value)
    }

    private fun setHat(bits: Int) {
        if (bits and hat.inv() != 0) moving?.let(::used)
        VirtualPad.dpad(GAMEPAD, hat, bits)
        hat = bits
    }

    companion object {
        // A pad may report a trigger on either of two axes.
        private fun analogLeft(device: InputDevice) = hasEither(device, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE)
        private fun analogRight(device: InputDevice) = hasEither(device, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS)
        private fun hasEither(device: InputDevice, a: Int, b: Int) =
            device.getMotionRange(a) != null || device.getMotionRange(b) != null
    }
}

/**
 * Needs gamepad buttons, not just joystick axes (some phones have those built in). A built-in one also needs
 * sticks: some fingerprint sensors claim gamepad buttons (uinput-fortsense, uinput-xiaomi).
 */
fun isGamepad(device: InputDevice) =
    !device.isVirtual && device.supportsSource(InputDevice.SOURCE_GAMEPAD) && (device.isExternal || hasSticks(device))

private fun hasSticks(device: InputDevice) =
    device.getMotionRange(MotionEvent.AXIS_X, InputDevice.SOURCE_JOYSTICK) != null &&
        device.getMotionRange(MotionEvent.AXIS_Y, InputDevice.SOURCE_JOYSTICK) != null

fun gamepads(context: Context) = devices(context).filter(::isGamepad)

fun gamepadConnected(context: Context) = gamepads(context).any()

fun gamepadVibrator(context: Context): Vibrator? = gamepads(context)
    .map { if (Build.VERSION.SDK_INT >= 31) it.vibratorManager.defaultVibrator else @Suppress("DEPRECATION") it.vibrator }
    .firstOrNull { it.hasVibrator() }

/** A keyboard connected at game start, with no gamepad, puts Factorio in keyboard-and-mouse mode (see Session). */
fun keyboardConnected(context: Context) = devices(context).any {
    !it.isVirtual && it.isExternal && it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
}

internal fun devices(context: Context): Sequence<InputDevice> {
    val input = context.getSystemService(InputManager::class.java)
    return input.inputDeviceIds.asSequence().mapNotNull { input.getInputDevice(it) }
}
