package app.pocketfoundry.ui.controller

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.widget.doAfterTextChanged
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.ui.kit.DialogHost
import app.pocketfoundry.ui.kit.Dropdown
import app.pocketfoundry.ui.kit.FButton
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Frame
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.dp
import app.pocketfoundry.ui.kit.dpi
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.stack
import app.pocketfoundry.ui.kit.textField
import kotlin.math.floor
import kotlin.math.roundToInt

class KeyPanels(private val activity: Activity, private val padLayout: PadLayout, private val painter: PadPainter,
                private val onChange: () -> Unit) {
    private val host = DialogHost(activity, onChange)
    // The sprites follow a key's press by its object.
    private val pickerKeys = HashMap<Int, Control>()

    val open get() = host.isOpen

    fun close() {
        if (host.isOpen) host.close()
    }

    fun pickKey(title: String, offerNothing: Boolean = false, onPicked: (IntArray) -> Unit) {
        close()
        val held = LinkedHashSet<Int>()
        val sofar = label(activity, "", 15f, Factorio.MUTED)
        val use = button(activity, "Use", Tone.GREEN) {
            if (held.isEmpty()) return@button
            host.close()
            onPicked(held.sortedBy { KeyNames.MODIFIERS.indexOf(it) }.toIntArray())
        }
        val none = button(activity, "Nothing") {
            host.close()
            onPicked(IntArray(0))
        }
        fun update() {
            sofar.text = if (held.isEmpty()) "" else KeyNames.label(held.toIntArray()) + "+…"
            use.isEnabled = held.isNotEmpty()
        }
        update()
        val keyboard = Keyboard(held) { code ->
            if (code in KeyNames.MODIFIERS) {
                if (!held.remove(code)) held += code
                update()
            } else {
                host.close()
                onPicked(KeyNames.withModifiers(held, code))
            }
        }
        val actions = if (offerNothing) arrayOf(none, use) else arrayOf(use)
        host.show(title, PICKER_DP, "Cancel", *actions, titleEnd = sofar) {
            add(stack(activity, Frame.DEEP, padding = 8) { add(keyboard) }, weight = 1f)
        }
    }

    fun touch() {
        close()
        val settings = Settings(activity)
        val rows = Gesture.entries.map { gesture ->
            val codes = padLayout.gestures[gesture]
            setting(gesture.title, dropdownLike(if (codes.isEmpty()) "Nothing" else KeyNames.label(codes)) {
                pickKey(gesture.title, offerNothing = true) { picked ->
                    padLayout.gestures[gesture] = picked
                    touch()
                }
            })
        }
        val wait = longPressDropdown(activity, settings)
        val reset = button(activity, "Reset") {
            padLayout.gestures.reset()
            touch()
        }
        host.show("Touch", OPTIONS_DP, "Close", reset) {
            add(stack(activity, Frame.DEEP, padding = 10, gap = 6) {
                rows.forEach(::add)
                add(setting("Long press after", wait))
            })
        }
    }

    private class Placed(val control: Control, val left: Float, val row: Int, val units: Float) {
        val code get() = control.codes[0]
    }

    private inner class Keyboard(private val held: Set<Int>, private val onKey: (Int) -> Unit) : View(activity) {
        private var unit = activity.dp(KEY_UNIT_DP)
        private val cells = KeyNames.KEYBOARD.flatMapIndexed { row, codes ->
            var x = 0f
            codes.mapNotNull { (code, units) ->
                val left = x
                x += units
                if (code == 0) null
                else Placed(pickerKeys.getOrPut(code) { Keys.own("pick-$code", intArrayOf(code), units) }, left, row, units)
            }
        }
        private val wide = KeyNames.KEYBOARD.maxOf { row -> row.sumOf { it.second.toDouble() } }.toFloat()
        private var down: Placed? = null

        // A phone about 800 dp wide or 360 dp tall has no room for the whole keyboard at its size.
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            unit = minOf(activity.dp(KEY_UNIT_DP), room(widthSpec) / wide, room(heightSpec) / KeyNames.KEYBOARD.size)
            setMeasuredDimension((wide * unit).roundToInt(), (KeyNames.KEYBOARD.size * unit).roundToInt())
        }

        private fun room(spec: Int) =
            if (MeasureSpec.getMode(spec) == MeasureSpec.UNSPECIFIED) Float.MAX_VALUE else MeasureSpec.getSize(spec).toFloat()

        override fun onDraw(canvas: Canvas) {
            val now = SystemClock.uptimeMillis()
            var moving = false
            for (k in cells) {
                val x = (k.left + k.units / 2) * unit
                val y = (k.row + 0.5f) * unit
                val drawn = painter.preview(canvas, k.control, x, y, unit / 2, now, k.units, held = k.code in held || k === down)
                if (drawn == Drawn.MOVING) moving = true
            }
            if (moving) postInvalidateOnAnimation()
            // A width not on screen isn't loaded yet.
            else if (cells.any { !painter.sprites.hasCap(it.control.light, it.units) }) postInvalidateDelayed(LOADING_MS)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val row = floor(event.y / unit).toInt()
            val under = cells.firstOrNull { it.row == row && event.x >= it.left * unit && event.x < (it.left + it.units) * unit }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> down = under
                MotionEvent.ACTION_MOVE -> if (under !== down) down = null
                MotionEvent.ACTION_UP -> {
                    val hit = down
                    down = null
                    if (hit != null && hit === under) onKey(hit.code)
                }
                MotionEvent.ACTION_CANCEL -> down = null
            }
            invalidate()
            return true
        }
    }

    fun options(c: Control) {
        close()
        val preview = KeyPreview(c)
        fun changed() {
            preview.requestLayout()
            preview.invalidate()
            onChange()
        }
        val sends = dropdownLike(if (c.codes.isEmpty()) "Only its set" else KeyNames.label(c.codes)) {
            pickKey("Change ${padLayout.label(c)}") { codes ->
                c.codes = codes
                options(c)
            }
        }
        val width = Dropdown(activity, Keys.WIDTHS.map { "${Keys.widthName(it)}u" }) {
            c.units = Keys.WIDTHS[it]
            changed()
        }.apply { selected = Keys.WIDTHS.indexOfFirst { it == c.units }.coerceAtLeast(0) }
        val sets = padLayout.setKeys
        val shows = Dropdown(activity, listOf("No set") + sets.map(padLayout::title)) {
            c.shows = if (it == 0) null else sets[it - 1]
            changed()
        }.apply { selected = c.shows?.let { sets.indexOf(it) + 1 } ?: 0 }
        val press = Dropdown(activity, PRESSES.map(::pressName)) {
            c.latch = PRESSES[it] == STAYS_HELD
            c.longPressMs = PRESSES[it].coerceAtLeast(0)
            changed()
        }.apply {
            selected = when {
                c.latch -> PRESSES.indexOf(STAYS_HELD)
                else -> PRESSES.indexOf(c.longPressMs).coerceAtLeast(0)
            }
        }
        val remove = button(activity, "Remove") {
            padLayout.remove(c)
            host.close()
        }
        host.show(padLayout.label(c).ifEmpty { c.name }, OPTIONS_DP, "Close", remove, titleEnd = preview) {
            add(stack(activity, Frame.DEEP, padding = 10, gap = 6) {
                add(setting("Sends", sends))
                add(setting("Width", width))
                add(setting("Press", press))
                add(setting("Brings the keys of", shows))
            })
        }
    }

    fun set(key: String) {
        close()
        val name = textField(activity, size = 17f).apply {
            setText(padLayout.title(key))
            setSelectAllOnFocus(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, _, _ -> host.close(); true }
            doAfterTextChanged { text -> padLayout.rename(key, text?.toString().orEmpty()) }
        }
        val delete = button(activity, "Delete set", Tone.RED) {
            padLayout.removeSet(key)
            host.close()
        }
        // A floating keyboard (the vivo's, sideways) sits over the middle and the right.
        host.show("Set", SET_DP, "Close", delete, gravity = Gravity.TOP or Gravity.START) {
            add(label(activity, "Name", 15f, Factorio.MUTED), bottom = 4)
            add(stack(activity, Frame.SHALLOW, padding = 4) { add(name) })
        }
        name.requestFocus()
        name.post { activity.getSystemService(InputMethodManager::class.java)?.showSoftInput(name, 0) }
    }

    private fun dropdownLike(text: String, onClick: () -> Unit) = FButton(activity, text, size = 15f).apply {
        caret = true
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(activity.dpi(14), 0, activity.dpi(30), 0)
        setOnClickListener { onClick() }
    }

    private fun setting(title: String, control: View) = row(activity) {
        add(label(activity, title, 15f), width = 0, weight = 1f)
        add(control, CONTROL_DP, CONTROL_HEIGHT_DP)
    }

    private inner class KeyPreview(private val c: Control) : View(activity) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val h = activity.dpi(PREVIEW_DP)
            setMeasuredDimension((h * c.units).toInt() + activity.dpi(6), h)
        }

        override fun onDraw(canvas: Canvas) {
            val r = height * 0.47f
            val drawn = painter.preview(canvas, c, width / 2f, height / 2f, r, SystemClock.uptimeMillis())
            if (drawn == Drawn.MOVING) postInvalidateOnAnimation()
        }
    }

    private companion object {
        const val STAYS_HELD = -1
        val PRESSES = listOf(0, STAYS_HELD) + Keys.LONG_PRESSES.toList()

        fun pressName(press: Int) = when (press) {
            0 -> "While touched"
            STAYS_HELD -> "Stays held"
            else -> "Long press, ${seconds(press)}"
        }

        fun seconds(ms: Int) = if (ms % 1000 == 0) "${ms / 1000} s" else "${ms / 1000f} s"

        // Its caps carry their own gaps.
        const val KEY_UNIT_DP = 40f
        const val LOADING_MS = 100L
        const val PICKER_DP = 820
        const val OPTIONS_DP = 520
        const val SET_DP = 380
        const val CONTROL_DP = 190
        const val CONTROL_HEIGHT_DP = 34
        const val PREVIEW_DP = 52
    }
}

fun longPressDropdown(context: Context, settings: Settings) =
    Dropdown(context, Settings.LONG_PRESSES.map(::longPressName)) { settings.longPress = Settings.LONG_PRESSES[it] }
        .apply { selected = Settings.LONG_PRESSES.indexOf(settings.longPress).coerceAtLeast(0) }

private fun longPressName(ms: Int) = when {
    ms == 0 -> "Off"
    ms % 1000 == 0 -> "${ms / 1000} s"
    else -> "$ms ms"
}
