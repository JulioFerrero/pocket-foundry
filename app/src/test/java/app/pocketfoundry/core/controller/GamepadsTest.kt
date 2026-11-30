package app.pocketfoundry.core.controller

import app.pocketfoundry.core.controller.Gamepads.Companion.triggerValue
import app.pocketfoundry.core.controller.PadAxis.LEFT_TRIGGER
import app.pocketfoundry.core.controller.PadAxis.RIGHT_TRIGGER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GamepadsTest {
    @Test fun `each analog trigger drives the trigger its key is mapped to`() {
        assertEquals(0.3f, triggerValue(LEFT_TRIGGER, 0.3f, LEFT_TRIGGER, 0.9f, RIGHT_TRIGGER))
        assertEquals(0.9f, triggerValue(RIGHT_TRIGGER, 0.3f, LEFT_TRIGGER, 0.9f, RIGHT_TRIGGER))
    }

    @Test fun `a swapped pair drives the other triggers`() {
        assertEquals(0.9f, triggerValue(LEFT_TRIGGER, 0.3f, RIGHT_TRIGGER, 0.9f, LEFT_TRIGGER))
        assertEquals(0.3f, triggerValue(RIGHT_TRIGGER, 0.3f, RIGHT_TRIGGER, 0.9f, LEFT_TRIGGER))
    }

    @Test fun `both on one trigger, the further pulled wins, and the other is left alone`() {
        assertEquals(0.9f, triggerValue(RIGHT_TRIGGER, 0.3f, RIGHT_TRIGGER, 0.9f, RIGHT_TRIGGER))
        assertNull(triggerValue(LEFT_TRIGGER, 0.3f, RIGHT_TRIGGER, 0.9f, RIGHT_TRIGGER))
    }

    @Test fun `a trigger mapped to a button drives no trigger axis`() {
        assertNull(triggerValue(LEFT_TRIGGER, 1f, null, 0f, RIGHT_TRIGGER))
    }
}
