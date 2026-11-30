package app.pocketfoundry.ui.kit

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText

private const val HINT = 0xFF8A8580.toInt()

fun textField(context: Context, hint: CharSequence? = null, size: Float = 14f, lines: Int = 1) = EditText(context).apply {
    this.hint = hint
    textSize = size
    setTextColor(Factorio.TEXT)
    setHintTextColor(HINT)
    background = null
    pad(horizontal = 8, vertical = 6)
    if (lines > 1) {
        minLines = lines
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    } else {
        isSingleLine = true
        // Some phones type password fields on a secure keyboard that can't paste.
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
}
