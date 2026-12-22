package app.pocketfoundry.ui.controller

import android.view.KeyEvent
import app.pocketfoundry.core.controller.DpadDir
import kotlin.math.abs

object KeySets {
    const val PAD = "pad"
    const val GAME = "game"
    const val WINDOW = "window"
    const val MAP = "map"
    val BUILT_IN = mapOf(GAME to "In game", WINDOW to "Inventory", MAP to "Map")
    const val OWN = "set-"

    fun next(current: String, target: String) = if (target == GAME || current == target) GAME else target
}

enum class KeyIcon(val path: String, val stroke: Float = 2f) {
    KEYBOARD("M3.5 5h13A1.5 1.5 0 0 1 18 6.5v7a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 2 13.5v-7A1.5 1.5 0 0 1 3.5 5zM5 8h1M8 8h1M11 8h1M14 8h1M6 12h8"),
    DOTS("M4 10h.01M10 10h.01M16 10h.01", stroke = 3.4f),
    EDIT("M3 6h14M3 10h14M3 14h14M7 4.5v3M13 8.5v3M9 12.5v3"),
    HIDE("M2 10s3-6 8-6 8 6 8 6-3 6-8 6-8-6-8-6zM10 7.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5M4 16L16 4"),
    STICK("M10 3a7 7 0 1 0 0 14a7 7 0 1 0 0-14M10 7a3 3 0 1 0 0 6a3 3 0 1 0 0-6"),
    PLUS("M10 4v12M4 10h12", stroke = 2.4f),
    MINUS("M4 10h12", stroke = 2.4f),
    SHOW("M2 10s3-6 8-6 8 6 8 6-3 6-8 6-8-6-8-6zM10 7.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5"),
    ADD("M5.5 3.5h9a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-9a2 2 0 0 1-2-2v-9a2 2 0 0 1 2-2zM10 7v6M7 10h6"),
    REMOVE("M4 6.2h12M8 3.7h4M5.8 7.9l1.05 8.75h6.3l1.05-8.75"),
    OPACITY("M10 4.4a5.6 5.6 0 1 0 0 11.2a5.6 5.6 0 1 0 0-11.2M10 4.4v11.2M7.4 5.1v9.8M5.2 7v6"),
    RESET("M12.63 5.45A5.25 5.25 0 1 1 6.63 5.98M12.63 5.45l.5-2.8M12.63 5.45l2.97.7"),
    DONE("M4.75 10.35l3.85 3.85l7-8.05"),
    TOUCH("M8.61 6.22a1.39 1.39 0 0 1 2.78 0v3.65l2.39.51l1.51 1.26v3.02l-1.51 2.27h-4.41l-2.52-2.65l-1.39-2.39" +
          "l.76-.76l2.39.89zM6.92 4.78a3.4 3.4 0 0 1 6.16 0"),
    UP("M10 15.5v-11M5.5 9L10 4.5L14.5 9", stroke = 2.2f),
    DOWN("M10 4.5v11M5.5 11L10 15.5L14.5 11", stroke = 2.2f),
    LEFT("M15.5 10h-11M9 5.5L4.5 10L9 14.5", stroke = 2.2f),
    RIGHT("M4.5 10h11M11 5.5L15.5 10L11 14.5", stroke = 2.2f),
    MOUSE_LEFT("$MOUSE_BODY$MOUSE_SPLIT M6.6 5v2.2M8.3 3.6v3.6", stroke = 1.8f),
    MOUSE_MIDDLE("$MOUSE_BODY M10 3.8v3", stroke = 1.8f),
    MOUSE_RIGHT("$MOUSE_BODY$MOUSE_SPLIT M13.4 5v2.2M11.7 3.6v3.6", stroke = 1.8f);

    companion object {
        const val BOX = 20f
    }
}

// An enum's own constants can't be used in its entries.
private const val MOUSE_BODY = "M10 1.5a6 6 0 0 1 6 6v5a6 6 0 0 1-12 0v-5a6 6 0 0 1 6-6zM4 8.5h12"
private const val MOUSE_SPLIT = "M10 1.5v7"

object KeyNames {
    val MODIFIERS = intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_ALT_LEFT)

    /** Android has no key codes below 0; X's buttons are 1 left, 2 middle, 3 right. */
    const val MOUSE_LEFT = -1
    const val MOUSE_MIDDLE = -2
    const val MOUSE_RIGHT = -3

    fun isMouse(code: Int) = code < 0

    fun button(code: Int) = -code

    private val names: Map<Int, String> = buildMap {
        for (i in 0..25) put(KeyEvent.KEYCODE_A + i, ('A' + i).toString())
        for (i in 0..9) put(KeyEvent.KEYCODE_0 + i, i.toString())
        for (i in 1..12) put(KeyEvent.KEYCODE_F1 + i - 1, "F$i")
        putAll(mapOf(
            KeyEvent.KEYCODE_ESCAPE to "Esc", KeyEvent.KEYCODE_TAB to "Tab", KeyEvent.KEYCODE_SPACE to "Space",
            KeyEvent.KEYCODE_ENTER to "Enter", KeyEvent.KEYCODE_DEL to "Backspace", KeyEvent.KEYCODE_FORWARD_DEL to "Delete",
            KeyEvent.KEYCODE_INSERT to "Insert", KeyEvent.KEYCODE_MOVE_HOME to "Home", KeyEvent.KEYCODE_MOVE_END to "End",
            KeyEvent.KEYCODE_PAGE_UP to "PgUp", KeyEvent.KEYCODE_PAGE_DOWN to "PgDn", KeyEvent.KEYCODE_DPAD_UP to "Up",
            KeyEvent.KEYCODE_DPAD_DOWN to "Down", KeyEvent.KEYCODE_DPAD_LEFT to "Left",
            KeyEvent.KEYCODE_DPAD_RIGHT to "Right", KeyEvent.KEYCODE_GRAVE to "`", KeyEvent.KEYCODE_MINUS to "-",
            KeyEvent.KEYCODE_EQUALS to "=", KeyEvent.KEYCODE_LEFT_BRACKET to "[", KeyEvent.KEYCODE_RIGHT_BRACKET to "]",
            KeyEvent.KEYCODE_BACKSLASH to "\\", KeyEvent.KEYCODE_SEMICOLON to ";", KeyEvent.KEYCODE_APOSTROPHE to "'",
            KeyEvent.KEYCODE_COMMA to ",", KeyEvent.KEYCODE_PERIOD to ".", KeyEvent.KEYCODE_SLASH to "/",
            KeyEvent.KEYCODE_CAPS_LOCK to "Caps", KeyEvent.KEYCODE_SHIFT_LEFT to "Shift",
            KeyEvent.KEYCODE_CTRL_LEFT to "Ctrl", KeyEvent.KEYCODE_ALT_LEFT to "Alt",
            MOUSE_LEFT to "Left click", MOUSE_MIDDLE to "Middle click", MOUSE_RIGHT to "Right click",
        ))
    }

    private val light: Set<Int> = names.keys.filter { code ->
        code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z || code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ||
            names.getValue(code).length == 1 || code == KeyEvent.KEYCODE_SPACE
    }.toSet()

    const val GAP = 0
    val KEYBOARD: List<List<Pair<Int, Float>>> = listOf(
        listOf(KeyEvent.KEYCODE_ESCAPE to 1f, GAP to 1f) + (1..4).fn() + listOf(GAP to 0.5f) + (5..8).fn() +
            listOf(GAP to 0.5f) + (9..12).fn() + listOf(GAP to 3.5f),
        listOf(KeyEvent.KEYCODE_GRAVE to 1f) + "1234567890".keys() +
            listOf(KeyEvent.KEYCODE_MINUS to 1f, KeyEvent.KEYCODE_EQUALS to 1f, KeyEvent.KEYCODE_DEL to 2f, GAP to 1.5f,
                   KeyEvent.KEYCODE_MOVE_HOME to 1f, KeyEvent.KEYCODE_PAGE_UP to 1f),
        listOf(KeyEvent.KEYCODE_TAB to 1.5f) + "QWERTYUIOP".keys() +
            listOf(KeyEvent.KEYCODE_LEFT_BRACKET to 1f, KeyEvent.KEYCODE_RIGHT_BRACKET to 1f,
                   KeyEvent.KEYCODE_BACKSLASH to 1.5f, GAP to 0.5f, KeyEvent.KEYCODE_FORWARD_DEL to 1f,
                   KeyEvent.KEYCODE_MOVE_END to 1f, KeyEvent.KEYCODE_PAGE_DOWN to 1f),
        listOf(KeyEvent.KEYCODE_CAPS_LOCK to 1.75f) + "ASDFGHJKL".keys() +
            listOf(KeyEvent.KEYCODE_SEMICOLON to 1f, KeyEvent.KEYCODE_APOSTROPHE to 1f, KeyEvent.KEYCODE_ENTER to 2.25f),
        listOf(KeyEvent.KEYCODE_SHIFT_LEFT to 2.25f) + "ZXCVBNM".keys() +
            listOf(KeyEvent.KEYCODE_COMMA to 1f, KeyEvent.KEYCODE_PERIOD to 1f, KeyEvent.KEYCODE_SLASH to 1f,
                   GAP to 4.25f, KeyEvent.KEYCODE_DPAD_UP to 1f),
        listOf(KeyEvent.KEYCODE_CTRL_LEFT to 1.25f, KeyEvent.KEYCODE_ALT_LEFT to 1.25f, KeyEvent.KEYCODE_SPACE to 6.25f,
               GAP to 1.25f, MOUSE_LEFT to 1f, MOUSE_MIDDLE to 1f, MOUSE_RIGHT to 1f, GAP to 2.5f,
               KeyEvent.KEYCODE_DPAD_LEFT to 1f, KeyEvent.KEYCODE_DPAD_DOWN to 1f, KeyEvent.KEYCODE_DPAD_RIGHT to 1f),
    )

    private fun IntRange.fn() = map { (KeyEvent.KEYCODE_F1 + it - 1) to 1f }
    private fun String.keys() = map { (if (it.isDigit()) KeyEvent.KEYCODE_0 + (it - '0') else KeyEvent.KEYCODE_A + (it - 'A')) to 1f }

    fun name(code: Int) = names[code] ?: "?"

    fun legend(name: String, units: Float) = if (units < 1.5f) SHORT[name] ?: name else name

    private val SHORT = mapOf("Backspace" to "Bksp", "Delete" to "Del")

    fun sign(codes: IntArray): KeyIcon? = when (codes.singleOrNull()) {
        KeyEvent.KEYCODE_DPAD_UP -> KeyIcon.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> KeyIcon.DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> KeyIcon.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> KeyIcon.RIGHT
        MOUSE_LEFT -> KeyIcon.MOUSE_LEFT
        MOUSE_MIDDLE -> KeyIcon.MOUSE_MIDDLE
        MOUSE_RIGHT -> KeyIcon.MOUSE_RIGHT
        else -> null
    }

    fun label(codes: IntArray): String {
        val mods = MODIFIERS.filter { it in codes }
        val rest = codes.filter { it !in MODIFIERS }
        return (mods + rest).joinToString("+", transform = ::name)
    }

    fun legend(codes: IntArray): Pair<String, String> {
        val mods = MODIFIERS.filter { it in codes }
        val rest = codes.filter { it !in MODIFIERS }
        return if (mods.isEmpty() || rest.isEmpty()) "" to label(codes)
               else mods.joinToString("+", transform = ::name) to rest.joinToString("+", transform = ::name)
    }

    fun light(codes: IntArray) = codes.size == 1 && codes[0] in light

    fun withModifiers(modifiers: Collection<Int>, key: Int): IntArray =
        (MODIFIERS.filter { it in modifiers && it != key } + key).toIntArray()
}

/** Two keys can both hold Ctrl (a latched Ctrl and Undo's Ctrl+Z). */
class KeyOut(private val send: (code: Int, down: Boolean) -> Unit) {
    private val held = LinkedHashMap<Int, Int>()

    fun press(codes: IntArray) {
        for (code in codes) {
            val count = held[code] ?: 0
            held[code] = count + 1
            if (count == 0) send(code, true)
        }
    }

    fun release(codes: IntArray) {
        for (i in codes.indices.reversed()) {
            val code = codes[i]
            val count = held[code] ?: continue
            if (count > 1) held[code] = count - 1
            else {
                held.remove(code)
                send(code, false)
            }
        }
    }

    fun releaseAll() {
        val codes = held.keys.toList()
        held.clear()
        for (i in codes.indices.reversed()) send(codes[i], false)
    }

    fun isHeld(code: Int) = code in held

    fun heldButtons(): IntArray = held.keys.filter(KeyNames::isMouse).toIntArray()
}

object Keys {
    class Place(val x: Float, val y: Float, val drawer: String? = null)

    class Def(
        val id: String,
        val kind: Kind,
        val name: String,
        val codes: IntArray = IntArray(0),
        val icon: KeyIcon? = null,
        val label: String = "",
        val units: Float = 1f,
        val size: Float = KEY,
        val latch: Boolean = false,
        val shows: String? = null,
        val places: Map<String, Place> = emptyMap(),
    )

    private fun key(id: String, name: String, vararg codes: Int, units: Float = 1f,
                    latch: Boolean = false, shows: String? = null, places: Map<String, Place> = emptyMap()) =
        Def(id, Kind.Key, name, codes, units = units, latch = latch, shows = shows, places = places)

    private fun inDrawer(drawer: String, vararg sets: String) = sets.associateWith { Place(0f, 0f, drawer) }
    private fun at(x: Float, y: Float, vararg sets: String) = sets.associateWith { Place(x, y) }

    private fun digit(n: Int) = key("$n", "$n", KeyEvent.KEYCODE_0 + n,
                                    places = inDrawer(NUMBERS, KeySets.GAME, KeySets.WINDOW))

    // Factorio's own panels are the minimap at the top right, the shortcut bar and the quickbar along the bottom and
    // the weapons at the bottom left (a 3168 × 1440 frame on a vivo X200 Ultra).
    private const val OWN_SETS = "*"
    private const val ROW_Y = 0.0799f
    private const val ESC_X = 0.32f
    private const val MAP_X = 0.38f
    private const val RESEARCH_X = 0.44f
    private const val DRAWER_X = 0.5f
    private const val NUMBERS_X = 0.56f
    private const val LEFT_X = 0.2273f
    private const val RIGHT_X = 0.6992f
    private const val RIGHTMOST_X = 0.7592f
    private const val TOP_KEYS_Y = 0.4755f
    private const val UPPER_Y = 0.611f
    private const val LOWER_Y = 0.7465f
    private const val BOTTOM_Y = 0.9278f

    val catalog: List<Def> = listOf(
        key("esc", "Menu", KeyEvent.KEYCODE_ESCAPE, shows = KeySets.GAME,
            places = at(ESC_X, ROW_Y, KeySets.GAME, KeySets.MAP)),
        key("e", "Inventory", KeyEvent.KEYCODE_E, shows = KeySets.WINDOW,
            places = at(RIGHT_X, UPPER_Y, KeySets.GAME, KeySets.MAP)),
        key("m", "Map", KeyEvent.KEYCODE_M, shows = KeySets.MAP,
            places = at(MAP_X, ROW_Y, KeySets.GAME, KeySets.MAP)),
        key("t", "Research", KeyEvent.KEYCODE_T, shows = KeySets.WINDOW,
            places = at(RESEARCH_X, ROW_Y, KeySets.GAME, KeySets.MAP)),
        key("p", "Production", KeyEvent.KEYCODE_P, shows = KeySets.WINDOW),
        key("l", "Logistics", KeyEvent.KEYCODE_L, shows = KeySets.WINDOW),
        key("o", "Trains", KeyEvent.KEYCODE_O, shows = KeySets.WINDOW),
        key("b", "Blueprints", KeyEvent.KEYCODE_B, shows = KeySets.WINDOW),
        // E again closes the inventory.
        key("close", "Close", KeyEvent.KEYCODE_E, shows = KeySets.WINDOW,
            places = at(0.2109f, BOTTOM_Y, KeySets.WINDOW)),
        key("q", "Pipette", KeyEvent.KEYCODE_Q, places = at(RIGHT_X, LOWER_Y, KeySets.GAME)),
        key("r", "Rotate", KeyEvent.KEYCODE_R, places = at(RIGHTMOST_X, LOWER_Y, KeySets.GAME)),
        key("shift", "Shift", KeyEvent.KEYCODE_SHIFT_LEFT, units = 1.5f, latch = true,
            places = at(LEFT_X, LOWER_Y, KeySets.GAME) + at(0.047f, BOTTOM_Y, KeySets.WINDOW)),
        key("ctrl", "Ctrl", KeyEvent.KEYCODE_CTRL_LEFT, units = 1.5f, latch = true,
            places = at(LEFT_X, UPPER_Y, KeySets.GAME) + at(0.136f, BOTTOM_Y, KeySets.WINDOW)),
        key("alt", "Details", KeyEvent.KEYCODE_ALT_LEFT,
            places = inDrawer(DRAWER, KeySets.GAME, KeySets.MAP)),
        key("h", "Flip across", KeyEvent.KEYCODE_H),
        key("v", "Flip down", KeyEvent.KEYCODE_V),
        key("f", "Pick up", KeyEvent.KEYCODE_F, places = at(RIGHTMOST_X, UPPER_Y, KeySets.GAME)),
        key("z", "Drop", KeyEvent.KEYCODE_Z, places = inDrawer(DRAWER, KeySets.GAME)),
        key("x", "Quickbar row", KeyEvent.KEYCODE_X, places = inDrawer(DRAWER, KeySets.GAME)),
        key("undo", "Undo", KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_Z,
            places = inDrawer(DRAWER, KeySets.GAME, KeySets.MAP)),
        key("redo", "Redo", KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_Y),
        key("cut", "Cut", KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_X),
        key("copy", "Copy", KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_C,
            places = inDrawer(DRAWER, KeySets.GAME, KeySets.MAP)),
        key("paste", "Paste", KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_V,
            places = inDrawer(DRAWER, KeySets.GAME, KeySets.MAP)),
        key("space", "Shoot", KeyEvent.KEYCODE_SPACE, units = 2f,
            places = inDrawer(DRAWER, KeySets.GAME)),
        key("c", "Next weapon", KeyEvent.KEYCODE_C, places = inDrawer(DRAWER, KeySets.GAME)),
        key("vehicle", "Get in or out", KeyEvent.KEYCODE_ENTER, places = inDrawer(DRAWER, KeySets.GAME)),
        key("tab", "Dismiss a tip", KeyEvent.KEYCODE_TAB, places = at(RIGHT_X, TOP_KEYS_Y, KeySets.GAME)),
        Def("stick", Kind.KeyStick, "Stick", icon = KeyIcon.STICK, size = STICK,
            places = at(0.095f, 0.66f, KeySets.GAME, KeySets.MAP, OWN_SETS)),
        Def("trackpad", Kind.Trackpad, "Trackpad", units = Kind.Trackpad.HALF_WIDTH, size = TRACKPAD,
            places = at(0.89f, 0.72f, KeySets.GAME)),
    ) + (1..9).map(::digit) + listOf(
        key("backspace", "Backspace", KeyEvent.KEYCODE_DEL,
            places = inDrawer(NUMBERS, KeySets.GAME, KeySets.WINDOW)),
        digit(0),
        key("enter", "Enter", KeyEvent.KEYCODE_ENTER,
            places = inDrawer(NUMBERS, KeySets.GAME, KeySets.WINDOW)),
        key("console", "Console", KeyEvent.KEYCODE_GRAVE),
        key("mouse-left", "Left click", KeyNames.MOUSE_LEFT),
        key("mouse-right", "Right click", KeyNames.MOUSE_RIGHT),
        key("mouse-middle", "Middle click", KeyNames.MOUSE_MIDDLE, places = at(RIGHTMOST_X, TOP_KEYS_Y, KeySets.GAME)),
        Def("keyboard", Kind.ToolKey(Tool.KEYBOARD), "Keyboard", icon = KeyIcon.KEYBOARD,
            places = inDrawer(DRAWER, KeySets.GAME, KeySets.MAP, OWN_SETS)),
        Def("edit", Kind.ToolKey(Tool.ADJUST), "Edit keys", icon = KeyIcon.EDIT,
            places = inDrawer(DRAWER, KeySets.GAME, KeySets.MAP, OWN_SETS)),
        Def("hide", Kind.ToolKey(Tool.HIDE), "Hide keys", icon = KeyIcon.HIDE,
            places = inDrawer(DRAWER, KeySets.GAME, KeySets.MAP, OWN_SETS)),
        Def(DRAWER, Kind.Drawer(), "More", icon = KeyIcon.DOTS,
            places = at(DRAWER_X, ROW_Y, KeySets.GAME, KeySets.MAP, OWN_SETS)),
        // A phone's numpad: 1 2 3, 4 5 6, 7 8 9, then Backspace, 0 and Enter.
        Def(NUMBERS, Kind.Drawer(columns = 3), "Numbers", label = "123",
            places = at(NUMBERS_X, ROW_Y, KeySets.GAME) + at(0.2715f, BOTTOM_Y, KeySets.WINDOW)),
    )

    fun controls(set: String, trackpad: Boolean = false): List<Control> = catalog.map { def ->
        val place = (def.places[set] ?: def.places[OWN_SETS].takeIf { set.startsWith(KeySets.OWN) })
            ?.takeIf { trackpad || def.kind !is Kind.Trackpad }
        Control(def.id, def.kind, place?.takeIf { it.drawer == null }?.x ?: NEW_X,
                place?.takeIf { it.drawer == null }?.y ?: NEW_Y, def.size, label = def.label, name = def.name,
                keyIcon = def.icon, defaultShown = place != null, defaultDrawer = place?.drawer,
                defaultLatch = def.latch, defaultCodes = def.codes, defaultShows = def.shows,
                defaultUnits = def.units)
    }

    fun own(id: String, codes: IntArray, units: Float = 1f, shows: String? = null) =
        Control(id, Kind.Key, NEW_X, NEW_Y, KEY, name = KeyNames.label(codes),
                defaultCodes = codes, defaultShows = shows, defaultUnits = units, own = true)

    fun stickDirections(dx: Float, dy: Float, r: Float) = DpadDir.aim(dx, dy, r, STICK_DEAD_ZONE)

    fun stickCode(dir: DpadDir) = when (dir) {
        DpadDir.UP -> KeyEvent.KEYCODE_W
        DpadDir.DOWN -> KeyEvent.KEYCODE_S
        DpadDir.LEFT -> KeyEvent.KEYCODE_A
        DpadDir.RIGHT -> KeyEvent.KEYCODE_D
    }

    val LONG_PRESSES = intArrayOf(300, 500, 1000)

    /** The caps are rendered only in these widths (kc-pearl-1.25). */
    val WIDTHS = floatArrayOf(1f, 1.25f, 1.5f, 1.75f, 2f, 2.25f, 2.75f, 6.25f)

    fun widthName(units: Float) = if (units % 1f == 0f) units.toInt().toString() else units.toString()

    fun widthIndex(units: Float): Int {
        var best = 0
        for (i in WIDTHS.indices) if (abs(WIDTHS[i] - units) < abs(WIDTHS[best] - units)) best = i
        return best
    }

    const val DRAWER = "more"
    const val NUMBERS = "123"
    /** The drawer holds the way into the editor, and the editor's tools are in it. */
    fun kept(c: Control) = c.id == DRAWER || c.kind is Kind.ToolKey

    /**
     * Android and Apple ask 48 dp of a thumb's target (a phone is 1440 px, 384 dp tall sideways); the caps are rendered
     * at it (art/controls/controls.py UNIT).
     */
    const val KEY = 0.125f
    private const val STICK = 0.27f
    private const val TRACKPAD = 0.24f
    const val TOP_Y = ROW_Y
    const val BACK_X = 0.35f
    private const val NEW_X = 0.5f
    private const val NEW_Y = 0.5f
    private const val STICK_DEAD_ZONE = 0.3f
}
