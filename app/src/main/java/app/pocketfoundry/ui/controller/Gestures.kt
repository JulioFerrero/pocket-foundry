package app.pocketfoundry.ui.controller

import android.view.KeyEvent
import app.pocketfoundry.core.system.ints
import org.json.JSONArray
import org.json.JSONObject

enum class Gesture(val id: String, val title: String, val default: IntArray) {
    LONG_PRESS("longPress", "Long press", intArrayOf(KeyNames.MOUSE_RIGHT)),
    DOUBLE_TAP_HOLD("doubleTapHold", "Double tap and hold", intArrayOf(KeyNames.MOUSE_LEFT)),
    TWO_FINGER_TAP("twoFingerTap", "Two-finger tap", intArrayOf(KeyEvent.KEYCODE_ESCAPE)),
    THREE_FINGER_TAP("threeFingerTap", "Three-finger tap", intArrayOf(KeyNames.MOUSE_MIDDLE)),
}

class GestureSends {
    private val changed = HashMap<Gesture, IntArray>()

    operator fun get(gesture: Gesture): IntArray = changed[gesture] ?: gesture.default

    operator fun set(gesture: Gesture, codes: IntArray) {
        if (codes.contentEquals(gesture.default)) changed.remove(gesture) else changed[gesture] = codes
    }

    fun reset() = changed.clear()

    fun write(): JSONObject? {
        if (changed.isEmpty()) return null
        val json = JSONObject()
        for ((gesture, codes) in changed) json.put(gesture.id, JSONArray(codes.toList()))
        return json
    }

    fun read(json: JSONObject?): () -> Unit {
        val read = Gesture.entries.mapNotNull { g ->
            json?.optJSONArray(g.id)?.let { g to it.ints() }
        }
        return {
            changed.clear()
            for ((gesture, codes) in read) this[gesture] = codes
        }
    }
}

interface GestureOut {
    fun sends(gesture: Gesture): IntArray
    fun press(codes: IntArray)
    fun release(codes: IntArray)
    fun tap(codes: IntArray)
    fun heldButtons(): IntArray
}
