package app.pocketfoundry.core.controller

import android.content.Context
import org.json.JSONObject

object SavedLayout {
    const val PREFS = "controller"
    const val PAD = "layout-edges"
    const val KEYS = "layout-keys"
    const val SNAPSHOT_PAD = "snapshot-pad"
    const val SNAPSHOT_KEYS = "snapshot-keys"

    fun snapshot(context: Context, input: Input): JSONObject? {
        val key = when (input) {
            Input.PAD -> SNAPSHOT_PAD
            Input.KEYS -> SNAPSHOT_KEYS
            Input.KEYBOARD -> return null
        }
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null) ?: return null
        return runCatching { JSONObject(saved) }.getOrNull()
    }
}
