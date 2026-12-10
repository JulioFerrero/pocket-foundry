package app.pocketfoundry.core.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameHintsTest {
    @Test fun `a phone that refuses the game's threads is asked less and less, then not at all`() {
        assertEquals(listOf(250L, 500, 1000, 2000, 4000, 8000, 16000, 30000), (1..GameHints.ASKS).map(GameHints::againMs))
        val waited = (1 until GameHints.ASKS).sumOf(GameHints::againMs)
        assertTrue("$waited ms", waited in 30_000..90_000)
    }
}
