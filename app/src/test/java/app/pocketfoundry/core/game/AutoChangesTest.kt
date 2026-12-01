package app.pocketfoundry.core.game

import app.pocketfoundry.core.game.AutoChanges.Change
import app.pocketfoundry.core.game.AutoChanges.Setup
import app.pocketfoundry.core.system.Settings.SpriteQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoChangesTest {
    private val turnipHigh = Setup("turnip", SpriteQuality.HIGH)
    private val turnipMedium = Setup("turnip", SpriteQuality.MEDIUM)
    private val glesMedium = Setup("mobileglues", SpriteQuality.MEDIUM)

    @Test fun `a change says what it was before, what it is now and why`() {
        val change = AutoChanges.merged(null, turnipHigh, turnipMedium, "out of memory")!!
        assertEquals(listOf(turnipHigh, turnipMedium, "out of memory"), listOf(change.before, change.after, change.why))
    }

    @Test fun `a second change before the player saw the first goes on from where the first began`() {
        val first = Change(turnipHigh, turnipMedium, "out of memory")
        val change = AutoChanges.merged(first, turnipMedium, glesMedium, "Turnip lost the GPU")!!
        assertEquals(listOf(turnipHigh, glesMedium, "Turnip lost the GPU"), listOf(change.before, change.after, change.why))
    }

    @Test fun `changes that end where they began leave nothing to tell`() {
        assertNull(AutoChanges.merged(Change(turnipHigh, turnipMedium, "out of memory"), turnipMedium, turnipHigh, "x"))
    }
}
