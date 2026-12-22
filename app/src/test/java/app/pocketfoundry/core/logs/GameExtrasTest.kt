package app.pocketfoundry.core.logs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class GameExtrasTest {
    private val log = """
        |   0.043 Display options: [FullScreen: true] [UIScale: manual-display-points (125.0%)] [Special: lmw] [Lang: es-ES]
        |  90.230 Sprites loaded
        | 102.306 Factorio initialised
        | 102.333 Loading map /data/user/0/dev.pocketfoundry/files/factorio/saves/My secret base.zip 3492243 bytes.
        | 102.374 Loading level.dat: 5381192 bytes.
        | 102.919 Loading script.dat: 1280 bytes.
    """.trimMargin()

    @Test fun `loading says when the sprites and the menu were ready and how long the map took`() {
        val loading = GameExtras.loading(log)
        assertEquals(90, loading.getInt("sprites"))
        assertEquals(102, loading.getInt("menu"))
        assertEquals(0.6, loading.getDouble("map"), 0.001)
    }

    @Test fun `a game closed while loading has no times for what it never reached`() {
        val loading = GameExtras.loading("  90.230 Sprites loaded\n")
        assertEquals(90, loading.getInt("sprites"))
        assertTrue(loading.isNull("menu"))
        assertTrue(loading.isNull("map"))
    }

    @Test fun `the map is told by the size of the last one loaded`() {
        assertEquals(5L, GameExtras.mapMb(log))
        assertEquals(20L, GameExtras.mapMb(log + "\n 300.100 Loading level.dat: 20971520 bytes.\n"))
        assertNull(GameExtras.mapMb("  90.230 Sprites loaded"))
    }

    @Test fun `mods are counted, only Factorio's own are named`() {
        val list = """{"mods":[{"name":"base","enabled":true},{"name":"space-age","enabled":true},
            {"name":"quality","enabled":false},{"name":"my-friends-mod","enabled":true},{"name":"off","enabled":false}]}"""
        val mods = GameExtras.mods(list) { it in setOf("base", "space-age", "quality") }
        assertEquals(1, mods.getInt("added"))
        assertEquals("[\"space-age\"]", mods.getJSONArray("official").toString())
        assertFalse("my-friends-mod" in mods.toString())
        assertEquals(0, GameExtras.mods("", { false }).getInt("added"))
    }

    @Test fun `the screen's size is in millimetres, the long side first, and absent when the phone doesn't say`() {
        assertEquals("158x72", GameExtras.screenMm(3168, 1440, 510f, 510f))
        assertEquals("158x72", GameExtras.screenMm(1440, 3168, 510f, 510f))
        assertNull(GameExtras.screenMm(3168, 1440, 0f, 0f))
    }

    @Test fun `the time is a weekday and a three-hour part of the day`() {
        val late = GameExtras.whenPlayed(LocalDateTime.of(2026, 12, 21, 23, 59))
        assertEquals(1, late.getInt("weekday"))
        assertEquals(21, late.getInt("fromHour"))
        assertEquals(0, GameExtras.whenPlayed(LocalDateTime.of(2026, 12, 27, 2, 59)).getInt("fromHour"))
    }

    @Test fun `a long game's frame rates become sixty middle values in order`() {
        assertEquals(emptyList<Int>(), GameExtras.timeline(emptyList()))
        assertEquals(listOf(60, 30), GameExtras.timeline(listOf(59.6f, 30.1f)))
        val slowing = List(600) { if (it < 300) 60f else 25f }
        val points = GameExtras.timeline(slowing)
        assertEquals(60, points.size)
        assertEquals(List(30) { 60 } + List(30) { 25 }, points)
    }

    @Test fun `multiplayer is told from Factorio's own managers`() {
        assertEquals("no", GameExtras.multiplayer(log))
        assertEquals("joined", GameExtras.multiplayer("Info ClientMultiplayerManager.cpp:610: changing state"))
        assertEquals("hosted", GameExtras.multiplayer("Info ServerMultiplayerManager.cpp:808: updateTick(0)"))
    }

    @Test fun `power keeps the battery from start to end, the peak heat and any charging`() {
        val use = PowerUse()
        assertNull(use.toJson())
        use.add(PowerUse.Reading(80, false, 31.0, 0))
        use.add(PowerUse.Reading(76, true, 41.5, 2))
        use.add(PowerUse.Reading(74, false, 39.0, 1))
        val power = use.toJson()!!
        assertEquals(80, power.getInt("startPercent"))
        assertEquals(74, power.getInt("endPercent"))
        assertEquals(41.5, power.getDouble("maxCelsius"), 0.001)
        assertEquals(2, power.getInt("maxThrottling"))
        assertTrue(power.getBoolean("charged"))
        assertEquals(2, power.getInt("minutes"))
    }
}
