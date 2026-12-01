package app.pocketfoundry.core.controller

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import app.pocketfoundry.core.system.strings
import org.json.JSONArray
import org.json.JSONObject

object InputUse {
    enum class With(val key: String) {
        SCREEN_CONTROLS("screenControls"), GAME_TOUCHES("gameTouches"), GAMEPAD("gamepad"), KEYBOARD("keyboard"),
        MOUSE("mouse"),
    }

    private val counts = IntArray(With.entries.size)
    private val used = LinkedHashSet<String>()

    @Synchronized
    fun reset() {
        counts.fill(0)
        used.clear()
    }

    @Synchronized
    fun count(with: With, device: InputDevice? = null) {
        counts[with.ordinal]++
        device?.let { used += device(it) }
    }

    @Synchronized
    fun saw(device: InputDevice) {
        used += device(device)
    }

    /**
     * A mouse's button is sent as a key (Back is its right button). The phone's keyboard on screen is a virtual device.
     */
    fun key(event: KeyEvent) {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return
        val device = event.device?.takeIf { it.isExternal && !it.isVirtual && !isGamepad(it) } ?: return
        when {
            event.isFromSource(InputDevice.SOURCE_MOUSE) -> count(With.MOUSE, device)
            device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC -> count(With.KEYBOARD, device)
        }
    }

    /** A click also sends a touch-like down. */
    fun pointer(event: MotionEvent) {
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE) && !event.isFromSource(InputDevice.SOURCE_TOUCHPAD)) return
        val device = event.device?.takeIf { it.isExternal && !it.isVirtual } ?: return
        when (event.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_SCROLL -> count(With.MOUSE, device)
        }
    }

    @Synchronized
    fun snapshot(): JSONObject = counted(With.entries.associateWith { counts[it.ordinal] }, used.toList())

    fun connected(context: Context): JSONArray {
        // A vivo X200 Ultra's fingerprint sensors (vivo_fp, vivo_ts_fp) and qbt_key_input claim to be mice.
        val listed = devices(context).filter { !it.isVirtual && (it.isExternal || isGamepad(it)) }.mapNotNull { d ->
            val kinds = listOfNotNull(
                "gamepad".takeIf { isGamepad(d) },
                "keyboard".takeIf { d.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC },
                "mouse".takeIf { d.supportsSource(InputDevice.SOURCE_MOUSE) && !d.supportsSource(InputDevice.SOURCE_TOUCHSCREEN) },
                "touchpad".takeIf { d.supportsSource(InputDevice.SOURCE_TOUCHPAD) },
            )
            if (kinds.isEmpty()) null
            else JSONObject().put("name", device(d)).put("kinds", kinds.joinToString("+")).put("external", d.isExternal)
        }
        // A keyboard and its touchpad, or a pad's motion sensors, can be two devices of one name.
        return JSONArray(listed.distinctBy { it.toString() }.toList())
    }

    internal fun counted(counts: Map<With, Int>, devices: List<String>): JSONObject = JSONObject().apply {
        for ((with, n) in counts) put(with.key, n)
        put("devices", JSONArray(devices))
    }

    private fun device(d: InputDevice) = "${d.name} (%04x:%04x)".format(d.vendorId, d.productId)

    fun words(used: JSONObject): String {
        val parts = With.entries.mapNotNull { with ->
            used.optInt(with.key).takeIf { it > 0 }?.let { "${with.key.words()} $it" }
        }
        val devices = used.optJSONArray("devices")?.strings().orEmpty()
        return (parts.ifEmpty { listOf("nothing") } + devices.map { "with $it" }).joinToString(" · ")
    }

    private fun String.words() = replace(Regex("([A-Z])")) { " " + it.value.lowercase() }
}
