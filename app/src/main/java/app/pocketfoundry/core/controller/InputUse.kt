package app.pocketfoundry.core.controller

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import org.json.JSONArray
import org.json.JSONObject

/**
 * What a game was played with, for its shared result (GameResults): presses on the screen's controls, touches on the
 * game, and the real gamepads, keyboards and mice, by name. Counted from the game's start ([reset]) to its end.
 */
object InputUse {
    enum class With(val key: String) {
        SCREEN_CONTROLS("screenControls"), GAME_TOUCHES("gameTouches"), GAMEPAD("gamepad"), KEYBOARD("keyboard"),
        MOUSE("mouse"),
    }

    private val counts = IntArray(With.entries.size)
    /** The real devices used, as [device] names them, in the order they were first used. */
    private val used = LinkedHashSet<String>()

    @Synchronized
    fun reset() {
        counts.fill(0)
        used.clear()
    }

    /** A press, a click or a touch [with] the screen or [device]. */
    @Synchronized
    fun count(with: With, device: InputDevice? = null) {
        counts[with.ordinal]++
        device?.let { used += device(it) }
    }

    /** [device] used without a press to count: a gamepad's stick pushed. */
    @Synchronized
    fun saw(device: InputDevice) {
        used += device(device)
    }

    /**
     * A key as Termux:X11 gets it, before the window: a real keyboard's, or a mouse's button sent as a key (Back is its
     * right button). Not the phone's keyboard on screen (a virtual device), nor a gamepad's buttons (Gamepads counts).
     */
    fun key(event: KeyEvent) {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return
        val device = event.device?.takeIf { !it.isVirtual && !isGamepad(it) } ?: return
        when {
            event.isFromSource(InputDevice.SOURCE_MOUSE) -> count(With.MOUSE, device)
            device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC -> count(With.KEYBOARD, device)
        }
    }

    /**
     * A mouse's or a touchpad's click or wheel, from the window's generic motion: a click's touch-like down comes too, so
     * only its button press counts. Moves aren't counted, there are hundreds a second.
     */
    fun pointer(event: MotionEvent) {
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE) && !event.isFromSource(InputDevice.SOURCE_TOUCHPAD)) return
        val device = event.device?.takeIf { !it.isVirtual } ?: return
        when (event.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_SCROLL -> count(With.MOUSE, device)
        }
    }

    /** {"screenControls": 412, "gameTouches": 88, ..., "devices": ["8BitDo Ultimate 2C Wireless (2dc8:301a)"]}. */
    @Synchronized
    fun snapshot(): JSONObject = counted(With.entries.associateWith { counts[it.ordinal] }, used.toList())

    /** The real gamepads, keyboards, mice and touchpads connected now: the phone's own buttons and screen aren't. */
    fun connected(context: Context): JSONArray {
        val listed = devices(context).filter { !it.isVirtual }.mapNotNull { d ->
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

    /** "8BitDo Ultimate 2C Wireless (2dc8:301a)": its name, and its maker's and model's numbers. */
    private fun device(d: InputDevice) = "${d.name} (%04x:%04x)".format(d.vendorId, d.productId)

    /** "screen controls 412 · game touches 88 · gamepad 1203: 8BitDo Ultimate 2C Wireless (2dc8:301a)". */
    fun words(used: JSONObject): String {
        val parts = With.entries.mapNotNull { with ->
            used.optInt(with.key).takeIf { it > 0 }?.let { "${with.key.words()} $it" }
        }
        val devices = used.optJSONArray("devices")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
        return (parts.ifEmpty { listOf("nothing") } + devices.map { "with $it" }).joinToString(" · ")
    }

    private fun String.words() = replace(Regex("([A-Z])")) { " " + it.value.lowercase() }
}
