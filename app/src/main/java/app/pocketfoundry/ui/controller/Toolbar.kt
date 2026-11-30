package app.pocketfoundry.ui.controller

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import app.pocketfoundry.ui.kit.GuiSheet
import kotlin.math.roundToInt

enum class Tool { ADJUST, KEYBOARD, HIDE, SHOW, ADD, REMOVE, SMALLER, BIGGER, OPACITY, OPTIONS, TOUCH, RESET, DONE }

/** [editing]: the layout editor is on. */
class Toolbar(private val layout: PadLayout, private val painter: PadPainter, private val editing: () -> Boolean) {
    private val held = arrayOfNulls<Tool>(ControllerView.POINTER_IDS)
    private val box = RectF()
    private val rect = RectF()
    private val path = Path()
    private val icon = painter.icon
    private val solid = painter.fill

    val size get() = layout.frame * TOOL_SIZE
    /**
     * Mouse & keys' keys are along the top, and so are the pad's Map, More and Menu: the editor's toolbar is at the
     * bottom, over Factorio's quickbar. Playing, the pad's Show or Keyboard is at the top, where More is.
     */
    val top get() = if (layout.keysMode || editing()) layout.height - size - layout.frame * TOOLBAR_TOP
                    else layout.frame * TOOLBAR_TOP

    /** A tool's touch area has a margin, unless a control is there. */
    fun press(id: Int, tools: List<Tool>, x: Float, y: Float, controlsShown: Boolean): Boolean {
        held[id] = hit(tools, x, y, 0f)
            ?: hit(tools, x, y, size * TOUCH_MARGIN)?.takeIf { !controlsShown || layout.controlAt(x, y) == null }
        return held[id] != null
    }

    fun lift(id: Int): Tool? = held[id].also { held[id] = null }

    fun releaseAll() = held.fill(null)

    private fun hit(tools: List<Tool>, x: Float, y: Float, margin: Float): Tool? {
        for (i in tools.indices) {
            place(i, tools.size)
            box.inset(-margin, -margin)
            if (box.contains(x, y)) return tools[i]
        }
        return null
    }

    private fun place(index: Int, count: Int) {
        val s = size
        val left = layout.width / 2f - count * s / 2f + index * s
        box.set(left, top, left + s, top + s)
    }

    /** Returns whether a key is still moving, so another frame should follow. */
    fun draw(canvas: Canvas, sheet: GuiSheet?, tools: List<Tool>, adding: Boolean, now: Long): Boolean {
        val moving = drawKeys(canvas, sheet, tools, adding, now)
        // The layout's opacity by its key, on the side away from the controls: at 0 they don't show, yet work.
        val opacity = tools.indexOf(Tool.OPACITY)
        if (opacity >= 0 && !adding) {
            place(opacity, tools.size)
            val s = size
            val y = if (top > layout.height / 2f) box.top - s * 0.28f else box.bottom + s * 0.28f
            painter.shadowedLetter(canvas, "${(layout.opacity * 100).roundToInt()}%", box.centerX(), y, s * 0.3f)
        }
        return moving
    }

    private fun drawKeys(canvas: Canvas, sheet: GuiSheet?, tools: List<Tool>, adding: Boolean, now: Long): Boolean {
        val s = size
        place(0, tools.size)
        painter.sprites.drawToolbar(canvas, tools, held, adding, box.left, box.top, s, now)?.let { return it }
        box.right = box.left + s * tools.size
        painter.panel(canvas, sheet, box, s)
        for (i in tools.indices) {
            val tool = tools[i]
            place(i, tools.size)
            val down = tool in held || (tool == Tool.ADD && adding)
            painter.toolKey(canvas, sheet, box, down, s)
            icon.color = if (down) PadPainter.INK else PadPainter.LIGHT
            icon.strokeWidth = s * 0.065f
            drawIcon(canvas, tool, box.centerX(), box.centerY(), s * 0.22f)
        }
        return false
    }

    private fun drawIcon(canvas: Canvas, tool: Tool, x: Float, y: Float, s: Float) {
        when (tool) {
            Tool.ADJUST, Tool.OPTIONS -> {
                for (i in ADJUST_KNOBS.indices) {
                    val ly = y + (i - 1) * s * 0.75f
                    canvas.drawLine(x - s, ly, x + s, ly, icon)
                    canvas.drawCircle(x + ADJUST_KNOBS[i] * s, ly, s * 0.2f, icon)
                }
            }
            Tool.KEYBOARD -> {
                rect.set(x - s * 1.15f, y - s * 0.8f, x + s * 1.15f, y + s * 0.8f)
                canvas.drawRoundRect(rect, s * 0.2f, s * 0.2f, icon)
                solid.color = icon.color
                for (row in 0..1) for (col in 0..3) {
                    canvas.drawCircle(x - s * 0.66f + col * s * 0.44f, y - s * 0.38f + row * s * 0.36f, s * 0.07f, solid)
                }
                canvas.drawLine(x - s * 0.45f, y + s * 0.42f, x + s * 0.45f, y + s * 0.42f, icon)
            }
            Tool.HIDE, Tool.SHOW -> {
                path.reset()
                path.moveTo(x - s, y)
                path.quadTo(x, y - s * 1.1f, x + s, y)
                path.quadTo(x, y + s * 1.1f, x - s, y)
                canvas.drawPath(path, icon)
                canvas.drawCircle(x, y, s * 0.28f, icon)
                if (tool == Tool.HIDE) canvas.drawLine(x - s * 0.8f, y + s * 0.8f, x + s * 0.8f, y - s * 0.8f, icon)
            }
            Tool.ADD -> {
                rect.set(x - s * 0.95f, y - s * 0.95f, x + s * 0.95f, y + s * 0.95f)
                canvas.drawRoundRect(rect, s * 0.3f, s * 0.3f, icon)
                canvas.drawLine(x - s * 0.45f, y, x + s * 0.45f, y, icon)
                canvas.drawLine(x, y - s * 0.45f, x, y + s * 0.45f, icon)
            }
            Tool.REMOVE -> {
                canvas.drawLine(x - s * 0.85f, y - s * 0.55f, x + s * 0.85f, y - s * 0.55f, icon)
                canvas.drawLine(x - s * 0.3f, y - s * 0.9f, x + s * 0.3f, y - s * 0.9f, icon)
                path.reset()
                path.moveTo(x - s * 0.6f, y - s * 0.3f)
                path.lineTo(x - s * 0.45f, y + s * 0.95f)
                path.lineTo(x + s * 0.45f, y + s * 0.95f)
                path.lineTo(x + s * 0.6f, y - s * 0.3f)
                canvas.drawPath(path, icon)
            }
            Tool.SMALLER, Tool.BIGGER -> {
                canvas.drawLine(x - s * 0.7f, y, x + s * 0.7f, y, icon)
                if (tool == Tool.BIGGER) canvas.drawLine(x, y - s * 0.7f, x, y + s * 0.7f, icon)
            }
            Tool.OPACITY -> {
                canvas.drawCircle(x, y, s * 0.8f, icon)
                rect.set(x - s * 0.8f, y - s * 0.8f, x + s * 0.8f, y + s * 0.8f)
                solid.color = icon.color
                canvas.drawArc(rect, 90f, 180f, true, solid)
            }
            Tool.RESET -> {
                rect.set(x - s * 0.75f, y - s * 0.75f, x + s * 0.75f, y + s * 0.75f)
                canvas.drawArc(rect, -60f, 290f, false, icon)
                canvas.drawLine(x + s * 0.38f, y - s * 0.65f, x + s * 0.45f, y - s * 1.05f, icon)
                canvas.drawLine(x + s * 0.38f, y - s * 0.65f, x + s * 0.8f, y - s * 0.55f, icon)
            }
            Tool.DONE -> {
                path.reset()
                path.moveTo(x - s * 0.75f, y + s * 0.05f)
                path.lineTo(x - s * 0.2f, y + s * 0.6f)
                path.lineTo(x + s * 0.8f, y - s * 0.55f)
                canvas.drawPath(path, icon)
            }
            Tool.TOUCH -> {
                // A hand, its finger up and touching, a ring round the fingertip: controls.py's, its y up.
                val u = s * 0.18f
                rect.set(x - 1.1f * u, y - 4.1f * u, x + 1.1f * u, y - 1.9f * u)
                path.reset()
                path.arcTo(rect, 180f, 180f, true)
                for (i in TOUCH_PALM.indices step 2) path.lineTo(x + TOUCH_PALM[i] * u, y - TOUCH_PALM[i + 1] * u)
                path.close()
                canvas.drawPath(path, icon)
                rect.set(x - 2.7f * u, y - 5.7f * u, x + 2.7f * u, y - 0.3f * u)
                canvas.drawArc(rect, 205f, 130f, false, icon)
            }
        }
    }

    companion object {
        val EDITING = listOf(Tool.ADD, Tool.REMOVE, Tool.SMALLER, Tool.BIGGER, Tool.OPACITY, Tool.RESET, Tool.DONE)
        /** Mouse & keys' editor: Options opens the key picked's (KeyPanels.options), Touch the gestures' (KeyPanels.touch). */
        val EDITING_KEYS = listOf(Tool.ADD, Tool.REMOVE, Tool.SMALLER, Tool.BIGGER, Tool.OPACITY, Tool.OPTIONS, Tool.TOUCH,
                                  Tool.RESET, Tool.DONE)
        val HIDDEN = listOf(Tool.SHOW)
        val PAD_IN_HAND = listOf(Tool.KEYBOARD)
        val NONE = emptyList<Tool>()
        /** Of the frame's height. */
        private const val TOOL_SIZE = 0.085f
        private const val TOOLBAR_TOP = 0.025f
        /** Round each tool's touch area, as a part of its side. */
        private const val TOUCH_MARGIN = 0.15f
        /** The three sliders' knobs, from -1 (left) to 1. */
        private val ADJUST_KNOBS = floatArrayOf(-0.4f, 0.45f, -0.05f)
        /** Touch's hand from its finger's right side round to its left, x then y (up), in its units. */
        private val TOUCH_PALM = floatArrayOf(1.1f, 0.1f, 3.0f, -0.3f, 4.2f, -1.3f, 4.2f, -3.7f, 3.0f, -5.5f, -0.5f, -5.5f,
                                              -2.5f, -3.4f, -3.6f, -1.5f, -3.0f, -0.9f, -1.1f, -1.6f)
    }
}
