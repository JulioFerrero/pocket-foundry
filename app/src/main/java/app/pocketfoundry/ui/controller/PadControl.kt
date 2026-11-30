package app.pocketfoundry.ui.controller

import app.pocketfoundry.core.controller.DpadDir
import app.pocketfoundry.core.controller.VirtualPad
import app.pocketfoundry.core.controller.VirtualPad.Source.SCREEN
import app.pocketfoundry.core.controller.PadAxis
import app.pocketfoundry.core.controller.PadButton
import kotlin.math.hypot

sealed class Kind(val reach: Float, val follows: Boolean, val cap: Boolean = false, val fitsDrawer: Boolean = false) {
    class Stick(val axisX: PadAxis, val axisY: PadAxis) : Kind(1.3f, true)
    object Dpad : Kind(1.15f, true)
    class Button(val button: PadButton) : Kind(1.2f, false)
    class Trigger(val axis: PadAxis) : Kind(1.2f, false)
    object Key : Kind(1.15f, false, cap = true, fitsDrawer = true)
    object KeyStick : Kind(1.3f, true)
    class Drawer(val columns: Int = 5) : Kind(1.15f, false, cap = true)
    class ToolKey(val tool: Tool) : Kind(1.15f, false, cap = true, fitsDrawer = true)
    object Trackpad : Kind(1f, false) {
        /** The rendered trackpad is 605 x 346. */
        const val HALF_WIDTH = 1.75f
    }
}

val Kind.isRightStick get() = this is Kind.Stick && axisX == PadAxis.RIGHT_X

enum class Anchor(val across: Float, val down: Float) { TOP(0.5f, 0f), LEFT(0f, 1f), RIGHT(1f, 1f) }

enum class Icon { VIEW, MENU }

class Control(
    val id: String,
    val kind: Kind,
    val defaultX: Float,
    val defaultY: Float,
    val size: Float,
    glyph: String?,
    val pill: Boolean = false,
    val icon: Icon? = null,
    label: String = if (icon == null) id else "",
    var name: String = id,
    val keyIcon: KeyIcon? = null,
    val defaultShown: Boolean = true,
    val defaultDrawer: String? = null,
    val defaultLatch: Boolean = false,
    val defaultCodes: IntArray = IntArray(0),
    val defaultShows: String? = null,
    val defaultUnits: Float = if (pill) 2f else 1f,
    val own: Boolean = false,
) {
    var label = if (kind is Kind.Key) KeyNames.label(defaultCodes) else label
        private set
    var legendTop = ""
        private set
    var legendMain = ""
        private set
    var light = false
        private set
    var codes: IntArray = defaultCodes
        set(value) {
            field = value
            label = KeyNames.label(value)
            if (own) name = label
            legend()
        }
    var shows = defaultShows
    var units = defaultUnits
    val anchor = when {
        defaultY < 0.2f -> Anchor.TOP
        defaultX < 0.5f -> Anchor.LEFT
        else -> Anchor.RIGHT
    }
    val idleGlyph = glyph?.replace("*", "color")
    val pressedGlyph = glyph?.replace("*", "black")

    var shown = defaultShown
    var drawer = defaultDrawer
    val inDrawer get() = drawer != null
    var latch = defaultLatch
    var longPressMs = 0
    var waiting = false
        private set
    var x = defaultX
    var y = defaultY
    var scale = 1f

    val pointers = ArrayList<Int>(2)
    var originX = 0f
    var originY = 0f
    var knobX = 0f
    var knobY = 0f
    var dpad = 0
    private var keyOut: KeyOut? = null

    init {
        if (kind is Kind.Key) legend()
    }

    private fun legend() {
        val (top, main) = KeyNames.legend(codes)
        legendTop = top
        legendMain = main
        light = KeyNames.light(codes)
    }

    fun scaleTo(value: Float) {
        scale = editorScale(value)
    }

    fun resetPlacement() {
        shown = defaultShown
        drawer = defaultDrawer
        latch = defaultLatch
        longPressMs = 0
        if (!codes.contentEquals(defaultCodes)) codes = defaultCodes
        shows = defaultShows
        units = defaultUnits
        x = defaultX
        y = defaultY
        scale = 1f
    }

    fun press(id: Int, touchX: Float, touchY: Float, layout: PadLayout): Boolean {
        if (id in pointers) return false   // its lift went missing
        pointers += id
        if (pointers.size > 1) return false
        return when (val k = kind) {
            is Kind.Stick -> {
                centreKnob(touchX, touchY)
                false
            }
            Kind.KeyStick -> {
                keyOut = layout.keyOut
                centreKnob(touchX, touchY)
                false
            }
            Kind.Dpad -> aim(touchX, touchY, layout)
            is Kind.Button -> { VirtualPad.button(SCREEN, k.button, true); true }
            is Kind.Trigger -> { VirtualPad.axis(SCREEN, k.axis, VirtualPad.AXIS_MAX); true }
            Kind.Key -> {
                val out = layout.keyOut ?: return true
                keyOut = out
                if (longPressMs > 0) {
                    waiting = true
                    return false
                }
                when {
                    !latch -> out.press(codes)
                    layout.toggleLatched(this) -> out.press(codes)
                    else -> out.release(codes)
                }
                true
            }
            is Kind.Drawer, is Kind.ToolKey -> true
            Kind.Trackpad -> false
        }
    }

    fun longPressed(): Boolean {
        if (!waiting || pointers.isEmpty()) return false
        waiting = false
        keyOut?.press(codes)
        return true
    }

    fun follow(touchX: Float, touchY: Float, layout: PadLayout): Boolean = when (val k = kind) {
        is Kind.Stick -> {
            moveKnob(touchX, touchY, layout.radius(this))
            VirtualPad.axis(SCREEN, k.axisX, (knobDx() / layout.radius(this) * VirtualPad.AXIS_MAX).toInt())
            VirtualPad.axis(SCREEN, k.axisY, (knobDy() / layout.radius(this) * VirtualPad.AXIS_MAX).toInt())
            false
        }
        Kind.KeyStick -> {
            moveKnob(touchX, touchY, layout.radius(this))
            holdKeys(Keys.stickDirections(knobDx(), knobDy(), layout.radius(this)))
        }
        Kind.Dpad -> aim(touchX, touchY, layout)
        else -> false
    }

    fun lift(id: Int): Boolean {
        val wasFirst = pointers[0] == id
        pointers -= id
        val handOver = pointers.isNotEmpty() && wasFirst && kind.follows
        if (pointers.isNotEmpty() && !handOver) return false
        if (kind is Kind.Key && latch) return true
        release()
        originX = Float.NaN
        return true
    }

    fun release() {
        when (val k = kind) {
            is Kind.Stick -> {
                VirtualPad.axis(SCREEN, k.axisX, 0)
                VirtualPad.axis(SCREEN, k.axisY, 0)
            }
            Kind.Dpad -> setDpad(0)
            is Kind.Button -> VirtualPad.button(SCREEN, k.button, false)
            is Kind.Trigger -> VirtualPad.axis(SCREEN, k.axis, 0)
            Kind.KeyStick -> holdKeys(0)
            // A long-press key lifted before its time sent nothing: its codes may be another key's, held.
            Kind.Key -> when {
                waiting -> waiting = false
                !latch -> keyOut?.release(codes)
            }
            is Kind.Drawer, is Kind.ToolKey, Kind.Trackpad -> {}
        }
    }

    private fun centreKnob(touchX: Float, touchY: Float) {
        originX = touchX
        originY = touchY
        knobX = touchX
        knobY = touchY
    }

    private fun moveKnob(touchX: Float, touchY: Float, r: Float) {
        if (originX.isNaN()) { originX = touchX; originY = touchY }
        var dx = touchX - originX
        var dy = touchY - originY
        val distance = hypot(dx, dy)
        if (distance > r) {
            dx *= r / distance
            dy *= r / distance
        }
        knobX = originX + dx
        knobY = originY + dy
    }

    private fun knobDx() = knobX - originX
    private fun knobDy() = knobY - originY

    private fun holdKeys(state: Int): Boolean {
        val out = keyOut
        val changed = dpad xor state
        if (out != null) for (dir in DpadDir.ALL) {
            if (changed and dir.bit == 0) continue
            val code = intArrayOf(Keys.stickCode(dir))
            if (state and dir.bit != 0) out.press(code) else out.release(code)
        }
        dpad = state
        return state and changed != 0
    }

    private fun aim(touchX: Float, touchY: Float, layout: PadLayout) =
        setDpad(DpadDir.aim(touchX - layout.cx(this), touchY - layout.cy(this), layout.radius(this), DPAD_DEAD_ZONE))

    private fun setDpad(state: Int): Boolean {
        val pressed = VirtualPad.dpad(SCREEN, dpad, state)
        dpad = state
        return pressed
    }

    private companion object {
        const val DPAD_DEAD_ZONE = 0.2f
    }
}

/** A later control is drawn on top and wins a touch. */
fun defaultControls() = listOf(
    Control("LS", Kind.Stick(PadAxis.LEFT_X, PadAxis.LEFT_Y), 0.10f, 0.70f, 0.28f, "joycon/*/L-stick", label = "L", name = "L stick"),
    Control("DPAD", Kind.Dpad, 0.245f, 0.88f, 0.20f, glyph = null, label = "", name = "D-pad"),
    Control("Y", Kind.Button(PadButton.NORTH), 0.885f, 0.635f, FACE, "joycon/*/Y"),
    Control("A", Kind.Button(PadButton.SOUTH), 0.885f, 0.895f, FACE, "joycon/*/A"),
    Control("X", Kind.Button(PadButton.WEST), 0.827f, 0.765f, FACE, "joycon/*/X"),
    Control("B", Kind.Button(PadButton.EAST), 0.943f, 0.765f, FACE, "joycon/*/B"),
    Control("LB", Kind.Button(PadButton.LEFT_SHOULDER), 0.075f, 0.42f, 0.10f, "xbox/*/LB", pill = true),
    Control("LT", Kind.Trigger(PadAxis.LEFT_TRIGGER), 0.17f, 0.42f, 0.085f, "xbox/*/LT", pill = true),
    Control("RB", Kind.Button(PadButton.RIGHT_SHOULDER), 0.83f, 0.42f, 0.085f, "xbox/*/RB", pill = true),
    Control("RT", Kind.Trigger(PadAxis.RIGHT_TRIGGER), 0.925f, 0.42f, 0.10f, "xbox/*/RT", pill = true),
    Control("VIEW", Kind.Button(PadButton.BACK), 0.5f - TOP_ROW_PITCH, TOP_ROW_Y, 0.085f, "xbox/*/windows", icon = Icon.VIEW,
            name = "Map"),
    Control("MENU", Kind.Button(PadButton.START), 0.5f + TOP_ROW_PITCH, TOP_ROW_Y, 0.085f, "steam-deck/*/menu",
            icon = Icon.MENU, name = "Menu"),
    Control(Keys.DRAWER, Kind.Drawer(columns = 3), 0.5f, TOP_ROW_Y, 0.085f, glyph = null, label = "", name = "More",
            keyIcon = KeyIcon.DOTS),
    tool("edit", Tool.ADJUST, "Edit controls", KeyIcon.EDIT),
    tool("keyboard", Tool.KEYBOARD, "Keyboard", KeyIcon.KEYBOARD),
    tool("hide", Tool.HIDE, "Hide controls", KeyIcon.HIDE),
    Control("RS", Kind.Stick(PadAxis.RIGHT_X, PadAxis.RIGHT_Y), 0.64f, 0.74f, 0.24f, "joycon/*/R-stick", label = "R", name = "R stick"),
    Control("L3", Kind.Button(PadButton.LEFT_STICK), 0.215f, 0.56f, 0.085f, "joycon/*/L-stick-press"),
    Control("R3", Kind.Button(PadButton.RIGHT_STICK), 0.785f, 0.56f, 0.085f, "joycon/*/R-stick-press"),
)

private fun tool(id: String, tool: Tool, name: String, icon: KeyIcon) =
    Control(id, Kind.ToolKey(tool), 0f, 0f, Keys.KEY, glyph = null, label = "", name = name, keyIcon = icon,
            defaultDrawer = Keys.DRAWER)

fun editorScale(value: Float) = value.coerceIn(MIN_SCALE, MAX_SCALE)

private const val FACE = 0.122f
private const val TOP_ROW_Y = 0.0675f
private const val TOP_ROW_PITCH = 0.0523f
private const val MIN_SCALE = 0.6f
private const val MAX_SCALE = 1.8f
