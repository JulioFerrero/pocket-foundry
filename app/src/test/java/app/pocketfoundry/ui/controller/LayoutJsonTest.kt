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
        val b = controls.first { it.id == "B" }
        assertEquals(0.943f to 0.765f, b.x to b.y)
        assertEquals(1.4f, b.scale)
    }

    @Test fun `an edited pad from before 0_9_9 keeps every button where it was, moved or not`() {
        val saved = JSONObject("""{"controls":{"A":[0.7,0.8,1.5]},"removed":["L3"],"opacity":0.35,"hidden":false}""")
        val controls = defaultControls().toMutableList()
        LayoutJson.read(LayoutJson.keepPlacesBefore099(saved)!!, controls)()
        fun at(id: String) = controls.first { it.id == id }
        assertEquals(0.7f, at("A").x, 0.0001f)
        assertEquals(0.122f * 1.5f, at("A").size * at("A").scale, 0.0001f)
        assertEquals(0.42f, at("LB").y, 0.0001f)
        assertEquals(0.245f, at("DPAD").x, 0.0001f)
        assertEquals(0.20f, at("DPAD").size * at("DPAD").scale, 0.0001f)
        assertEquals(0.64f, at("RS").x, 0.0001f)
        assertFalse(at("L3").shown)
        assertEquals(0.0675f, at("MENU").y, 0.0001f)
        val again = defaultControls().toMutableList()
        LayoutJson.read(JSONObject(LayoutJson.writePad(controls).toString()), again)()
        assertEquals(controls.map { Triple(it.x, it.y, it.scale) }, again.map { Triple(it.x, it.y, it.scale) })
        assertEquals(0.35, LayoutJson.keepPlacesBefore099(saved)!!.getDouble("opacity"), 0.0)
    }

    @Test fun `a pad whose buttons were never touched takes the new places`() {
        assertNull(LayoutJson.keepPlacesBefore099(JSONObject(PAD_LOOK_ONLY)))
        assertNull(LayoutJson.keepPlacesBefore099(JSONObject("""{"opacity":0.35,"hidden":true,"counter":[0.4,0.02]}""")))
    }

    @Test fun `edited keys from before 0_9_9 stay where they were, and no key joins them`() {
        val saved = JSONObject("""{"sets":{"game":{"controls":{"e":[0.8,0.4,1.2]},"removed":["t"],"added":["c"]}},
            "own sets":[{"key":"set-1","title":"Trains"}],"opacity":0.55,"hidden":false}""")
        val kept = LayoutJson.keepKeysBefore099(saved)!!
        fun load(json: JSONObject): Map<String, List<Control>> {
            val sets = KeySets.BUILT_IN.keys.associateWithTo(LinkedHashMap()) { Keys.controls(it, trackpad = true).toMutableList() }
            LayoutJson.readSets(json, sets, LinkedHashMap(), GestureSends(), ::catalog)()
            return sets
        }
        val sets = load(kept)
        fun at(set: String, id: String) = sets.getValue(set).first { it.id == id }
        assertEquals(0.8f to 0.4f, at("game", "e").let { it.x to it.y })
        assertEquals(0.2399f to 0.0799f, at("game", "esc").let { it.x to it.y })
        assertEquals(0.6921f to 0.41f, at("game", "trackpad").let { it.x to it.y })
        assertEquals(0.4198f, at("map", "more").x, 0f)
        assertEquals(0.4198f, at("set-1", "more").x, 0f)
        assertEquals(listOf(false, false, false, false), listOf("t", "tab", "vehicle", "mouse-middle").map { at("game", it).shown })
        assertTrue(at("game", "c").shown)
        assertFalse(at("game", "c").inDrawer)
        val again = load(LayoutJson.putLook(LayoutJson.writeSets(sets, mapOf("set-1" to "Trains"), GestureSends()),
                                            LayoutJson.readLook(kept, 0.8f)))
        fun places(all: Map<String, List<Control>>) =
            all.mapValues { (_, keys) -> keys.map { listOf(it.id, it.x, it.y, it.scale, it.shown, it.drawer) } }
        assertEquals(places(sets), places(again))
        assertEquals(0.55, kept.getDouble("opacity"), 0.0)
    }

    @Test fun `a middle click added before 0_9_9 stays, where it was put or where it appeared`() {
        fun middle(controls: String) = Keys.controls(KeySets.GAME).toMutableList().also { keys ->
            val kept = LayoutJson.keepKeysBefore099(JSONObject("""{"sets":{"game":{"added":["mouse-middle"]$controls}}}"""))!!
            LayoutJson.read(kept.getJSONObject("sets").getJSONObject("game"), keys)()
        }.first { it.id == "mouse-middle" }
        assertTrue(middle("").shown)
        assertEquals(0.5f to 0.5f, middle("").let { it.x to it.y })
        assertEquals(0.3f to 0.4f, middle(""","controls":{"mouse-middle":[0.3,0.4,1.0]}""").let { it.x to it.y })
    }

    @Test fun `keys never touched take the new places, a changed gesture or opacity aside`() {
        assertNull(LayoutJson.keepKeysBefore099(JSONObject("""{"sets":{},"opacity":0.35,"hidden":true}""")))
        assertNull(LayoutJson.keepKeysBefore099(JSONObject("""{"sets":{},"gestures":{"longPress":[45]}}""")))
    }

    @Test fun `the pad's buttons stay on the screen and off each other`() {
        val pad = defaultControls().filter { !it.inDrawer }
        for (c in pad) {
            val half = c.size / 2
            assertTrue(c.id, c.defaultX * 2.2f - half * c.units >= 0 && c.defaultX * 2.2f + half * c.units <= 2.2f)
            assertTrue(c.id, c.defaultY - half >= 0 && c.defaultY + half <= 1)
        }
        for ((i, a) in pad.withIndex()) for (b in pad.drop(i + 1)) {
            val across = kotlin.math.abs(a.defaultX - b.defaultX) * 2.2f - (a.size * a.units + b.size * b.units) / 2
            val down = kotlin.math.abs(a.defaultY - b.defaultY) - (a.size + b.size) / 2
            val apart = kotlin.math.hypot((a.defaultX - b.defaultX) * 2.2f, a.defaultY - b.defaultY) - (a.size + b.size) / 2
            assertTrue("${a.id} and ${b.id}", if (a.units == 1f && b.units == 1f) apart > 0 else across > 0 || down > 0)
        }
    }

    @Test fun `a button resized where it stands keeps its size`() {
        val controls = defaultControls()
        controls.first { it.id == "B" }.scale = 1.4f
        val after = defaultControls().toMutableList()
        LayoutJson.read(JSONObject(LayoutJson.writePad(controls).toString()), after)()
        assertEquals(1.4f, after.first { it.id == "B" }.scale, 0.0001f)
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
        assertEquals(0.2683f, trains.first { it.id == "k2" }.x)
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

    @Test fun `a key the player made to click comes back as it was saved`() {
        val click = Keys.own("k1", intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyNames.MOUSE_LEFT))
        val after = Keys.controls(KeySets.GAME).toMutableList()
        LayoutJson.read(JSONObject(LayoutJson.write(Keys.controls(KeySets.GAME) + click).toString()), after)()
        val back = after.first { it.id == "k1" }
        assertTrue(back.codes.contentEquals(intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyNames.MOUSE_LEFT)))
        assertEquals("Ctrl+Left click", back.label)
    }

    @Test fun `a long press comes back as it was saved, and a layout saved before has none`() {
        val before = Keys.controls(KeySets.GAME)
        before.first { it.id == "esc" }.longPressMs = 500
        val mine = Keys.own("k1", intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_Z)).apply { longPressMs = 1000 }
        val json = JSONObject(LayoutJson.write(before + mine).toString())
        assertEquals(setOf("esc", "k1"), json.getJSONObject("long").keys().asSequence().toSet())
        val after = Keys.controls(KeySets.GAME).toMutableList()
        LayoutJson.read(json, after)()
        assertEquals(500, after.first { it.id == "esc" }.longPressMs)
        assertEquals(1000, after.first { it.id == "k1" }.longPressMs)
        assertEquals(0, after.first { it.id == "q" }.longPressMs)
        val old = Keys.controls(KeySets.GAME).toMutableList()
        LayoutJson.read(JSONObject("""{"latch":{"q":true}}"""), old)()
        assertTrue(old.all { it.longPressMs == 0 })
        after.first { it.id == "esc" }.resetPlacement()
        assertEquals(0, after.first { it.id == "esc" }.longPressMs)
    }

    @Test fun `a set's changes come back as they were saved`() {
        val before = Keys.controls(KeySets.GAME)
        before.first { it.id == "q" }.apply { x = 0.3f; y = 0.4f; scale = 1.2f; latch = true }
        before.first { it.id == "r" }.shown = false
        before.first { it.id == "p" }.shown = true
        before.first { it.id == "alt" }.drawer = null
        before.first { it.id == "q" }.drawer = Keys.NUMBERS
        before.first { it.id == "t" }.apply { codes = intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_T); units = 1.5f; shows = null }
        val mine = Keys.own("k3", intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_F), 2.25f, "set-1").apply {
            x = 0.2f; y = 0.3f; latch = true
        }
        val all = before + mine
        val json = JSONObject(LayoutJson.write(all).toString())
        val after = Keys.controls(KeySets.GAME).toMutableList()
        LayoutJson.read(json, after)()
        assertEquals(all.size, after.size)
        val back = after.first { it.id == "k3" }
        assertEquals("Ctrl+F", back.label)
        assertEquals("Ctrl+F", back.name)
        assertEquals("set-1", back.shows)
        assertEquals(2.25f, back.units)
        assertEquals("Ctrl+T", after.first { it.id == "t" }.label)
        assertEquals(null, after.first { it.id == "t" }.shows)
        for ((a, b) in all.zip(after)) {
            assertTrue(a.id, a.codes.contentEquals(b.codes))
            assertEquals(a.id, a.units, b.units)
            assertEquals(a.id, a.shows, b.shows)
            assertEquals(a.id, a.shown, b.shown)
            assertEquals(a.id, a.drawer, b.drawer)
            assertEquals(a.id, a.latch, b.latch)
            assertEquals(a.id, a.x, b.x, 0.0001f)
            assertEquals(a.id, a.y, b.y, 0.0001f)
            assertEquals(a.id, a.scale, b.scale, 0.0001f)
        }
    }

    @Test fun `an unchanged set saves nothing`() {
        assertEquals(0, LayoutJson.write(Keys.controls(KeySets.MAP)).length())
    }

    @Test fun `reading a layout again leaves one of each own key, and what it no longer changes back at its default`() {
        val controls = Keys.controls(KeySets.GAME).toMutableList()
        val moved = JSONObject("""{"own":[{"id":"k1","codes":[${KeyEvent.KEYCODE_G}]}],"controls":{"e":[0.7,0.6,1.2]}}""")
        LayoutJson.read(moved, controls)()
        LayoutJson.read(moved, controls)()
        assertEquals(1, controls.count { it.own })
        LayoutJson.read(JSONObject("""{"own":[{"id":"k1","codes":[${KeyEvent.KEYCODE_G}]}]}"""), controls)()
        val e = controls.first { it.id == "e" }
        assertEquals(e.defaultX, e.x, 0f)
        assertEquals(1f, e.scale, 0f)
    }

    @Test fun `a result's snapshot has every shown button where it is, the drawer's keys in it, the removed named`() {
        val controls = defaultControls()
        controls.first { it.id == "A" }.apply { x = 0.8f; y = 0.75f; scale = 1.5f }
        controls.first { it.id == "L3" }.shown = false
        val json = LayoutJson.snapshot(controls) { intArrayOf(1, 2, 3, 4) }
        val shown = json.getJSONArray("controls").let { a -> List(a.length()) { a.getJSONObject(it) } }.associateBy { it.getString("id") }
        assertEquals(controls.count { it.shown }, shown.size)
        val a = shown.getValue("A")
        assertEquals(0.8, a.getDouble("x"), 1e-9)
        assertEquals(0.75, a.getDouble("y"), 1e-9)
        assertEquals(0.219, a.getDouble("size"), 1e-9)
        assertEquals("[1,2,3,4]", a.getJSONArray("px").toString())
        assertEquals(Keys.DRAWER, shown.getValue("hide").getString("drawer"))
        assertFalse(shown.getValue("hide").has("px"))
        assertEquals("[\"L3\"]", json.getJSONArray("removed").toString())
    }

    @Test fun `a snapshot's key says what it sends`() {
        val json = LayoutJson.snapshot(Keys.controls(KeySets.GAME)) { intArrayOf(0, 0, 0, 0) }
        val ctrl = json.getJSONArray("controls").let { a -> List(a.length()) { a.getJSONObject(it) } }.first { it.getString("id") == "ctrl" }
        assertEquals("Ctrl", ctrl.getString("sends"))
        assertTrue(ctrl.getBoolean("latch"))
        assertEquals(1.5, ctrl.getDouble("units"), 1e-9)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a broken place is refused before anything changes`() {
        LayoutJson.read(JSONObject("""{"controls":{"q":[0.1,0.2]}}"""), Keys.controls(KeySets.GAME).toMutableList())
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
        return LoadedKeys(sets, titles, gestures, LayoutJson.readLook(json, 0.8f))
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
            """"A":[0.8500000238418579,0.8999999761581421,1.2999999523162842],"hide":[0.6200000047683716,0.07989999651908875,1],""" +
            """"B":[0.9430000185966492,0.7649999856948853,1.399999976158142]},""" +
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
