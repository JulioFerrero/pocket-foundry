package app.pocketfoundry.core.controller

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.Vibrator
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import app.pocketfoundry.core.controller.VirtualPad.Source.GAMEPAD
import app.pocketfoundry.core.runtime.DebugEnv
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.Settings.ScreenControls
import app.pocketfoundry.core.system.mainHandler
import kotlin.math.abs

/** The game applies its own dead zone. */
class Gamepads(private val context: Context, private val onHome: () -> Unit,
               private val onInUse: (Boolean) -> Unit) : InputManager.InputDeviceListener {
    private val input = context.getSystemService(InputManager::class.java)
    private val buttons = ButtonMap(context)
    private var inUse = false
    private var hat = 0
    private var moving: InputDevice? = null

    init {
        input.registerInputDeviceListener(this, mainHandler)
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
            // An analog trigger sends both its key and an axis.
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
        if (target.button == null) return false
        if (event.repeatCount > 0) return true
        if (down) used(device)
        press(target, down)
        return true
    }

    private fun press(target: PadTarget, down: Boolean) {
        target.trigger?.let { VirtualPad.axis(GAMEPAD, it, if (down) VirtualPad.AXIS_MAX else 0) }
        target.button?.let { VirtualPad.button(GAMEPAD, it, down) }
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
        // A trigger without an analog axis reads as zero.
        val leftTo = if (analogLeft(device)) buttons.target(device.descriptor, KeyEvent.KEYCODE_BUTTON_L2)?.trigger else null
        val rightTo = if (analogRight(device)) buttons.target(device.descriptor, KeyEvent.KEYCODE_BUTTON_R2)?.trigger else null
        val left = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE))
        val right = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
        for (axis in TRIGGERS) triggerValue(axis, left, leftTo, right, rightTo)?.let { tilt(axis, it) }
        setHat(device, DpadDir.state(event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_HAT_Y), 0.5f))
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

    private fun setHat(device: InputDevice, bits: Int) {
        val changed = bits xor hat
        hat = bits
        for (dir in DpadDir.ALL) {
            if (changed and dir.bit == 0) continue
            val down = bits and dir.bit != 0
            if (down) used(device)
            buttons.target(device.descriptor, dir.keyCode)?.let { press(it, down) }
        }
    }

    companion object {
        private val TRIGGERS = arrayOf(PadAxis.LEFT_TRIGGER, PadAxis.RIGHT_TRIGGER)

        internal fun triggerValue(axis: PadAxis, left: Float, leftTo: PadAxis?, right: Float, rightTo: PadAxis?): Float? =
            when {
                leftTo == axis && rightTo == axis -> maxOf(left, right)
                leftTo == axis -> left
                rightTo == axis -> right
                else -> null
            }

        // A pad may report a trigger on either of two axes.
        private fun analogLeft(device: InputDevice) = hasEither(device, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE)
        private fun analogRight(device: InputDevice) = hasEither(device, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS)
        private fun hasEither(device: InputDevice, a: Int, b: Int) =
            device.getMotionRange(a) != null || device.getMotionRange(b) != null
    }
}

/**
 * Some phones have built-in joystick axes, and some fingerprint sensors claim gamepad buttons (uinput-fortsense,
 * uinput-xiaomi).
 */
fun isGamepad(device: InputDevice) =
    !device.isVirtual && device.supportsSource(InputDevice.SOURCE_GAMEPAD) && (device.isExternal || hasSticks(device))

private fun hasSticks(device: InputDevice) =
    device.getMotionRange(MotionEvent.AXIS_X, InputDevice.SOURCE_JOYSTICK) != null &&
        device.getMotionRange(MotionEvent.AXIS_Y, InputDevice.SOURCE_JOYSTICK) != null

fun gamepads(context: Context) = devices(context).filter(::isGamepad)

fun gamepadConnected(context: Context) = gamepads(context).any()

// Android can list a controller in its settings without calling it a gamepad (#114).
fun otherInputs(context: Context) = devices(context)
    .filter { !it.isVirtual && !isGamepad(it) && (it.isExternal || it.supportsSource(InputDevice.SOURCE_JOYSTICK)) }
    .map { device ->
        val kinds = KINDS.filter { (source, _) -> device.supportsSource(source) }.joinToString { it.second }
        "${device.name} ${hex(device.vendorId)}:${hex(device.productId)} (${kinds.ifEmpty { "no input" }})"
    }.toList()

private fun hex(id: Int) = id.toString(16).padStart(4, '0')

private val KINDS = listOf(InputDevice.SOURCE_GAMEPAD to "gamepad buttons", InputDevice.SOURCE_JOYSTICK to "sticks",
                           InputDevice.SOURCE_DPAD to "d-pad", InputDevice.SOURCE_KEYBOARD to "keys",
                           InputDevice.SOURCE_MOUSE to "mouse", InputDevice.SOURCE_MOUSE_RELATIVE to "relative mouse",
                           InputDevice.SOURCE_TOUCHPAD to "touchpad")

fun gamepadVibrator(context: Context): Vibrator? = gamepads(context).map(::vibrator).firstOrNull { it.hasVibrator() }

private fun vibrator(device: InputDevice): Vibrator =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) device.vibratorManager.defaultVibrator
    else @Suppress("DEPRECATION") device.vibrator

fun keyboardConnected(context: Context) = devices(context).any {
    !it.isVirtual && it.isExternal && it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC && !SteamController.looksLike(it)
}

enum class Input {
    PAD, KEYS, KEYBOARD;

    companion object {
        fun of(context: Context): Input {
            val pad = gamepadConnected(context) || SteamController.usable(context)
            return when {
                keyboardConnected(context) && !pad -> KEYBOARD
                !pad && (Settings(context).controls == ScreenControls.MOUSE_AND_KEYS ||
                         DebugEnv.read(context, "app")["keyboard"] == "1") -> KEYS
                else -> PAD
            }
        }
    }
}

internal fun devices(context: Context): Sequence<InputDevice> {
    val input = context.getSystemService(InputManager::class.java)
    return input.inputDeviceIds.asSequence().mapNotNull { input.getInputDevice(it) }
}
