package app.pocketfoundry.core.controller

import android.content.Context
import android.net.LocalSocket
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import app.pocketfoundry.core.runtime.Sdl
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.TAG
import java.io.DataInputStream
import java.io.IOException

/** SDL_GamepadButton's order; the pad of SDL_pocketfoundry.c has none past these. */
enum class PadButton {
    SOUTH, EAST, WEST, NORTH, BACK, GUIDE, START, LEFT_STICK, RIGHT_STICK,
    LEFT_SHOULDER, RIGHT_SHOULDER, DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT,
    MISC1, RIGHT_PADDLE1, LEFT_PADDLE1, RIGHT_PADDLE2, LEFT_PADDLE2, TOUCHPAD, MISC2
}

/** SDL_GamepadAxis's order. */
enum class PadAxis { LEFT_X, LEFT_Y, RIGHT_X, RIGHT_Y, LEFT_TRIGGER, RIGHT_TRIGGER }

object InputBridge {
    private const val AXIS_MAX = VirtualPad.AXIS_MAX
    private const val AXIS_MIN = -32768
    /** SDL_pocketfoundry.c halves SDL's 16-bit rumble strength to fit the message. */
    private const val RUMBLE_MAX = 32767
    /** SDL resends a held rumble every 2 s. */
    private const val RUMBLE_MS = 2500L
    internal const val BUTTON = 'B'
    internal const val AXIS = 'A'
    internal const val RUMBLE = 'R'
    internal const val TEXT_INPUT = 'T'
    internal const val MESSAGE_SIZE = 4

    @Volatile private var client: LocalSocket? = null
    private val message = ByteArray(MESSAGE_SIZE)

    internal val connected get() = client != null

    @Volatile var onTextInput: ((Boolean) -> Unit)? = null
    // Factorio starts text input once per text box: a keyboard the player hid isn't asked for again.
    @Volatile var textInputOn = false
        private set

    fun start(context: Context) = Sdl.serve(Paths(context).inputSocket) { accepted ->
        val phone = context.getSystemService(Vibrator::class.java)
        val settings = Settings(context)
        fun rumbleTarget() = gamepadVibrator(context) ?: phone
        client = accepted
        Log.i(TAG, "Gamepad plugged in")
        VirtualPad.connected()
        val received = ByteArray(MESSAGE_SIZE)
        var vibrator: Vibrator? = null
        try {
            val input = DataInputStream(accepted.inputStream)
            while (true) {
                input.readFully(received)
                if (received[0] == TEXT_INPUT.code.toByte()) {
                    textInputOn = received[1] != 0.toByte()
                    onTextInput?.invoke(textInputOn)
                }
                if (received[0] != RUMBLE.code.toByte()) continue
                val target = rumbleTarget()
                if (target !== vibrator) vibrator?.cancel()
                vibrator = target
                val strength = rumbleStrength(received)
                if (strength == 0 || !settings.vibration) target?.cancel()
                else target?.vibrate(VibrationEffect.createOneShot(RUMBLE_MS, amplitude(strength)))
            }
        } catch (e: IOException) {
        } finally {
            vibrator?.cancel()
            client = null
            textInputOn = false
            Log.i(TAG, "Gamepad unplugged")
        }
    }

    internal fun button(button: PadButton, down: Boolean) = send(BUTTON, button.ordinal, if (down) 1 else 0)

    internal fun axis(axis: PadAxis, value: Int) = send(AXIS, axis.ordinal, wireValue(axis, value))

    /** SDL's virtual pad rests its triggers at -32768, where 0 is half pulled. */
    internal fun wireValue(axis: PadAxis, value: Int): Int {
        val trigger = axis == PadAxis.LEFT_TRIGGER || axis == PadAxis.RIGHT_TRIGGER
        return if (trigger) value.coerceIn(0, AXIS_MAX) * 2 + AXIS_MIN else value.coerceIn(AXIS_MIN, AXIS_MAX)
    }

    internal fun rumbleStrength(message: ByteArray) = (message[2].toInt() and 0xFF) or ((message[3].toInt() and 0x7F) shl 8)

    internal fun amplitude(strength: Int) = (strength * 255 / RUMBLE_MAX).coerceIn(1, 255)

    internal fun encode(kind: Char, index: Int, value: Int, into: ByteArray = ByteArray(MESSAGE_SIZE)): ByteArray {
        into[0] = kind.code.toByte()
        into[1] = index.toByte()
        into[2] = value.toByte()
        into[3] = (value shr 8).toByte()
        return into
    }

    private fun send(kind: Char, index: Int, value: Int) {
        val socket = client ?: return
        try {
            synchronized(this) { socket.outputStream.write(encode(kind, index, value, message)) }
        } catch (e: IOException) {
        }
    }
}
