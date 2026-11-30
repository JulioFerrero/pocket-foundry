package app.pocketfoundry.core.controller

import kotlin.math.abs
import kotlin.math.roundToInt

object VirtualPad {
    enum class Source { SCREEN, GAMEPAD, GESTURES, DEBUG }

    const val AXIS_MAX = 32767

    private val SOURCES = Source.entries.size
    private val held = Array(SOURCES) { BooleanArray(PadButton.entries.size) }
    private val pushed = Array(SOURCES) { IntArray(PadAxis.entries.size) }
    private val sentButtons = BooleanArray(PadButton.entries.size)
    private val sentAxes = IntArray(PadAxis.entries.size)

    @Synchronized
    fun button(source: Source, button: PadButton, down: Boolean) {
        held[source.ordinal][button.ordinal] = down
        sendButton(button.ordinal)
    }

    @Synchronized
    fun axis(source: Source, axis: PadAxis, value: Int) {
        pushed[source.ordinal][axis.ordinal] = value
        sendAxis(axis.ordinal)
    }

    fun axis(source: Source, axis: PadAxis, value: Float) =
        axis(source, axis, (value.coerceIn(-1f, 1f) * AXIS_MAX).roundToInt())

    fun dpad(source: Source, old: Int, new: Int): Boolean {
        val changed = old xor new
        for (dir in DpadDir.ALL) {
            if (changed and dir.bit != 0) button(source, dir.button, new and dir.bit != 0)
        }
        return new and changed != 0
    }

    @Synchronized
    fun release(source: Source) {
        held[source.ordinal].fill(false)
        pushed[source.ordinal].fill(0)
        for (i in sentButtons.indices) sendButton(i)
        for (i in sentAxes.indices) sendAxis(i)
    }

    /** A new connection from the game's SDL starts with its pad at rest. */
    @Synchronized
    internal fun connected() {
        sentButtons.fill(false)
        sentAxes.fill(0)
        for (i in sentButtons.indices) sendButton(i)
        for (i in sentAxes.indices) sendAxis(i)
    }

    @Synchronized internal fun isDown(button: PadButton) = sentButtons[button.ordinal]
    @Synchronized internal fun valueOf(axis: PadAxis) = sentAxes[axis.ordinal]

    private fun sendButton(index: Int) {
        var down = false
        for (source in held) down = down || source[index]
        if (down == sentButtons[index]) return
        sentButtons[index] = down
        InputBridge.button(PadButton.entries[index], down)
    }

    private fun sendAxis(index: Int) {
        var value = 0
        for (source in pushed) if (abs(source[index]) > abs(value)) value = source[index]
        if (value == sentAxes[index]) return
        sentAxes[index] = value
        InputBridge.axis(PadAxis.entries[index], value)
    }
}
