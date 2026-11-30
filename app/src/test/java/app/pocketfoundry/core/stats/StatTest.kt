package app.pocketfoundry.core.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatTest {
    @Test fun `numbers read as the overlay writes them`() {
        assertEquals("60", Stat.FPS.number(59.6f))
        assertEquals("34%", Stat.CPU.number(34.2f))
        assertEquals("2.1G", Stat.RAM.number(2150f))
        assertEquals("850M", Stat.RAM.number(850f))
        assertEquals("41", Stat.TEMP.number(41.3f))
    }

    @Test fun `a graph runs up to its usual top, or higher where the history goes higher`() {
        assertEquals(60f, Stat.FPS.top(floatArrayOf(30f, 58f), 0f))
        assertEquals(120f, Stat.FPS.top(floatArrayOf(30f, 120f), 0f))
        assertEquals(7354f, Stat.RAM.top(floatArrayOf(2100f), 7354f))
        assertEquals(2.85f, Stat.CLOCK.top(floatArrayOf(2.0f), 2.85f))
    }

    @Test fun `trouble shows`() {
        assertTrue(Stat.FPS.worrying(20f, null))
        assertFalse(Stat.FPS.worrying(0f, null))
        assertFalse(Stat.FPS.worrying(59f, null))
        assertTrue(Stat.FRAME.worrying(66f, null))
        assertTrue(Stat.RAM.worrying(2100f, 400f))
        assertFalse(Stat.RAM.worrying(2100f, 1800f))
        assertTrue(Stat.TEMP.worrying(46f, null))
    }
}
