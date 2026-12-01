package app.pocketfoundry.core.controller

import android.content.Context
import android.view.KeyEvent
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.jsonOrNull
import org.json.JSONObject

enum class PadTarget(val title: String, val button: PadButton? = null, val trigger: PadAxis? = null,
                     val launcherKey: Int = 0) {
    A("A", PadButton.SOUTH, launcherKey = KeyEvent.KEYCODE_DPAD_CENTER),
    B("B", PadButton.EAST, launcherKey = KeyEvent.KEYCODE_BACK),
    X("X", PadButton.WEST),
    Y("Y", PadButton.NORTH),
    LB("LB", PadButton.LEFT_SHOULDER),
    RB("RB", PadButton.RIGHT_SHOULDER),
    LT("LT", trigger = PadAxis.LEFT_TRIGGER),
    RT("RT", trigger = PadAxis.RIGHT_TRIGGER),
    L3("L3", PadButton.LEFT_STICK),
    R3("R3", PadButton.RIGHT_STICK),
    SELECT("Select", PadButton.BACK),
    START("Start", PadButton.START),
    UP("Up", PadButton.DPAD_UP, launcherKey = KeyEvent.KEYCODE_DPAD_UP),
    DOWN("Down", PadButton.DPAD_DOWN, launcherKey = KeyEvent.KEYCODE_DPAD_DOWN),
    LEFT("Left", PadButton.DPAD_LEFT, launcherKey = KeyEvent.KEYCODE_DPAD_LEFT),
    RIGHT("Right", PadButton.DPAD_RIGHT, launcherKey = KeyEvent.KEYCODE_DPAD_RIGHT),
    HOME("Home"),
}

/**
 * Factorio's own rebinding can't cover buttons it never sees (C, Z, paddles, numbered ones), A and B in each other's
 * places, or the launcher's A and B.
 */
class ButtonMap(private val read: () -> String, private val write: (String) -> Unit) {
    constructor(context: Context) : this(Settings(context))
    private constructor(settings: Settings) : this({ settings.controllerButtons }, { settings.controllerButtons = it })

    private var raw: String? = null
    private var moves = JSONObject()

    fun target(descriptor: String, keyCode: Int): PadTarget? = moved(descriptor, keyCode) ?: DEFAULTS[keyCode]

    fun moved(descriptor: String, keyCode: Int): PadTarget? {
        val name = moves().optJSONObject(descriptor)?.optString("$keyCode").orEmpty()
        return PadTarget.entries.firstOrNull { it.name == name }
    }

    fun set(descriptor: String, keyCode: Int, target: PadTarget) {
        val all = JSONObject(moves().toString())
        val own = all.optJSONObject(descriptor) ?: JSONObject()
        if (DEFAULTS[keyCode] == target) own.remove("$keyCode") else own.put("$keyCode", target.name)
        if (own.length() == 0) all.remove(descriptor) else all.put(descriptor, own)
        write(all.toString())
    }

    fun reset(descriptor: String) {
        val all = JSONObject(moves().toString())
        all.remove(descriptor)
        write(all.toString())
    }

    fun keys(descriptor: String, target: PadTarget, has: (Int) -> Boolean): List<Int> {
        val own = DEFAULTS.filter { (code, it) -> it == target && moved(descriptor, code) == null && has(code) }.keys
        val added = moves().optJSONObject(descriptor)?.keys()?.asSequence().orEmpty()
            .mapNotNull { it.toIntOrNull() }.filter { moved(descriptor, it) == target }
        return own.toList() + added.sorted()
    }

    private fun moves(): JSONObject {
        val now = read()
        if (now != raw) {
            raw = now
            moves = jsonOrNull(now) ?: JSONObject()
        }
        return moves
    }

    companion object {
        /** Some pads send the D-pad as keys rather than a hat. */
        val DEFAULTS = mapOf(
            KeyEvent.KEYCODE_BUTTON_A to PadTarget.A,
            KeyEvent.KEYCODE_BUTTON_B to PadTarget.B,
            KeyEvent.KEYCODE_BUTTON_X to PadTarget.X,
            KeyEvent.KEYCODE_BUTTON_Y to PadTarget.Y,
            KeyEvent.KEYCODE_BUTTON_L1 to PadTarget.LB,
            KeyEvent.KEYCODE_BUTTON_R1 to PadTarget.RB,
            KeyEvent.KEYCODE_BUTTON_L2 to PadTarget.LT,
            KeyEvent.KEYCODE_BUTTON_R2 to PadTarget.RT,
            KeyEvent.KEYCODE_BUTTON_THUMBL to PadTarget.L3,
            KeyEvent.KEYCODE_BUTTON_THUMBR to PadTarget.R3,
            KeyEvent.KEYCODE_BUTTON_SELECT to PadTarget.SELECT,
            KeyEvent.KEYCODE_BUTTON_START to PadTarget.START,
            KeyEvent.KEYCODE_DPAD_UP to PadTarget.UP,
            KeyEvent.KEYCODE_DPAD_DOWN to PadTarget.DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT to PadTarget.LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT to PadTarget.RIGHT,
            KeyEvent.KEYCODE_BUTTON_MODE to PadTarget.HOME,
        )

        private val NAMES = mapOf(
            KeyEvent.KEYCODE_BUTTON_L1 to "L1", KeyEvent.KEYCODE_BUTTON_R1 to "R1",
            KeyEvent.KEYCODE_BUTTON_L2 to "L2", KeyEvent.KEYCODE_BUTTON_R2 to "R2",
            KeyEvent.KEYCODE_BUTTON_THUMBL to "L stick", KeyEvent.KEYCODE_BUTTON_THUMBR to "R stick",
            KeyEvent.KEYCODE_BUTTON_SELECT to "Select", KeyEvent.KEYCODE_BUTTON_START to "Start",
            KeyEvent.KEYCODE_BUTTON_MODE to "Home",
            KeyEvent.KEYCODE_DPAD_UP to "Up", KeyEvent.KEYCODE_DPAD_DOWN to "Down",
            KeyEvent.KEYCODE_DPAD_LEFT to "Left", KeyEvent.KEYCODE_DPAD_RIGHT to "Right",
        )

        fun name(keyCode: Int): String {
            NAMES[keyCode]?.let { return it }
            if (keyCode in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_Z) {
                return "ABCXYZ"[keyCode - KeyEvent.KEYCODE_BUTTON_A].toString()
            }
            if (keyCode in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16) {
                return "Button ${keyCode - KeyEvent.KEYCODE_BUTTON_1 + 1}"
            }
            return KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_").lowercase().replace('_', ' ')
                .replaceFirstChar(Char::uppercase)
        }
    }
}
