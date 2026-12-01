package app.pocketfoundry.ui.controller

import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutJsonTest {
    @Test fun `the pad's layout as 0_9 saved it loads and saves back the same`() {
        val (controls, look) = loadPad(PAD)
        assertEquals(tree(PAD), tree(LayoutJson.putLook(LayoutJson.writePad(controls), look)))
        assertEquals(0.55f, look.opacity)
        assertTrue(look.hidden)
        assertEquals(Spot(0.7f, 0.02f), look.counter)
        assertEquals(1.2f, look.counterScale)
        val ls = controls.first { it.id == "LS" }
        assertEquals(0.12f, ls.x)
        assertEquals(0.68f, ls.y)
        assertEquals(1.2f, ls.scale)
        assertEquals(1.3f, controls.first { it.id == "A" }.scale)
        assertEquals(listOf("L3", "R3"), controls.filter { !it.shown }.map { it.id })
        val hide = controls.first { it.id == "hide" }
        assertNull(hide.drawer)
        assertEquals(0.62f, hide.x)
        val y = controls.first { it.id == "Y" }
        assertEquals(y.defaultX, y.x)
        assertEquals(1f, y.scale)
    }

    @Test fun `a pad layout of only its look, as 0_9 carried over the one before, loads at the defaults`() {
        val (controls, look) = loadPad(PAD_LOOK_ONLY)
        assertEquals(tree(PAD_LOOK_ONLY), tree(LayoutJson.putLook(LayoutJson.writePad(controls), look)))
        assertTrue(controls.all { it.shown && it.x == it.defaultX && it.y == it.defaultY && it.scale == 1f })
        assertNull(look.counter)
        assertEquals(1f, look.counterScale)
    }

    @Test fun `Mouse & keys' layout as 0_9 saved it loads and saves back the same`() {
        val keys = loadKeys(KEYS)
        assertEquals(tree(KEYS), tree(keys.save()))
        assertEquals(mapOf("set-1" to "Trains"), keys.titles)
        assertEquals(listOf(KeySets.GAME, KeySets.WINDOW, KeySets.MAP, "set-1"), keys.sets.keys.toList())
        assertEquals(Spot(0.4f, 0.02f), keys.look.counter)
        val game = keys.sets.getValue(KeySets.GAME)
        fun key(id: String) = game.first { it.id == id }
        with(key("q")) {
            assertEquals(0.3f, x)
            assertEquals(0.4f, y)
            assertEquals(1.2f, scale)
            assertTrue(latch)
            assertEquals(Keys.NUMBERS, drawer)
        }
        assertFalse(key("shift").latch)
        assertFalse(key("r").shown)
        assertTrue(key("p").shown && key("mouse-left").shown)
        assertEquals(500, key("esc").longPressMs)
        assertNull(key("alt").drawer)
        assertEquals(0.65f, key("alt").x)
        with(key("t")) {
            assertEquals("Ctrl+T", label)
            assertEquals(1.5f, units)
            assertNull(shows)
        }
        with(key("k1")) {
            assertTrue(own)
            assertEquals("Ctrl+Left click", label)
            assertEquals(1.5f, units)
            assertEquals(1000, longPressMs)
            assertEquals(0.75f, x)
        }
        with(key("k3")) {
            assertEquals(0, codes.size)
            assertEquals("set-1", shows)
            assertEquals(2f, units)
        }
        assertEquals(0.8f, keys.sets.getValue(KeySets.MAP).first { it.id == "stick" }.scale)
        val trains = keys.sets.getValue("set-1")
        assertEquals(KeySets.GAME, trains.first { it.id == "k2" }.shows)
        assertEquals(Keys.BACK_X, trains.first { it.id == "k2" }.x)
        assertEquals("F", trains.first { it.id == "k4" }.label)
        assertTrue(trains.filter { !it.own && it.shown }.map { it.id }.containsAll(listOf("stick", Keys.DRAWER)))
        assertEquals(0, keys.gestures[Gesture.TWO_FINGER_TAP].size)
        assertEquals("Shift+Right click", KeyNames.label(keys.gestures[Gesture.LONG_PRESS]))
        assertEquals("Middle click", KeyNames.label(keys.gestures[Gesture.THREE_FINGER_TAP]))
        assertTrue(keys.sets.getValue(KeySets.WINDOW).all { it.x == it.defaultX && it.shown == it.defaultShown })
    }

    @Test fun `a Mouse & keys layout saved before sets and gestures of the player's own still loads`() {
        val keys = loadKeys(KEYS_BEFORE_OWN_SETS)
        assertEquals(tree(KEYS_BEFORE_OWN_SETS), tree(keys.save()))
        assertEquals(0.7f, keys.sets.getValue(KeySets.GAME).first { it.id == "e" }.x)
        assertFalse(keys.sets.getValue(KeySets.GAME).first { it.id == "m" }.shown)
        assertTrue(keys.titles.isEmpty())
    }

    @Test fun `own keys doubled at every game start before 0_9_6 load once`() {
        val keys = loadKeys(KEYS_DOUBLED)
        assertEquals(listOf("k1"), keys.sets.getValue(KeySets.GAME).filter { it.own }.map { it.id })
        assertEquals(tree(KEYS_DOUBLED_ONCE), tree(keys.save()))
    }

    @Test fun `an untouched Mouse & keys layout saves no set`() {
        val keys = loadKeys(KEYS_UNTOUCHED)
        assertEquals(tree(KEYS_UNTOUCHED), tree(keys.save()))
        assertTrue(keys.look.hidden)
    }

    @Test fun `loaded again, every set is as saved, one the layout doesn't name at its defaults`() {
        val keys = loadKeys(KEYS)
        val close = keys.sets.getValue(KeySets.WINDOW).first { it.id == "close" }.apply { x = 0.9f; shown = false }
        val q = keys.sets.getValue(KeySets.GAME).first { it.id == "q" }.apply { x = 0.9f }
        LayoutJson.readSets(JSONObject(KEYS), keys.sets, keys.titles, keys.gestures, ::catalog)()
        assertEquals(close.defaultX, close.x)
        assertTrue(close.shown)
        assertEquals(0.3f, q.x)
    }

    @Test fun `a bad value anywhere is refused before any set changes`() {
        val keys = loadKeys(KEYS)
        val broken = JSONObject(KEYS)
        broken.getJSONObject("sets").getJSONObject("set-1").put("units", JSONObject().put("k4", "wide"))
        val sets = LinkedHashMap(keys.sets)
        val titles = LinkedHashMap(keys.titles)
        val q = sets.getValue(KeySets.GAME).first { it.id == "q" }.apply { x = 0.9f }
        assertThrows(JSONException::class.java) {
            LayoutJson.readSets(broken, sets, titles, GestureSends(), ::catalog)
        }
        assertEquals(0.9f, q.x)
        assertEquals(keys.sets.getValue("set-1"), sets.getValue("set-1"))
        assertEquals(mapOf("set-1" to "Trains"), titles)
    }

    @Test fun `the sets, their names and the gestures come back as saved, an unchanged set saving nothing`() {
        val game = Keys.controls(KeySets.GAME).toMutableList()
        game.first { it.id == "q" }.x = 0.3f
        val mine = (Keys.controls("set-1") + Keys.own("k1", intArrayOf(KeyEvent.KEYCODE_G))).toMutableList()
        val sets = linkedMapOf(KeySets.GAME to game, KeySets.MAP to Keys.controls(KeySets.MAP).toMutableList(), "set-1" to mine)
        val gestures = GestureSends().apply { this[Gesture.TWO_FINGER_TAP] = intArrayOf(KeyEvent.KEYCODE_Q) }
        val json = JSONObject(LayoutJson.writeSets(sets, mapOf("set-1" to "Trains"), gestures).toString())
        assertEquals(setOf(KeySets.GAME, "set-1"), json.getJSONObject("sets").keys().asSequence().toSet())
        assertEquals(mapOf("set-1" to "Trains"), LayoutJson.readOwnTitles(json))

        val back = KeySets.BUILT_IN.keys.associateWithTo(LinkedHashMap(), ::catalog)
        val gesturesBack = GestureSends()
        LayoutJson.readSets(json, back, LinkedHashMap(), gesturesBack, ::catalog)()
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

    private fun loadPad(saved: String): Pair<List<Control>, LayoutJson.Look> {
        val json = JSONObject(saved)
        val controls = defaultControls().toMutableList()
        LayoutJson.read(json, controls)()
        return controls to LayoutJson.readLook(json, 0.8f)
    }

    private class LoadedKeys(val sets: MutableMap<String, MutableList<Control>>, val titles: MutableMap<String, String>,
                             val gestures: GestureSends, val look: LayoutJson.Look) {
        fun save() = LayoutJson.putLook(LayoutJson.writeSets(sets, titles, gestures), look)
    }

    private fun loadKeys(saved: String): LoadedKeys {
        val json = JSONObject(saved)
        val sets = KeySets.BUILT_IN.keys.associateWithTo(LinkedHashMap(), ::catalog)
        val titles = LinkedHashMap<String, String>()
        val gestures = GestureSends()
        LayoutJson.readSets(json, sets, titles, gestures, ::catalog)()
        return LoadedKeys(sets, titles, gestures, LayoutJson.readLook(json, 1f))
    }

    private fun catalog(set: String) = Keys.controls(set).toMutableList()

    /** Keys sorted, numbers as doubles: org.json here keeps no order, and reads a decimal as a BigDecimal. */
    private fun tree(json: String) = tree(JSONObject(json))

    @Suppress("UNCHECKED_CAST")
    private fun tree(json: JSONObject) = value(json) as Map<String, Any?>

    private fun value(v: Any?): Any? = when (v) {
        is JSONObject -> v.keys().asSequence().sorted().associateWith { value(v.get(it)) }
        is JSONArray -> List(v.length()) { value(v.get(it)) }
        is Number -> v.toDouble()
        else -> v
    }

    private companion object {
        // As 0.9.x saves them on a phone, where JSONObject keeps the order its keys were put in.
        const val PAD = """{"controls":{"LS":[0.11999999731779099,0.6800000071525574,1.2000000476837158],""" +
            """"A":[0.8500000238418579,0.8999999761581421,1.2999999523162842],"hide":[0.6200000047683716,0.07989999651908875,1]},""" +
            """"removed":["L3","R3"],"drawer":{"hide":""},"opacity":0.550000011920929,"hidden":true,""" +
            """"counter":[0.699999988079071,0.019999999552965164],"counterScale":1.2000000476837158}"""

        const val PAD_LOOK_ONLY = """{"opacity":0.800000011920929,"hidden":false,"controls":{}}"""

        const val KEYS = """{"sets":{"game":{"own":[{"id":"k1","codes":[113,-1],"units":1.5},""" +
            """{"id":"k3","codes":[],"units":2,"shows":"set-1"}],""" +
            """"controls":{"q":[0.30000001192092896,0.4000000059604645,1.2000000476837158],""" +
            """"alt":[0.6499999761581421,0.6000000238418579,1],"k1":[0.75,0.44999998807907104,1],""" +
            """"k3":[0.8500000238418579,0.07989999651908875,1]},"removed":["r"],"added":["p","mouse-left"],""" +
            """"latch":{"q":true,"shift":false},"long":{"esc":500,"k1":1000},"drawer":{"q":"123","alt":""},""" +
            """"codes":{"t":[113,48]},"units":{"t":1.5},"shows":{"t":""}},""" +
            """"map":{"controls":{"stick":[0.15000000596046448,0.6499999761581421,0.800000011920929]}},""" +
            """"set-1":{"own":[{"id":"k2","codes":[],"units":2,"shows":"game"},{"id":"k4","codes":[34],"units":1}],""" +
            """"controls":{"k2":[0.26829999685287476,0.07989999651908875,1],"k4":[0.5,0.6499999761581421,1.2999999523162842]}}},""" +
            """"own sets":[{"key":"set-1","title":"Trains"}],"gestures":{"longPress":[59,-3],"twoFingerTap":[]},""" +
            """"opacity":0.800000011920929,"hidden":false,"counter":[0.4000000059604645,0.019999999552965164]}"""

        const val KEYS_BEFORE_OWN_SETS = """{"sets":{"game":{"controls":{"e":[0.699999988079071,0.6000000238418579,""" +
            """1.2000000476837158]},"removed":["m"]}},"opacity":1,"hidden":false}"""

        const val KEYS_DOUBLED = """{"sets":{"game":{"own":[{"id":"k1","codes":[35],"units":1},""" +
            """{"id":"k1","codes":[35],"units":1},{"id":"k1","codes":[35],"units":1}],""" +
            """"controls":{"k1":[0.75,0.44999998807907104,1]},"long":{"k1":500}}},"opacity":1,"hidden":false}"""

        const val KEYS_DOUBLED_ONCE = """{"sets":{"game":{"own":[{"id":"k1","codes":[35],"units":1}],""" +
            """"controls":{"k1":[0.75,0.44999998807907104,1]},"long":{"k1":500}}},"opacity":1,"hidden":false}"""

        const val KEYS_UNTOUCHED = """{"sets":{},"opacity":1,"hidden":true}"""
    }
}
