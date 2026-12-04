package app.pocketfoundry.core.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamControllerTest {
    private fun report(buttons: Int = 0, vararg shorts: Pair<Int, Int>) = ByteArray(45).also { data ->
        for (i in 0 until 4) data[1 + i] = (buttons shr (8 * i)).toByte()
        for ((at, value) in shorts) {
            data[at] = value.toByte()
            data[at + 1] = (value shr 8).toByte()
        }
    }

    @Test fun `buttons come from the second byte on`() {
        val pad = SteamController.Pad.of(report(0x0000_0001 or 0x0001_0000))
        assertEquals(0x0001_0001, pad.buttons)
        assertTrue(pad.active)
    }

    @Test fun `up on a stick is up on Android, which counts down`() {
        val pad = SteamController.Pad.of(report(0, 9 to 32767, 11 to 32767, 13 to -32768, 15 to -32768))
        assertEquals(1f, pad.leftX)
        assertEquals(-1f, pad.leftY)
        assertEquals(-1f, pad.rightX)
        assertEquals(1f, pad.rightY)
    }

    @Test fun `triggers go from rest to full`() {
        val pad = SteamController.Pad.of(report(0, 5 to 0, 7 to 32767))
        assertEquals(0f, pad.leftTrigger)
        assertEquals(1f, pad.rightTrigger)
    }

    @Test fun `touching a stick or pad doesn't count as playing`() {
        val touches = 0x0010_0000 or 0x0020_0000 or 0x0100_0000 or 0x0200_0000 or 0x1000_0000 or 0x2000_0000
        assertFalse(SteamController.Pad.of(report(touches)).active)
    }

    @Test fun `only Steam Controller names`() {
        assertTrue(SteamController.named("Steam Ctrl (BT)"))
        assertTrue(SteamController.named("Steam Controller"))
        assertFalse(SteamController.named("Xbox Wireless Controller"))
        assertFalse(SteamController.named(null))
    }
}
