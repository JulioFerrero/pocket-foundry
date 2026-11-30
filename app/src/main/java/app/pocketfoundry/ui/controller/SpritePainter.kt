package app.pocketfoundry.ui.controller

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import app.pocketfoundry.core.controller.DpadDir
import app.pocketfoundry.core.controller.PadButton

enum class Drawn { NONE, STILL, MOVING }

class SpritePainter(private val layout: PadLayout) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val src = Rect()
    private val dst = RectF()
    private val moves = HashMap<Any, Move>()
    var sprites: SpriteSet? = null
        set(value) {
            if (value !== field) moves.clear()
            field = value
        }

    fun draw(canvas: Canvas, c: Control, x: Float, y: Float, r: Float, box: Boolean, now: Long, pressed: Boolean,
             units: Float = c.units): Drawn {
        val set = sprites ?: return Drawn.NONE
        val size = 2 * r
        val kind = c.kind
        return when {
            kind.cap -> drawCap(canvas, set, c, x, y, size, now, pressed, units)
            kind is Kind.Trackpad -> drawStill(canvas, set.getOrLoad("trackpad-k") ?: set.getOrLoad("trackpad"), x, y, size)
            kind.isRightStick && box -> drawStill(canvas, set.getOrLoad("trackpad"), x, y, size)
            kind is Kind.Stick || kind is Kind.KeyStick -> drawStick(canvas, set, c, x, y, size, now, pressed)
            kind is Kind.Dpad -> drawDpad(canvas, set, c, x, y, size, now)
            else -> drawButton(canvas, set, c, x, y, size, now, pressed)
        }
    }

    private fun drawStick(canvas: Canvas, set: SpriteSet, c: Control, x: Float, y: Float, size: Float, now: Long,
                          pressed: Boolean): Drawn {
        val right = c.kind.isRightStick
        val keyStick = c.kind is Kind.KeyStick
        val base = (if (keyStick) set.getOrLoad("stick-base-k") else null) ?: set.getOrLoad("stick-base")
            ?: return Drawn.NONE
        val own = when {
            right -> set.getOrLoad("stick-knob-r")
            keyStick -> set.getOrLoad("stick-knob-k")
            else -> null
        }
        val knob = own ?: set.getOrLoad("stick-knob") ?: return Drawn.NONE
        val held = pressed && !c.originX.isNaN()
        still(canvas, base, if (held) c.originX else x, if (held) c.originY else y, size)
        val click = if (right) PadButton.RIGHT_STICK else PadButton.LEFT_STICK
        return drawStrip(canvas, c, knob, clicked(click), if (held) c.knobX else x, if (held) c.knobY else y, size, now)
    }

    private fun drawDpad(canvas: Canvas, set: SpriteSet, c: Control, x: Float, y: Float, size: Float, now: Long): Drawn {
        val base = set.getOrLoad("dpad-base") ?: return Drawn.NONE
        still(canvas, base, x, y, size)
        // A diagonal may still be loading (ControlSprites.LATER).
        val strip = dpadStrip(c.dpad)?.let { set.getOrLoad(it) }
            ?: dpadStrip(c.dpad and (DpadDir.UP.bit or DpadDir.DOWN.bit))?.let { set.getOrLoad(it) }
            ?: moves[c]?.strip?.takeUnless { it.bitmap.isRecycled }
            ?: set.getOrLoad("dpad-up")
            ?: return Drawn.NONE
        return drawStrip(canvas, c, strip, c.dpad != 0, x, y, size, now)
    }

    private fun drawCap(canvas: Canvas, set: SpriteSet, c: Control, x: Float, y: Float, size: Float, now: Long,
                        pressed: Boolean, units: Float): Drawn {
        val strip = set.getOrLoad(capName(c.light, units)) ?: return Drawn.NONE
        drawBase(canvas, set, strip, x, y, size)
        return drawStrip(canvas, c, strip, pressed, x, y, size, now)
    }

    private fun drawButton(canvas: Canvas, set: SpriteSet, c: Control, x: Float, y: Float, size: Float, now: Long,
                           pressed: Boolean): Drawn {
        val name = STRIPS[c.id] ?: return Drawn.NONE
        val strip = set.getOrLoad(name) ?: return Drawn.NONE
        drawBase(canvas, set, strip, x, y, size)
        return drawStrip(canvas, c, strip, pressed, x, y, size, now)
    }

    private fun drawBase(canvas: Canvas, set: SpriteSet, strip: Sprite, x: Float, y: Float, size: Float) {
        val base = strip.base?.let { set.getOrLoad(it) } ?: return
        still(canvas, base, x, y, size)
    }

    private fun drawStill(canvas: Canvas, sprite: Sprite?, x: Float, y: Float, size: Float): Drawn {
        if (sprite == null) return Drawn.NONE
        still(canvas, sprite, x, y, size)
        return Drawn.STILL
    }

    fun hasCap(light: Boolean, units: Float) = sprites?.getOrLoad(capName(light, units)) != null

    fun plainCap(canvas: Canvas, light: Boolean, units: Float, x: Float, y: Float, size: Float): Drawn =
        drawStill(canvas, sprites?.getOrLoad(capName(light, units)), x, y, size)

    private fun capName(light: Boolean, units: Float) = CAPS[if (light) 1 else 0][Keys.widthIndex(units)]

    private fun clicked(button: PadButton): Boolean {
        val controls = layout.shownControls
        for (i in controls.indices) {
            val c = controls[i]
            if ((c.kind as? Kind.Button)?.button == button) return c.pointers.isNotEmpty()
        }
        return false
    }

    private fun still(canvas: Canvas, s: Sprite, x: Float, y: Float, size: Float) = frame(canvas, s, 0, x, y, size)

    private fun frame(canvas: Canvas, s: Sprite, index: Int, x: Float, y: Float, size: Float) {
        val k = size / s.controlH
        src.set(index * s.frameW, 0, (index + 1) * s.frameW, s.frameH)
        dst.set(x - s.cx * k, y - s.cy * k, x + (s.frameW - s.cx) * k, y + (s.frameH - s.cy) * k)
        canvas.drawBitmap(s.bitmap, src, dst, paint)
    }

    fun drawToolbar(canvas: Canvas, tools: List<Tool>, down: BooleanArray, left: Float, top: Float, key: Float,
                    now: Long): Drawn {
        val set = sprites ?: return Drawn.NONE
        val row = set.toolbar ?: return Drawn.NONE
        val start = set.getOrLoad(row.optString("left")) ?: return Drawn.NONE
        val middle = set.getOrLoad(row.optString("middle")) ?: return Drawn.NONE
        val end = set.getOrLoad(row.optString("right")) ?: return Drawn.NONE
        // A key may still be loading (ControlSprites.LATER).
        for (i in tools.indices) if (set.getOrLoad(TOOL_STRIPS.getValue(tools[i])) == null) return Drawn.NONE
        val keySize = row.getDouble("keySize").toFloat()
        val k = key / keySize
        var x = left - (row.getDouble("firstKeyX").toFloat() - keySize / 2) * k
        val y = top + key / 2 - row.getDouble("keyY").toFloat() * k
        x = piece(canvas, start, x, y, k)
        for (i in 1 until tools.size) x = piece(canvas, middle, x, y, k)
        piece(canvas, end, x, y, k)
        var moving = false
        for (i in tools.indices) {
            val tool = tools[i]
            val strip = set.getOrLoad(TOOL_STRIPS.getValue(tool)) ?: continue
            val drawn = drawStrip(canvas, tool, strip, down[i], left + i * key + key / 2, top + key / 2, key, now)
            if (drawn == Drawn.MOVING) moving = true
        }
        return if (moving) Drawn.MOVING else Drawn.STILL
    }

    private fun piece(canvas: Canvas, s: Sprite, x: Float, y: Float, k: Float): Float {
        val w = s.frameW / s.ratio * k
        src.set(0, 0, s.frameW, s.frameH)
        dst.set(x, y, x + w, y + s.frameH / s.ratio * k)
        canvas.drawBitmap(s.bitmap, src, dst, paint)
        return x + w
    }

    private fun drawStrip(canvas: Canvas, key: Any, s: Sprite, down: Boolean, x: Float, y: Float, size: Float,
                          now: Long): Drawn {
        val move = moves.getOrPut(key) { Move() }
        if (down) {
            if (!move.down) move.start(Phase.PRESS, 0, now)
            move.strip = s
        } else if (move.down) {
            val at = move.pressIndex(now)
            if (move.phase == Phase.PRESS && at < TRAVEL) move.start(Phase.UNPRESS, at, now)
            else move.start(Phase.RELEASE, 0, now)
        }
        move.down = down
        // The sprites a press began on may since be let go (another size, or the game screen gone and back).
        val strip = move.strip?.takeUnless { it.bitmap.isRecycled } ?: s
        val steps = ((now - move.since) * strip.fps / 1000).toInt()
        var index = 0
        var moving = true
        when (move.phase) {
            Phase.PRESS -> {
                val i = move.from + steps
                if (i >= strip.press.lastIndex) { move.phase = Phase.HELD; index = strip.held; moving = false }
                else index = strip.press[i]
            }
            Phase.UNPRESS -> {
                val i = move.from - steps
                if (i <= 0) { move.phase = Phase.REST; moving = false } else index = strip.press[i]
            }
            Phase.RELEASE -> {
                if (steps >= strip.release.size) { move.phase = Phase.REST; moving = false }
                else index = strip.release[steps]
            }
            Phase.HELD -> { index = strip.held; moving = false }
            Phase.REST -> moving = false
        }
        frame(canvas, strip, index, x, y, size)
        return if (moving) Drawn.MOVING else Drawn.STILL
    }

    private enum class Phase { REST, PRESS, HELD, UNPRESS, RELEASE }

    private class Move {
        var down = false
        var strip: Sprite? = null
        var phase = Phase.REST
        var from = 0
        var since = 0L

        fun start(phase: Phase, from: Int, now: Long) {
            this.phase = phase
            this.from = from
            since = now
        }

        fun pressIndex(now: Long): Int {
            val strip = strip ?: return 0
            return if (phase == Phase.PRESS) (from + ((now - since) * strip.fps / 1000).toInt()).coerceAtMost(strip.press.lastIndex)
            else strip.press.lastIndex
        }
    }

    private fun dpadStrip(bits: Int): String? {
        val up = bits and DpadDir.UP.bit != 0
        val down = bits and DpadDir.DOWN.bit != 0
        val left = bits and DpadDir.LEFT.bit != 0
        val right = bits and DpadDir.RIGHT.bit != 0
        return when {
            up && left -> "dpad-up-left"
            up && right -> "dpad-up-right"
            down && left -> "dpad-down-left"
            down && right -> "dpad-down-right"
            up -> "dpad-up"
            down -> "dpad-down"
            left -> "dpad-left"
            right -> "dpad-right"
            else -> null
        }
    }

    companion object {
        private const val TRAVEL = 4
        private val STRIPS = mapOf(
            "A" to "a", "B" to "b", "X" to "x", "Y" to "y", "LB" to "lb", "RB" to "rb", "LT" to "lt", "RT" to "rt",
            "VIEW" to "view", "MENU" to "menu", "L3" to "l3", "R3" to "r3",
        )
        private val TOOL_STRIPS = Tool.entries.associateWith { "tool-" + (if (it == Tool.OPTIONS) Tool.ADJUST else it).name.lowercase() }
        val CAPS = arrayOf("slate", "pearl").map { tone -> Keys.WIDTHS.map { "kc-$tone-${Keys.widthName(it)}" } }
    }
}
