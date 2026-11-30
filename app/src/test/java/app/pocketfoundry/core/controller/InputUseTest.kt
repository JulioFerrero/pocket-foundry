package app.pocketfoundry.core.controller

import app.pocketfoundry.core.controller.InputUse.With
import org.junit.Assert.assertEquals
import org.junit.Test

class InputUseTest {
    @Test fun `what a game was played with reads as its counts and the devices, nothing when it was nothing`() {
        val used = InputUse.counted(mapOf(With.SCREEN_CONTROLS to 412, With.GAME_TOUCHES to 88, With.GAMEPAD to 0),
                                    listOf("8BitDo Ultimate 2C Wireless (2dc8:301a)"))
        assertEquals(412, used.getInt("screenControls"))
        assertEquals("screen controls 412 · game touches 88 · with 8BitDo Ultimate 2C Wireless (2dc8:301a)",
                     InputUse.words(used))
        assertEquals("nothing", InputUse.words(InputUse.counted(emptyMap(), emptyList())))
    }
}
