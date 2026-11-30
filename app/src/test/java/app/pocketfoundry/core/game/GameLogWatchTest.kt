package app.pocketfoundry.core.game

import app.pocketfoundry.core.game.GameLogWatch.Stop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameLogWatchTest {
    private fun watch() = GameLogWatch(startedAt = 0L)

    @Test fun `once the window opens, a crash is no longer a game that didn't start`() {
        val watch = watch()
        assertNull(watch.read("   1.2 Initialised OpenGL:0 Adreno (TM) 740\n", 1_000))
        assertTrue(watch.windowOpened)
        assertFalse(watch.watchingWindow(1_000))
        assertNull(watch.read(" 300.1 Factorio crashed. Generating symbolized stacktrace.\n", 300_000))
        assertTrue(watch.crashed)
    }

    @Test fun `no window or context, or a crash before them, stops a game that didn't start`() {
        for (line in listOf("Failed to create an application window", "Failed to create OpenGL context")) {
            assertEquals(Stop.NO_WINDOW, watch().read("   2.0 $line\n", 2_000))
        }
        val crashed = watch()
        assertEquals(Stop.NO_WINDOW, crashed.read("   2.0 Factorio crashed. Generating symbolized stacktrace.\n", 2_000))
        assertTrue(crashed.crashed)
    }

    @Test fun `a marker written across two reads is still found`() {
        val watch = watch()
        assertNull(watch.read("   2.0 Failed to create an appli", 2_000))
        assertEquals(Stop.NO_WINDOW, watch.read("cation window\n", 2_250))
    }

    @Test fun `after a minute without a window, the window markers are left to the game`() {
        val watch = watch()
        assertFalse(watch.watchingWindow(60_000))
        assertNull(watch.read("Failed to create OpenGL context\n", 61_000))
    }

    @Test fun `a lost GPU stops the game`() {
        assertEquals(Stop.LOST_GPU, watch().read("MESA: error: zink: DEVICE LOST! (zink_screen.c:2709)\n", 90_000))
    }

    @Test fun `a crash stops the game at its dialog, or once its trace has had time`() {
        val dialog = watch()
        dialog.read("Initialised OpenGL\n", 1_000)
        assertNull(dialog.read("Factorio crashed.\n", 100_000))
        assertEquals(Stop.CRASHED, dialog.read("Unexpected error occurred. Open the folder containing the log file?",
                                               101_000))
        val silent = watch()
        silent.read("Initialised OpenGL\nFactorio crashed.\n", 100_000)
        assertNull(silent.waited(120_000, quitting = false))
        assertEquals(Stop.CRASHED, silent.waited(120_001, quitting = false))
    }

    @Test fun `Factorio quitting from its own menu has ten seconds to exit`() {
        val watch = watch()
        watch.read("Initialised OpenGL\n 600.0 Quitting: user-quit.\n", 600_000)
        assertNull(watch.waited(610_000, quitting = false))
        assertEquals(Stop.QUIT_HUNG, watch.waited(610_001, quitting = false))
        assertNull(watch.waited(610_001, quitting = true))
    }

    @get:Rule val folder = TemporaryFolder()

    @Test fun `the tail reads what was added since, from the start again once the log is new`() {
        val log = folder.newFile("factorio-current.log")
        val tail = LogTail(log)
        log.writeText("one\n")
        assertEquals("one\n", tail.added())
        log.appendText("two\n")
        assertEquals("two\n", tail.added())
        assertEquals("", tail.added())
        log.writeText("3\n")
        assertEquals("3\n", tail.added())
        log.delete()
        assertNull(tail.added())
    }
}
