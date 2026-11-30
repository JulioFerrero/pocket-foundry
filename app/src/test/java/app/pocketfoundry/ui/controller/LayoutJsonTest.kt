package app.pocketfoundry.ui.controller

import android.view.KeyEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutJsonTest {
    @Test fun `the sets, their names and the gestures come back as saved, an unchanged set saving nothing`() {
        val game = Keys.controls(KeySets.GAME).toMutableList()
        game.first { it.id == "q" }.x = 0.3f
        val mine = (Keys.controls("set-1") + Keys.own("k1", intArrayOf(KeyEvent.KEYCODE_G))).toMutableList()
        val sets = linkedMapOf(KeySets.GAME to game, KeySets.MAP to Keys.controls(KeySets.MAP).toMutableList(), "set-1" to mine)
        val gestures = GestureSends().apply { this[Gesture.TWO_FINGER_TAP] = intArrayOf(KeyEvent.KEYCODE_Q) }
        val json = JSONObject(LayoutJson.writeSets(sets, mapOf("set-1" to "Trains"), gestures).toString())
        assertEquals(setOf(KeySets.GAME, "set-1"), json.getJSONObject("sets").keys().asSequence().toSet())
        assertEquals(mapOf("set-1" to "Trains"), LayoutJson.readOwnTitles(json))

        val back = mapOf(KeySets.GAME to Keys.controls(KeySets.GAME).toMutableList(),
                         "set-1" to Keys.controls("set-1").toMutableList())
        val gesturesBack = GestureSends()
        LayoutJson.readSets(json, back, gesturesBack)()
        assertEquals(0.3f, back.getValue(KeySets.GAME).first { it.id == "q" }.x, 0.0001f)
        assertTrue(back.getValue("set-1").any { it.id == "k1" && it.own })
        assertTrue(gesturesBack[Gesture.TWO_FINGER_TAP].contentEquals(intArrayOf(KeyEvent.KEYCODE_Q)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a player's set not named as one is refused`() {
        LayoutJson.readOwnTitles(JSONObject("""{"own sets":[{"key":"game","title":"Mine"}]}"""))
    }

    @Test fun `a layout saved without sets of its own has none`() {
        assertEquals(emptyMap<String, String>(), LayoutJson.readOwnTitles(JSONObject("{}")))
    }

    @Test fun `a snapshot of the sets has each set's title and what every gesture sends`() {
        val sets = mapOf(KeySets.GAME to Keys.controls(KeySets.GAME), "set-1" to Keys.controls("set-1"))
        val titles = mapOf(KeySets.GAME to "In game", "set-1" to "Trains")
        val json = LayoutJson.snapshotSets(sets, titles::getValue, GestureSends()) { intArrayOf(0, 0, 0, 0) }
        assertEquals("Trains", json.getJSONObject("sets").getJSONObject("set-1").getString("title"))
        assertEquals("Esc", json.getJSONObject("gestures").getString(Gesture.TWO_FINGER_TAP.id))
        assertEquals("Left click", json.getJSONObject("gestures").getString(Gesture.DOUBLE_TAP_HOLD.id))
    }
}
