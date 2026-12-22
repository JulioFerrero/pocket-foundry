package app.pocketfoundry.core.controller

import android.content.Context
import app.pocketfoundry.core.system.jsonOrNull
import org.json.JSONObject

object SavedLayout {
    const val PREFS = "controller"
    const val PAD_LAYOUT = "layout-edges"
    const val KEYS_LAYOUT = "layout-keys"
    const val SNAPSHOT_PAD = "snapshot-pad"
    const val SNAPSHOT_KEYS = "snapshot-keys"
    const val KEYS_SEE_THROUGH = "keys-see-through"
    const val PAD_PLACES_KEPT = "pad-places-kept"
    const val KEYS_PLACES_KEPT = "keys-places-kept"

    object Snapshot {
        const val SCREEN = "screen"
        const val FRAME = "frame"
        const val OPACITY = "opacity"
        const val HIDDEN = "hidden"
        const val SETS = "sets"
        const val TITLE = "title"
        const val GESTURES = "gestures"
        const val CONTROLS = "controls"
        const val REMOVED = "removed"
    }

    object SnapshotControl {
        const val ID = "id"
        const val NAME = "name"
        const val X = "x"
        const val Y = "y"
        const val SIZE = "size"
        const val UNITS = "units"
        const val PX = "px"
        const val DRAWER = "drawer"
        const val SENDS = "sends"
        const val SHOWS = "shows"
        const val LATCH = "latch"
        const val LONG_PRESS_MS = "longPressMs"
    }

    fun snapshot(context: Context, input: Input): JSONObject? {
        val key = when (input) {
            Input.PAD -> SNAPSHOT_PAD
            Input.KEYS -> SNAPSHOT_KEYS
            Input.KEYBOARD -> return null
        }
        return jsonOrNull(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null))
    }
}
