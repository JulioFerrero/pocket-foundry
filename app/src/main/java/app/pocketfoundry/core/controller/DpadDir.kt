package app.pocketfoundry.core.controller

import android.view.KeyEvent
import kotlin.math.hypot

enum class DpadDir(val bit: Int, val button: PadButton, val keyCode: Int, val dx: Float, val dy: Float) {
    UP(1, PadButton.DPAD_UP, KeyEvent.KEYCODE_DPAD_UP, 0f, -1f),
    DOWN(2, PadButton.DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 0f, 1f),
    LEFT(4, PadButton.DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT, -1f, 0f),
    RIGHT(8, PadButton.DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, 1f, 0f);

    companion object {
        /** A for loop over a list allocates an iterator. */
        val ALL = entries.toTypedArray()
        private const val SIN_22 = 0.38f

        fun state(x: Float, y: Float, threshold: Float) =
            (if (y < -threshold) UP.bit else 0) or (if (y > threshold) DOWN.bit else 0) or
                (if (x < -threshold) LEFT.bit else 0) or (if (x > threshold) RIGHT.bit else 0)

        fun aim(dx: Float, dy: Float, reach: Float, deadZone: Float): Int {
            val distance = hypot(dx, dy)
            if (distance <= reach * deadZone) return 0
            return state(dx / distance, dy / distance, SIN_22)
        }
    }
}
