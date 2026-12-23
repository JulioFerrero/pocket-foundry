package app.pocketfoundry.ui.kit

import android.app.Activity
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout

class DialogHost(private val activity: Activity, private val onClosed: () -> Unit) {
    class Handle internal constructor()

    private class Shown(val handle: Handle, val scrim: View, var focusBefore: View?, val onDismiss: () -> Unit)

    private val shown = ArrayList<Shown>()

    val isOpen get() = shown.isNotEmpty()

    fun show(title: CharSequence, widthDp: Int, back: CharSequence, vararg actions: View, titleEnd: View? = null,
             titleLongPress: (() -> Unit)? = null, onBack: () -> Unit = {}, onDismiss: () -> Unit = {},
             gravity: Int = Gravity.CENTER, build: LinearLayout.() -> Unit): Handle {
        Dropdown.dismissOpen()
        val heading = heading(activity, title)
        titleLongPress?.let { action -> heading.setOnLongClickListener { action(); true } }
        val top = if (titleEnd == null) heading else row(activity) {
            add(heading)
            spacer()
            add(titleEnd)
        }
        val panel = panel(activity, top) {
            build()
            add(buttonBar(activity, back, { close(); onBack() }, *actions))
        }
        val scrim = FrameLayout(activity).apply {
            setBackgroundColor(0x99000000.toInt())
            setOnClickListener { close() }
            isFocusable = false
            add(panel.apply { isClickable = true; isFocusable = false }, minOf(widthDp, activity.screenWidthDp - 2 * SIDE_MARGIN), WRAP, gravity,
                start = SCREEN_MARGIN, top = SCREEN_MARGIN, end = SCREEN_MARGIN, bottom = SCREEN_MARGIN)
        }
        // Full screen, Android makes no room for the keyboard. Android 10 doesn't tell full-screen windows where the
        // keyboard is.
        scrim.setOnApplyWindowInsetsListener { _, insets ->
            val keyboard = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.ime()).bottom else 0
            val field = activity.currentFocus.takeIf { keyboard > 0 && it is EditText }
            val bottom = field?.let { IntArray(2).also(it::getLocationInWindow)[1] - panel.translationY + it.height + activity.dpi(8) }
            panel.translationY = if (bottom == null) 0f else minOf(0f, scrim.height - keyboard - bottom)
            insets
        }
        val under = shown.lastOrNull()
        if (under != null) decor().removeView(under.scrim)
        else content().descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val handle = Handle()
        shown += Shown(handle, scrim, if (under == null) activity.currentFocus else null, onDismiss)
        decor().add(scrim)
        scrim.requestFocus()
        return handle
    }

    fun close() {
        shown.removeLastOrNull()?.let(::dismissTop)
        onClosed()
    }

    fun close(handle: Handle) {
        val index = shown.indexOfFirst { it.handle === handle }
        if (index < 0) return
        val wasTop = index == shown.lastIndex
        val entry = shown.removeAt(index)
        if (index == 0 && shown.isNotEmpty()) {
            shown[0].focusBefore = entry.focusBefore
        }
        if (wasTop) dismissTop(entry) else entry.onDismiss()
        onClosed()
    }

    private fun dismissTop(top: Shown) {
        // The keyboard would go on to what's under the dialog, and the game's screen takes typing too.
        top.scrim.findFocus()?.takeIf { it is EditText }?.let {
            activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0)
        }
        decor().removeView(top.scrim)
        val under = shown.lastOrNull()
        if (under != null) {
            decor().add(under.scrim)
            under.scrim.requestFocus()
        } else {
            content().descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            top.focusBefore?.takeIf { it.isShown }?.requestFocus()
        }
        top.onDismiss()
    }

    private fun decor() = activity.window.decorView as FrameLayout

    private fun content() = activity.findViewById<ViewGroup>(android.R.id.content)

    private companion object {
        const val SCREEN_MARGIN = 8
        const val SIDE_MARGIN = 16
    }
}
