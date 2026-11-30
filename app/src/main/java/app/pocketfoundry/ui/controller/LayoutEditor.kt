package app.pocketfoundry.ui.controller

import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.RectF
import android.os.VibrationEffect
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.GuiSheet
import kotlin.math.hypot


interface Movable {
    fun bounds(out: RectF)

    fun moveTo(spot: PointF?, scale: Float)
}

/** Two fingers wouldn't fit on [counter]. */
class LayoutEditor(private val layout: PadLayout, private val painter: PadPainter, private val toolbar: Toolbar,
                   private val counter: Movable, private val haptic: (VibrationEffect) -> Unit) {
    var panels: KeyPanels? = null
    var active = false
    var adding = false
        private set
    var selected: Control? = null
        private set
    var counterSelected = false
        private set
    private val drags = arrayOfNulls<Control>(ControllerView.POINTER_IDS)
    private val last = Array(ControllerView.POINTER_IDS) { PointF() }
    private var pinchStartDistance = 0f
    private var pinchStartScale = 1f
    private val bounds = RectF()
    private var counterFinger = NO_FINGER
    private var counterPinch = NO_FINGER
    private val grab = PointF()
    private val counterBox = RectF()

    fun down(id: Int, x: Float, y: Float) {
        if (adding) {
            val addable = addable()
            val s = toolbar.size
            val i = rowRects(addable).indexOfFirst { it.inset(-s * 0.06f, -s * 0.1f); it.contains(x, y) }
            if (i >= 0) return add(addable[i])
        }
        if (layout.keysMode && setsDown(x, y)) return
        last[id].set(x, y)
        if (counterFinger != NO_FINGER && counterPinch == NO_FINGER) {
            counterPinch = id
            pinchStartDistance = hypot(x - last[counterFinger].x, y - last[counterFinger].y)
            pinchStartScale = layout.counterScale
            return
        }
        // The counter is drawn over the controls.
        counter.bounds(counterBox)
        if (counterFinger == NO_FINGER && counterBox.contains(x, y)) {
            counterFinger = id
            grab.set(x - counterBox.left, y - counterBox.top)
            if (!counterSelected) haptic(ControllerView.TICK)
            select(null, counter = true)
            return
        }
        val control = layout.drawerKeyAt(x, y) ?: layout.controlAt(x, y)
        if (control == null) {
            select(null)
            layout.closeDrawer()
            return
        }
        if (control.kind is Kind.Drawer) {
            if (selected === control && layout.openDrawer === control) layout.closeDrawer() else layout.showDrawer(control)
        }
        val other = drags.indexOfFirst { it === control }
        drags[id] = control
        if (other >= 0) {
            pinchStartDistance = hypot(x - last[other].x, y - last[other].y)
            pinchStartScale = control.scale
        } else if (selected !== control) {
            select(control)
            haptic(ControllerView.TICK)
        }
    }

    private fun select(control: Control?, counter: Boolean = false) {
        selected = control
        counterSelected = counter
    }

    fun move(id: Int, x: Float, y: Float): Boolean {
        if (id == counterFinger || id == counterPinch) {
            last[id].set(x, y)
            if (counterPinch != NO_FINGER) {
                val span = hypot(last[counterFinger].x - last[counterPinch].x, last[counterFinger].y - last[counterPinch].y)
                if (pinchStartDistance > 0f) layout.counterScale = editorScale(pinchStartScale * span / pinchStartDistance)
            } else {
                val left = (x - grab.x).coerceIn(0f, maxOf(0f, layout.width - counterBox.width()))
                val top = (y - grab.y).coerceIn(0f, maxOf(0f, layout.height - counterBox.height()))
                layout.counter = PointF(left / layout.width, top / layout.height)
            }
            placeCounter()
            return true
        }
        val control = drags[id] ?: return false
        if (control.inDrawer) {
            if (layout.drawerPanel.contains(x, y)) return false
            control.drawer = null
            layout.refreshShown()
            layout.moveCentre(control, x, y)
            last[id].set(x, y)
            return true
        }
        val a = drags.indexOfFirst { it === control }
        val b = drags.indexOfLast { it === control }
        if (a != b) {
            last[id].set(x, y)
            val span = hypot(last[a].x - last[b].x, last[a].y - last[b].y)
            if (pinchStartDistance > 0f) control.scaleTo(pinchStartScale * span / pinchStartDistance)
        } else {
            layout.moveCentre(control, layout.cx(control) + x - last[id].x, layout.cy(control) + y - last[id].y)
            last[id].set(x, y)
        }
        return true
    }

    fun up(id: Int) {
        val dropped = drags[id]
        drags[id] = null
        if (dropped != null) intoDrawer(dropped)
        if (id != counterFinger && id != counterPinch) return
        // The pinch changed the counter's size under the finger left.
        counterFinger = if (id == counterFinger) counterPinch else counterFinger
        counterPinch = NO_FINGER
        if (counterFinger == NO_FINGER) return
        counter.bounds(counterBox)
        grab.set(last[counterFinger].x - counterBox.left, last[counterFinger].y - counterBox.top)
    }

    private fun intoDrawer(c: Control) {
        if (layout.openDrawer == null || c.inDrawer || c.kind !is Kind.Key && c.kind !is Kind.ToolKey) return
        if (drags.any { it === c } || !layout.drawerPanel.contains(layout.cx(c), layout.cy(c))) return
        c.drawer = layout.openDrawer?.id
        layout.refreshShown()
    }

    fun releaseAll() {
        drags.fill(null)
        counterFinger = NO_FINGER
        counterPinch = NO_FINGER
    }

    private fun placeCounter() = counter.moveTo(layout.counter, layout.counterScale)

    private fun resize(by: Float) {
        selected?.let { it.scaleTo(it.scale + by) }
        if (!counterSelected) return
        layout.counterScale = editorScale(layout.counterScale + by)
        placeCounter()
    }

    fun use(tool: Tool) {
        when (tool) {
            Tool.ADD -> adding = !adding
            Tool.REMOVE -> selected?.takeUnless(Keys::kept)?.let { remove(it) }
            Tool.SMALLER -> resize(-SCALE_STEP)
            Tool.BIGGER -> resize(SCALE_STEP)
            Tool.OPACITY -> layout.nextOpacity()
            Tool.OPTIONS -> selected?.takeIf { it.kind is Kind.Key }?.let { panels?.options(it) }
            Tool.TOUCH -> panels?.touch()
            Tool.RESET -> {
                layout.closeDrawer()
                layout.reset()
                placeCounter()
                select(null)
                adding = false
            }
            Tool.DONE -> {
                active = false
                adding = false
                layout.closeDrawer()
                select(null)
                releaseAll()
                layout.save()
            }
            else -> {}
        }
    }

    private fun remove(c: Control) {
        for (i in drags.indices) {
            if (drags[i] === c) drags[i] = null
        }
        select(null)
        layout.remove(c)
    }

    private fun add(c: Control) {
        adding = false
        when {
            c.id == NEW_KEY -> return panels?.pickKey("New key") { codes -> placeOwn(layout.addOwn(codes)) } ?: Unit
            c.id.startsWith(SHOWS) -> return placeOwn(layout.addOwn(IntArray(0), SET_KEY_UNITS, c.shows))
        }
        c.resetPlacement()
        c.shown = true
        c.drawer = layout.openDrawer?.id?.takeIf { c.kind is Kind.Key || c.kind is Kind.ToolKey }
        layout.refreshShown()
        select(c)
        adding = false
        haptic(ControllerView.CLICK)
    }

    private fun placeOwn(c: Control) {
        c.drawer = layout.openDrawer?.id
        layout.refreshShown()
        select(c)
        haptic(ControllerView.CLICK)
    }

    private fun addable(): List<Control> {
        val missing = layout.allControls.filter { !it.shown }
        if (!layout.keysMode) return missing
        return listOf(newKey) + missing + layout.setKeys.filter { it != layout.set }.map { set ->
            setKeys.getOrPut(set) {
                Control(SHOWS + set, Kind.Key, 0f, 0f, Keys.KEY, glyph = null, name = "", defaultShows = set,
                        defaultUnits = SET_KEY_UNITS)
            }
        }
    }

    // The sprites follow a key's press by its object.
    private val newKey = Control(NEW_KEY, Kind.ToolKey(Tool.ADD), 0f, 0f, Keys.KEY, glyph = null, label = "",
                                 name = "New key", keyIcon = KeyIcon.PLUS)
    private val setKeys = HashMap<String, Control>()

    private fun capUnits(c: Control) =
        if (c.kind is Kind.Key || c.kind is Kind.ToolKey || c.kind is Kind.Drawer) c.units.coerceIn(1f, 2f) else 1f

    private fun note(c: Control) = c.name.takeIf { layout.captioned(c) }.orEmpty()

    private fun itemWidth(c: Control, h: Float): Float {
        if (!layout.keysMode) return maxOf(h * 1.1f, painter.textWidth(c.name, h * KEY_TEXT) + h * 0.7f)
        val note = note(c)
        return 2 * OFFER_CAP * h * capUnits(c) + if (note.isEmpty()) 0f else h * NOTE_GAP + painter.noteWidth(note, h * NOTE_TEXT)
    }

    private fun rowRects(controls: List<Control>): List<RectF> {
        val h = toolbar.size
        val widths = controls.map { itemWidth(it, h) }
        val gap = h * if (layout.keysMode) 0.26f else 0.12f
        val rows = ArrayList<MutableList<Int>>()
        var used = 0f
        widths.forEachIndexed { i, w ->
            if (rows.isEmpty() || used + gap + w > layout.width * 0.9f) { rows += mutableListOf(i); used = w }
            else { rows.last() += i; used += gap + w }
        }
        val rects = List(controls.size) { RectF() }
        val under = toolbar.top < layout.height / 2f
        rows.forEachIndexed { row, keys ->
            var left = layout.width / 2f - (keys.sumOf { widths[it].toDouble() }.toFloat() + gap * (keys.size - 1)) / 2f
            val top = if (under) toolbar.top + h * (1.35f + row * 1.2f) else toolbar.top - h * (1.35f + (rows.size - 1 - row) * 1.2f)
            for (i in keys) { rects[i].set(left, top, left + widths[i], top + h); left += widths[i] + gap }
        }
        return rects
    }

    fun drawAddList(canvas: Canvas, sheet: GuiSheet?, now: Long) {
        val controls = addable()
        val rects = rowRects(controls)
        if (rects.isEmpty()) return
        val s = toolbar.size
        bounds.set(rects.minOf { it.left }, rects.first().top, rects.maxOf { it.right }, rects.last().bottom)
        if (layout.keysMode) {
            bounds.inset(-s * 0.3f, -s * 0.18f)
            painter.glass.draw(canvas, bounds)
            val r = OFFER_CAP * s
            rects.forEachIndexed { i, box ->
                val c = controls[i]
                val units = capUnits(c)
                painter.offer(canvas, c, box.left + r * units, box.centerY(), r, units, now)
                val note = note(c)
                if (note.isNotEmpty()) painter.note(canvas, note, box.left + 2 * r * units + s * NOTE_GAP, box.centerY(), s * NOTE_TEXT)
            }
            return
        }
        painter.panel(canvas, sheet, bounds, s)
        val ink = if (sheet != null) PadPainter.LIGHT else PadPainter.GLYPH
        rects.forEachIndexed { i, box ->
            painter.toolKey(canvas, sheet, box, false, s)
            painter.letter(canvas, controls[i].name, box.centerX(), box.centerY(), s * KEY_TEXT, ink)
        }
    }

    fun drawSets(canvas: Canvas) {
        if (!layout.keysMode) return
        val sets = layout.setKeys
        placeChips(sets)
        val s = chipHeight()
        bounds.set(chips.first().left, chips.first().top, chips[sets.size].right, chips.first().bottom)
        bounds.inset(-s * 0.14f, -s * 0.14f)
        painter.glass.draw(canvas, bounds, s * 0.3f)
        for (i in 0..sets.size) {
            val on = i < sets.size && layout.set == sets[i]
            painter.chip(canvas, chips[i], on, s)
            painter.letter(canvas, if (i < sets.size) layout.title(sets[i]) else NEW_SET, chips[i].centerX(), chips[i].centerY(),
                           s * 0.42f, if (on) PadPainter.INK_ON_LIGHT else PadPainter.INK_ON_DARK)
        }
    }

    private fun setsDown(x: Float, y: Float): Boolean {
        val sets = layout.setKeys
        placeChips(sets)
        val i = (0..sets.size).firstOrNull { chips[it].contains(x, y) } ?: return false
        select(null)
        haptic(ControllerView.TICK)
        when {
            i == sets.size -> panels?.set(layout.newSet())
            sets[i] == layout.set && layout.isOwnSet(sets[i]) -> panels?.set(sets[i])
            else -> layout.switchTo(sets[i])
        }
        return true
    }

    private fun placeChips(sets: List<String>) {
        val s = chipHeight()
        var left = layout.frame * 0.03f
        val top = layout.frame * 0.2f
        while (chips.size <= sets.size) chips += RectF()
        for (i in 0..sets.size) {
            val title = if (i < sets.size) layout.title(sets[i]) else NEW_SET
            val w = painter.textWidth(title, s * 0.42f) + s * 0.9f
            chips[i].set(left, top, left + w, top + s)
            left += w + s * 0.12f
        }
    }

    private fun chipHeight() = toolbar.size * 0.8f

    private val chips = ArrayList<RectF>()

    private companion object {
        const val SCALE_STEP = 0.1f
        const val KEY_TEXT = 0.42f
        const val NOTE_TEXT = 0.34f
        const val NOTE_GAP = 0.1f
        const val OFFER_CAP = 0.46f
        const val NEW_KEY = "new"
        const val SHOWS = "shows:"
        const val NEW_SET = "+"
        const val SET_KEY_UNITS = 2f
        const val NO_FINGER = -1
    }
}
