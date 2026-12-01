package app.pocketfoundry.ui.controller

import android.graphics.Canvas
import android.graphics.RectF
import app.pocketfoundry.ui.kit.GuiSheet
import kotlin.math.roundToInt

enum class Tool(val icon: KeyIcon) {
    ADJUST(KeyIcon.EDIT), KEYBOARD(KeyIcon.KEYBOARD), HIDE(KeyIcon.HIDE), SHOW(KeyIcon.SHOW), ADD(KeyIcon.ADD),
    REMOVE(KeyIcon.REMOVE), SMALLER(KeyIcon.MINUS), BIGGER(KeyIcon.PLUS), OPACITY(KeyIcon.OPACITY), OPTIONS(KeyIcon.EDIT),
    TOUCH(KeyIcon.TOUCH), RESET(KeyIcon.RESET), DONE(KeyIcon.DONE),
}

class Toolbar(private val layout: PadLayout, private val painter: PadPainter, private val editing: () -> Boolean) {
    private val held = arrayOfNulls<Tool>(ControllerView.POINTER_IDS)
    private val down = BooleanArray(Tool.entries.size)
    private val box = RectF()

    val size get() = layout.frame * TOOL_SIZE
    val top get() = if (layout.keysMode || editing()) layout.height - size - layout.frame * TOOLBAR_TOP
                    else layout.frame * TOOLBAR_TOP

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

    fun draw(canvas: Canvas, sheet: GuiSheet?, tools: List<Tool>, adding: Boolean, now: Long): Drawn {
        for (i in tools.indices) down[i] = isDown(tools[i], adding)
        val drawn = drawKeys(canvas, sheet, tools, now)
        val opacity = tools.indexOf(Tool.OPACITY)
        if (opacity >= 0 && !adding) {
            place(opacity, tools.size)
            val s = size
            val y = if (top > layout.height / 2f) box.top - s * 0.28f else box.bottom + s * 0.28f
            painter.shadowedLetter(canvas, "${(layout.opacity * 100).roundToInt()}%", box.centerX(), y, s * 0.3f)
        }
        return drawn
    }

    private fun isDown(tool: Tool, adding: Boolean) = tool in held || tool == Tool.ADD && adding

    private fun drawKeys(canvas: Canvas, sheet: GuiSheet?, tools: List<Tool>, now: Long): Drawn {
        val s = size
        place(0, tools.size)
        val drawn = painter.sprites.drawToolbar(canvas, tools, down, box.left, box.top, s, now)
        if (drawn != Drawn.NONE) return drawn
        box.right = box.left + s * tools.size
        painter.panel(canvas, sheet, box, s)
        for (i in tools.indices) {
            place(i, tools.size)
            painter.toolKey(canvas, sheet, box, down[i], s)
            painter.keyIcon(canvas, tools[i].icon, box.centerX(), box.centerY(), s * ICON, if (down[i]) PadPainter.INK else PadPainter.LIGHT)
        }
        return Drawn.STILL
    }

    companion object {
        val EDITING = listOf(Tool.ADD, Tool.REMOVE, Tool.SMALLER, Tool.BIGGER, Tool.OPACITY, Tool.RESET, Tool.DONE)
        val EDITING_KEYS = listOf(Tool.ADD, Tool.REMOVE, Tool.SMALLER, Tool.BIGGER, Tool.OPACITY, Tool.OPTIONS, Tool.TOUCH,
                                  Tool.RESET, Tool.DONE)
        val HIDDEN = listOf(Tool.SHOW)
        val PAD_IN_HAND = listOf(Tool.KEYBOARD)
        val NONE = emptyList<Tool>()
        private const val TOOL_SIZE = 0.085f
        private const val TOOLBAR_TOP = 0.025f
        private const val TOUCH_MARGIN = 0.15f
        private const val ICON = 0.63f
    }
}
