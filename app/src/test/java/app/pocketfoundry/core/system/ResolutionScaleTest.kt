package app.pocketfoundry.core.system

import org.junit.Assert.assertEquals
import org.junit.Test

class ResolutionScaleTest {
    @Test fun `the default rounds the natural scale`() {
        assertEquals(160, ResolutionScale.default(480))
        assertEquals(187, ResolutionScale.default(560))
        assertEquals(115, ResolutionScale.default(344))
    }

    @Test fun `a default under 115 is native`() {
        assertEquals(100, ResolutionScale.default(343))
        assertEquals(100, ResolutionScale.default(200))
    }

    @Test fun `native, 125 and 150 are offered only 15 or more under the default`() {
        assertEquals(listOf(100, 125, 160, 200, 240, 320), ResolutionScale.options(160))
        assertEquals(listOf(100, 125, 150, 165, 200, 247, 330), ResolutionScale.options(165))
        assertEquals(listOf(100, 115, 172, 200, 230), ResolutionScale.options(115))
    }

    @Test fun `a native default offers only native and its multiples`() {
        assertEquals(listOf(100, 150, 200), ResolutionScale.options(100))
    }

    @Test fun `half is always offered, near the default too`() {
        // A Galaxy S25 Ultra: 3120 x 1440 at 640 dpi, default 213 (1464 x 676), half 1560 x 720 (#103).
        assertEquals(listOf(100, 125, 150, 200, 213, 319, 426), ResolutionScale.options(213))
    }

    @Test fun `half takes the place of one and a half times the default when they're close`() {
        assertEquals(listOf(100, 135, 200, 270), ResolutionScale.options(135))
    }

    @Test fun `whole screen pixels per game pixel are drawn nearest, the rest bilinear`() {
        assertEquals("nearest", ResolutionScale.filtering(100))
        assertEquals("nearest", ResolutionScale.filtering(200))
        assertEquals("bilinear", ResolutionScale.filtering(213))
    }

    @Test fun `with little memory only the native scale is drawn nearest`() {
        assertEquals("nearest", ResolutionScale.filtering(100, lowMemory = true))
        assertEquals("bilinear", ResolutionScale.filtering(200, lowMemory = true))
        assertEquals("bilinear", ResolutionScale.filtering(336, lowMemory = true))
    }

    @Test fun `nearest picks the closest option, the first on a tie`() {
        assertEquals(125, ResolutionScale.nearest(listOf(100, 125, 160), 140))
        assertEquals(100, ResolutionScale.nearest(listOf(100, 150), 125))
        assertEquals(320, ResolutionScale.nearest(listOf(100, 160, 320), 1000))
    }

    @Test fun `the UI scale follows the resolution scale`() {
        assertEquals(1f, ResolutionScale.uiScale(480, 160), 1e-6f)
        assertEquals(0.5f, ResolutionScale.uiScale(480, 320), 1e-6f)
    }

    @Test fun `the UI scale stops at SDL's lowest`() {
        assertEquals(0.25f, ResolutionScale.uiScale(480, 1000), 0f)
    }
}
