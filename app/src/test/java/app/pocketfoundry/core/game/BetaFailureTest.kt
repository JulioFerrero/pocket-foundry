package app.pocketfoundry.core.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BetaFailureTest {
    @Test fun `a failed beta is kept for the launcher with what it was and what the next game plays`() {
        val kept = BetaFailure.fromJson(BetaFailure.toJson(
            BetaFailure.Failure("turnip", "Zink + Turnip", "Mesa 27 · 3 Dec", "Mesa 27 · 24 Nov", "crashed loading sprites")
        ).toString())!!
        assertEquals("turnip", kept.driver)
        assertEquals("Mesa 27 · 3 Dec", kept.beta)
        assertEquals("Mesa 27 · 24 Nov", kept.tested)
        assertEquals("crashed loading sprites", kept.what)
    }

    @Test fun `without a tested version in the catalog, or nothing kept, there's none`() {
        val kept = BetaFailure.fromJson(BetaFailure.toJson(
            BetaFailure.Failure("radv-xclipse", "RADV for Xclipse", "1.9.0", null, "didn't start")).toString())!!
        assertNull(kept.tested)
        assertNull(BetaFailure.fromJson(null))
        assertNull(BetaFailure.fromJson("not json"))
    }
}
