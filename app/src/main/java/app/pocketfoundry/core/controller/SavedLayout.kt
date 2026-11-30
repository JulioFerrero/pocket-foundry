package app.pocketfoundry.core.controller

import android.content.Context
import org.json.JSONObject

/**
 * Where the player's controls layouts are kept (PadLayout): what they changed from the defaults (LayoutJson), and every
 * control as last shown, for a game's shared result (GameResults).
 */
object SavedLayout {
    const val PREFS = "controller"
    /** The pad's, and Mouse & keys': its sets, each with its own changes. */
    const val PAD = "layout-edges"
    const val KEYS = "layout-keys"
    /** Every control where it is, on the screen it was last shown on (PadLayout.writeSnapshot). */
    const val SNAPSHOT_PAD = "snapshot-pad"
    const val SNAPSHOT_KEYS = "snapshot-keys"

    /** [input]'s controls as last shown; none before they first were, or for a real keyboard's, which shows none. */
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
