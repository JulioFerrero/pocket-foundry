package app.pocketfoundry.ui.controller

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypingIntentTest {
    @Test fun `a text box the game focused before any input gets no keyboard`() {
        assertFalse(TypingIntent(2000).asked(95_000))
    }

    @Test fun `a text box right after a tap or a button gets the keyboard`() {
        val typing = TypingIntent(2000)
        typing.input(10_000)
        assertTrue(typing.asked(10_300))
        assertTrue(typing.asked(12_000))
    }

    @Test fun `a text box long after the last input gets no keyboard`() {
        val typing = TypingIntent(2000)
        typing.input(10_000)
        assertFalse(typing.asked(12_001))
    }
}
