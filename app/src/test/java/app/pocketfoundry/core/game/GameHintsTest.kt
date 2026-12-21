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

    @Test fun `a game with more threads than a MediaTek kernel holds hints its main thread and the busiest others`() {
        val tids = (1000..1036).toList()
        val kept = GameHints.busiest(tids, 1000, GameHints.MOST_THREADS) { if (it == 1000) 0L else it.toLong() }
        assertEquals(GameHints.MOST_THREADS, kept.size)
        assertEquals(listOf(1000) + (1022..1036).toList(), kept.toList())
    }

    @Test fun `a game with few threads hints all of them`() {
        assertEquals(listOf(5, 7, 9), GameHints.busiest(listOf(9, 5, 7), 5, GameHints.MOST_THREADS) { 0L }.toList())
    }
}
