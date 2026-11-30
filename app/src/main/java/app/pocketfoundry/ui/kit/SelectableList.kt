package app.pocketfoundry.ui.kit

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

class SelectableList<K>(private val context: Context, private val rowPadding: Int, private val onSelect: (K) -> Unit) {
    val view = stack(context, Frame.DEEP, padding = PADDING, gap = GAP)
    private val rows = LinkedHashMap<K, ButtonDrawable>()

    operator fun contains(key: K) = key in rows

    fun clear() {
        view.removeAllViews()
        rows.clear()
    }

    fun addHeading(text: CharSequence) = view.add(label(context, text, 14f, Factorio.MUTED, 600), start = 4, top = 4)

    fun addNote(text: CharSequence) = view.add(label(context, text, 14f, Factorio.MUTED), start = 6, top = 6)

    fun addBox(content: View) = box(content, ButtonDrawable(context, Tone.GREY))

    fun addRow(key: K, title: CharSequence, end: View, titleLines: Int = 1) {
        val name = label(context, title, 15f, Color.BLACK, 600).capped(titleLines)
        if (titleLines > 1) name.setLineSpacing(0f, TIGHT_LINES)
        val look = ButtonDrawable(context, Tone.GREY)
        rows[key] = look
        box(row(context) {
            add(name, 0, WRAP, weight = 1f)
            add(end, start = 8)
        }, look).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { onSelect(key) }
        }
    }

    private fun box(content: View, look: ButtonDrawable) = view.add(content.apply {
        background = look
        pad(ROW_SIDE, rowPadding)
    })

    // Rebuilding the list loses focus.
    fun select(key: K?) {
        rows.forEach { (row, look) -> look.tone = if (row == key) Tone.ORANGE else Tone.GREY }
    }

    private companion object {
        const val PADDING = 6
        const val GAP = 3
        const val ROW_SIDE = 12
        const val TIGHT_LINES = 0.9f
    }
}

fun LinearLayout.listAndDetails(list: SelectableList<*>, listWidth: Int, details: View, height: Int) =
    add(row(context, Gravity.TOP) {
        add(scrollPane(list.view), listWidth, MATCH)
        add(details, 0, MATCH, weight = 1f, start = 8)
    }, height = height, weight = 1f)
