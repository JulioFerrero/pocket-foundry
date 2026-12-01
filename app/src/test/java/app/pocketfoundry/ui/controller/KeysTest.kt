package app.pocketfoundry.ui.controller

import android.view.KeyEvent
import app.pocketfoundry.core.controller.DpadDir
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeysTest {
    private val sent = ArrayList<String>()
    private val out = KeyOut { code, down -> sent += (if (down) "+" else "-") + code }

    @Test fun `a combination presses in order and lets go in reverse`() {
        out.press(intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_Z))
        out.release(intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_Z))
        assertEquals(listOf("+${KeyEvent.KEYCODE_CTRL_LEFT}", "+${KeyEvent.KEYCODE_Z}",
                            "-${KeyEvent.KEYCODE_Z}", "-${KeyEvent.KEYCODE_CTRL_LEFT}"), sent)
    }

    @Test fun `a latched Ctrl stays down through Undo's own Ctrl`() {
        val ctrl = intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT)
        val undo = intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_Z)
        out.press(ctrl)
        out.press(undo)
        out.release(undo)
        assertTrue(out.isHeld(KeyEvent.KEYCODE_CTRL_LEFT))
        assertEquals(1, sent.count { it == "+${KeyEvent.KEYCODE_CTRL_LEFT}" })
        out.release(ctrl)
        assertFalse(out.isHeld(KeyEvent.KEYCODE_CTRL_LEFT))
        assertEquals("-${KeyEvent.KEYCODE_CTRL_LEFT}", sent.last())
    }

    @Test fun `letting go of a key that isn't down sends nothing`() {
        out.release(intArrayOf(KeyEvent.KEYCODE_E))
        assertTrue(sent.isEmpty())
    }

    @Test fun `releasing everything lets go of every key once`() {
        out.press(intArrayOf(KeyEvent.KEYCODE_SHIFT_LEFT))
        out.press(intArrayOf(KeyEvent.KEYCODE_SHIFT_LEFT))
        out.press(intArrayOf(KeyEvent.KEYCODE_W))
        sent.clear()
        out.releaseAll()
        assertEquals(setOf("-${KeyEvent.KEYCODE_SHIFT_LEFT}", "-${KeyEvent.KEYCODE_W}"), sent.toSet())
        assertEquals(2, sent.size)
        assertFalse(out.isHeld(KeyEvent.KEYCODE_SHIFT_LEFT))
    }

    @Test fun `a mouse button is held as a key is, Shift+Left click Shift first, and only buttons count as buttons`() {
        val shiftClick = intArrayOf(KeyEvent.KEYCODE_SHIFT_LEFT, KeyNames.MOUSE_LEFT)
        out.press(shiftClick)
        out.press(intArrayOf(KeyNames.MOUSE_LEFT))
        assertTrue(out.heldButtons().contentEquals(intArrayOf(KeyNames.MOUSE_LEFT)))
        out.release(shiftClick)
        assertTrue(out.heldButtons().contentEquals(intArrayOf(KeyNames.MOUSE_LEFT)))
        out.release(intArrayOf(KeyNames.MOUSE_LEFT))
        assertEquals(0, out.heldButtons().size)
        assertEquals(listOf("+${KeyEvent.KEYCODE_SHIFT_LEFT}", "+${KeyNames.MOUSE_LEFT}", "-${KeyEvent.KEYCODE_SHIFT_LEFT}",
                            "-${KeyNames.MOUSE_LEFT}"), sent)
    }

    @Test fun `mouse buttons are X's 1, 2 and 3, named as clicks, with a mouse for a sign`() {
        assertEquals(1, KeyNames.button(KeyNames.MOUSE_LEFT))
        assertEquals(2, KeyNames.button(KeyNames.MOUSE_MIDDLE))
        assertEquals(3, KeyNames.button(KeyNames.MOUSE_RIGHT))
        assertFalse(KeyNames.isMouse(KeyEvent.KEYCODE_E))
        assertEquals("Shift+Left click", KeyNames.label(intArrayOf(KeyEvent.KEYCODE_SHIFT_LEFT, KeyNames.MOUSE_LEFT)))
        assertEquals("Shift" to "Right click", KeyNames.legend(intArrayOf(KeyEvent.KEYCODE_SHIFT_LEFT, KeyNames.MOUSE_RIGHT)))
        assertEquals(KeyIcon.MOUSE_MIDDLE, KeyNames.sign(intArrayOf(KeyNames.MOUSE_MIDDLE)))
        assertEquals(null, KeyNames.sign(intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyNames.MOUSE_LEFT)))
        assertFalse(KeyNames.light(intArrayOf(KeyNames.MOUSE_LEFT)))
    }

    @Test fun `the mouse's keys are there to add, in no set at first, and the picker has its buttons`() {
        for (set in KeySets.BUILT_IN.keys) {
            val mouse = Keys.controls(set, trackpad = true).filter { it.codes.any(KeyNames::isMouse) }
            assertEquals(set, listOf("mouse-left", "mouse-right", "mouse-middle"), mouse.map { it.id })
            assertTrue(set, mouse.none { it.shown })
        }
        val picked = KeyNames.KEYBOARD.flatten().map { it.first }
        assertTrue(listOf(KeyNames.MOUSE_LEFT, KeyNames.MOUSE_MIDDLE, KeyNames.MOUSE_RIGHT).all { it in picked })
        assertEquals(KeyNames.KEYBOARD[0].sumOf { it.second.toDouble() }, KeyNames.KEYBOARD.last().sumOf { it.second.toDouble() }, 0.001)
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

    @Test fun `the stick holds nothing near its middle`() {
        assertEquals(0, Keys.stickDirections(0.2f, -0.1f, 1f))
    }

    @Test fun `the stick holds W up, W and D up and right`() {
        assertEquals(DpadDir.UP.bit, Keys.stickDirections(0.05f, -0.9f, 1f))
        assertEquals(DpadDir.UP.bit or DpadDir.RIGHT.bit, Keys.stickDirections(0.6f, -0.6f, 1f))
        assertEquals(DpadDir.LEFT.bit, Keys.stickDirections(-1f, 0.1f, 1f))
        assertEquals(KeyEvent.KEYCODE_W, Keys.stickCode(DpadDir.UP))
        assertEquals(KeyEvent.KEYCODE_D, Keys.stickCode(DpadDir.RIGHT))
    }

    @Test fun `the D-pad presses nothing in its middle, one arm straight on and two on a diagonal`() {
        assertEquals(0, DpadDir.aim(0.1f, 0.1f, 1f, 0.2f))
        assertEquals(DpadDir.DOWN.bit, DpadDir.aim(0.1f, 0.9f, 1f, 0.2f))
        assertEquals(DpadDir.DOWN.bit or DpadDir.LEFT.bit, DpadDir.aim(-5f, 5f, 10f, 0.2f))
    }

    @Test fun `keys, tools and drawers are keycaps, only keys and tools go in a drawer, and RS is the right stick`() {
        val controls = Keys.controls(KeySets.GAME, trackpad = true) + defaultControls()
        for (c in controls) {
            assertEquals(c.id, c.kind is Kind.Key || c.kind is Kind.ToolKey || c.kind is Kind.Drawer, c.kind.cap)
            assertEquals(c.id, c.kind is Kind.Key || c.kind is Kind.ToolKey, c.kind.fitsDrawer)
        }
        assertEquals(listOf("RS"), controls.filter { it.kind.isRightStick }.map { it.id })
    }

    @Test fun `a key brings its set and takes it away again, Esc goes back to the game's`() {
        assertEquals(KeySets.WINDOW, KeySets.next(KeySets.GAME, KeySets.WINDOW))
        assertEquals(KeySets.GAME, KeySets.next(KeySets.WINDOW, KeySets.WINDOW))
        assertEquals(KeySets.MAP, KeySets.next(KeySets.GAME, KeySets.MAP))
        assertEquals(KeySets.GAME, KeySets.next(KeySets.MAP, KeySets.MAP))
        assertEquals(KeySets.WINDOW, KeySets.next(KeySets.MAP, KeySets.WINDOW))
        assertEquals(KeySets.GAME, KeySets.next(KeySets.WINDOW, KeySets.GAME))
        assertEquals("set-2", KeySets.next(KeySets.GAME, "set-2"))
    }

    @Test fun `every key has its own id, something to send or a sign, and a name`() {
        assertEquals(Keys.catalog.size, Keys.catalog.map { it.id }.toSet().size)
        for (def in Keys.catalog) {
            when (def.kind) {
                Kind.Key -> assertTrue(def.id, def.codes.isNotEmpty())
                Kind.KeyStick, Kind.Trackpad -> {}
                else -> assertTrue(def.id, def.icon != null || def.label.isNotEmpty())
            }
            assertTrue(def.id, def.name.isNotEmpty())
            if (def.kind != Kind.Trackpad) assertTrue(def.id, def.units in Keys.WIDTHS.toList())
        }
    }

    @Test fun `the trackpad is in the game's keys with Touch on Box, as wide as the pad's box, and off them otherwise`() {
        val with = Keys.controls(KeySets.GAME, trackpad = true).first { it.kind == Kind.Trackpad }
        assertTrue(with.shown)
        assertEquals(Kind.Trackpad.HALF_WIDTH, with.units)
        assertFalse(Keys.controls(KeySets.GAME).first { it.kind == Kind.Trackpad }.shown)
        for (set in listOf(KeySets.WINDOW, KeySets.MAP)) {
            assertFalse(set, Keys.controls(set, trackpad = true).first { it.kind == Kind.Trackpad }.shown)
        }
    }

    @Test fun `a key is named as on a keyboard, the modifiers first`() {
        assertEquals("Ctrl+Z", KeyNames.label(intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_Z)))
        assertEquals("Ctrl+Shift+F", KeyNames.label(KeyNames.withModifiers(
            listOf(KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_CTRL_LEFT), KeyEvent.KEYCODE_F)))
        assertEquals("Esc", KeyNames.label(intArrayOf(KeyEvent.KEYCODE_ESCAPE)))
        assertEquals("F11", KeyNames.label(intArrayOf(KeyEvent.KEYCODE_F11)))
        assertEquals("Shift", KeyNames.label(KeyNames.withModifiers(listOf(KeyEvent.KEYCODE_SHIFT_LEFT), KeyEvent.KEYCODE_SHIFT_LEFT)))
        assertEquals("Ctrl+Z", Keys.controls(KeySets.GAME).first { it.id == "undo" }.label)
    }

    @Test fun `letters have the pale cap, modifiers and combinations the dark one`() {
        assertTrue(KeyNames.light(intArrayOf(KeyEvent.KEYCODE_E)))
        assertTrue(KeyNames.light(intArrayOf(KeyEvent.KEYCODE_SPACE)))
        assertTrue(KeyNames.light(intArrayOf(KeyEvent.KEYCODE_SLASH)))
        assertFalse(KeyNames.light(intArrayOf(KeyEvent.KEYCODE_SHIFT_LEFT)))
        assertFalse(KeyNames.light(intArrayOf(KeyEvent.KEYCODE_ESCAPE)))
        assertFalse(KeyNames.light(intArrayOf(KeyEvent.KEYCODE_F1)))
        assertFalse(KeyNames.light(intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_Z)))
    }

    @Test fun `the picker's keyboard names every key it offers`() {
        val codes = KeyNames.KEYBOARD.flatten().map { it.first }.filter { it != 0 }
        assertEquals(codes.size, codes.toSet().size)
        for (code in codes) assertTrue("$code", KeyNames.name(code) != "?")
    }

    @Test fun `a width is the nearest a keycap has`() {
        assertEquals(1f, Keys.WIDTHS[Keys.widthIndex(1.1f)])
        assertEquals(2.25f, Keys.WIDTHS[Keys.widthIndex(2.3f)])
        assertEquals("6.25", Keys.widthName(Keys.WIDTHS[Keys.widthIndex(9f)]))
        assertEquals("2", Keys.widthName(2f))
    }

    @Test fun `each set shows its keys inside the frame, and the game's and the map's have the editor`() {
        for (set in KeySets.BUILT_IN.keys) {
            val controls = Keys.controls(set)
            assertTrue(set, controls.any { it.shown })
            for (c in controls.filter { it.shown && !it.inDrawer }) {
                assertTrue("$set ${c.id}", c.x in 0f..1f && c.y in 0f..1f)
            }
        }
        for (set in listOf(KeySets.GAME, KeySets.MAP, "set-1")) {
            val controls = Keys.controls(set).filter { it.shown }
            assertNotNull(controls.find { it.id == Keys.DRAWER && !it.inDrawer })
            assertTrue(controls.any { (it.kind as? Kind.ToolKey)?.tool == Tool.ADJUST && it.inDrawer })
        }
        val window = Keys.controls(KeySets.WINDOW).filter { it.shown && !it.inDrawer }.map { it.id }
        assertEquals(listOf("close", "shift", "ctrl", Keys.NUMBERS), window)
        assertTrue(Keys.controls(KeySets.GAME).filter { it.id == "shift" || it.id == "ctrl" }.all { it.latch })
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

    @Test fun `the number drawer has the digits, Backspace and Enter, in the game's and the inventory's sets`() {
        for (set in listOf(KeySets.GAME, KeySets.WINDOW)) {
            val numbers = Keys.controls(set).filter { it.shown && it.drawer == Keys.NUMBERS }.map { it.label }
            assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "Backspace", "0", "Enter"), numbers)
        }
    }

    @Test fun `C is the next weapon and Space shoots, as Factorio has them`() {
        val keys = Keys.controls(KeySets.GAME)
        assertEquals("Next weapon", keys.first { it.label == "C" }.name)
        assertEquals("Shoot", keys.first { it.label == "Space" }.name)
    }

    @Test fun `the keys are a thumb's size and keep off the middle third, where the game is`() {
        assertEquals(0.125f, Keys.KEY)
        for (set in KeySets.BUILT_IN.keys) {
            for (c in Keys.controls(set).filter { it.shown && !it.inDrawer && it.kind is Kind.Key }) {
                assertTrue("$set ${c.id} at ${c.x}", c.x < 0.5f || c.x > 0.64f)
            }
        }
    }

    @Test fun `an unchanged set saves nothing`() {
        assertEquals(0, LayoutJson.write(Keys.controls(KeySets.MAP)).length())
    }

    @Test fun `the pad's saved layout still reads`() {
        val saved = JSONObject("""{"opacity":0.55,"hidden":false,"controls":{"A":[0.8,0.9,1.3]},"removed":["LB"]}""")
        val controls = defaultControls().toMutableList()
        LayoutJson.read(saved, controls)()
        assertFalse(controls.first { it.id == "LB" }.shown)
        assertEquals(1.3f, controls.first { it.id == "A" }.scale, 0.0001f)
        assertTrue(controls.filter { it.id != "LB" }.all { it.shown })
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

    @Test fun `the pad's play tools are in its More drawer, which can't be removed`() {
        val controls = defaultControls()
        val more = controls.single { it.kind is Kind.Drawer }
        val tools = controls.filter { it.kind is Kind.ToolKey }
        assertEquals(listOf(Tool.ADJUST, Tool.KEYBOARD, Tool.HIDE), tools.map { (it.kind as Kind.ToolKey).tool })
        assertTrue(tools.all { it.drawer == more.id && it.shown })
        assertTrue(Keys.kept(more) && tools.all(Keys::kept))
    }

    @Test fun `Map, More and Menu share the top row, mirrored, a touch on one never landing on another`() {
        val row = defaultControls().filter { it.id in setOf("VIEW", Keys.DRAWER, "MENU") }.sortedBy { it.defaultX }
        assertEquals(listOf("VIEW", Keys.DRAWER, "MENU"), row.map { it.id })
        assertTrue(row.all { it.defaultY == row[0].defaultY && it.anchor == Anchor.TOP })
        assertEquals(1f, row[0].defaultX + row[2].defaultX, 0.0001f)
        for ((a, b) in row.zipWithNext()) {
            val apart = (b.defaultX - a.defaultX) * 2.2f
            assertTrue(apart > (a.size * a.kind.reach + b.size * b.kind.reach) / 2)
        }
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
        assertEquals(0.183, a.getDouble("size"), 1e-9)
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
}
