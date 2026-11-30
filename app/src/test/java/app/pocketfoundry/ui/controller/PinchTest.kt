package app.pocketfoundry.ui.controller

import org.junit.Assert.assertEquals
import org.junit.Test

class PinchTest {
    @Test fun `a pinch scales by how far the fingers spread from where they started`() {
        val pinch = Pinch()
        pinch.start(100f, 1.2f)
        assertEquals(1.8f, pinch.scaleAt(150f), 0.0001f)
        assertEquals(0.6f, pinch.scaleAt(50f), 0.0001f)
    }

    @Test fun `fingers that started on one spot leave the scale as it was`() {
        val pinch = Pinch()
        pinch.start(0f, 1.3f)
        assertEquals(1.3f, pinch.scaleAt(80f), 0f)
    }
}
