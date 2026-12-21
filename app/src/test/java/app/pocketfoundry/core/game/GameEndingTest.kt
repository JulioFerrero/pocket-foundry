package app.pocketfoundry.core.game

import app.pocketfoundry.core.drivers.Drivers.Outcome
import app.pocketfoundry.core.game.GameEnding.Failure
import app.pocketfoundry.core.game.GameEnding.Played
import app.pocketfoundry.core.game.GameEnding.Stage
import app.pocketfoundry.core.runtime.Program
import app.pocketfoundry.core.system.Settings.SpriteQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GameEndingTest {
    @Test fun `a lost GPU, a crash and Android's kill are the driver's, an exit code alone isn't`() {
        assertEquals(Failure.LOST_GPU, GameEnding.failure(deviceLost = true, signal = "SIGKILL", log = ""))
        assertEquals(Failure.OUT_OF_MEMORY, GameEnding.failure(deviceLost = false, signal = "SIGKILL", log = ""))
        assertEquals(Failure.CRASHED, GameEnding.failure(deviceLost = false, signal = "SIGSEGV", log = ""))
        assertEquals(Failure.CRASHED, GameEnding.failure(deviceLost = false, signal = null, log = "Factorio crashed."))
        // Stopped by the app once its crash dialog came up.
        assertEquals(Failure.CRASHED, GameEnding.failure(deviceLost = false, signal = "SIGKILL", log = "Factorio crashed."))
        assertEquals(null, GameEnding.failure(deviceLost = false, signal = null, log = "Error ModManager.cpp:1560"))
        assertEquals(null, GameEnding.failure(deviceLost = false, signal = "SIGTERM", log = ""))
    }

    @Test fun `how far the game got, by Factorio's log`() {
        assertEquals(Stage.STARTING, GameEnding.stage("   0.234 Video driver: x11"))
        assertEquals(Stage.SPRITES, GameEnding.stage("  14.745 Parallel sprite loader initialized (threads: 4)"))
        // #76: PanVK lost the GPU while Factorio made the atlases' mipmaps.
        assertEquals(Stage.TEXTURES, GameEnding.stage("  77.560 Sprites loaded\n  82.111 Generated mipmaps (3)"))
        assertEquals(Stage.PLAYING, GameEnding.stage("  77.560 Sprites loaded\n  90.0 Factorio initialised"))
    }

    @Test fun `a game quit before it was ready, after a long wait, may have been stuck`() {
        // #93: stuck at loading sprites 50% on an Adreno 618.
        assertEquals("Quit loading sprites, 95 s after the game started.", GameEnding.quitLoading(Stage.SPRITES, 95))
        assertEquals("Quit while starting, 60 s after the game started.", GameEnding.quitLoading(Stage.STARTING, 60))
        assertEquals(null, GameEnding.quitLoading(Stage.SPRITES, 59))
        assertEquals(null, GameEnding.quitLoading(Stage.PLAYING, 600))
    }

    @Test fun `Factorio's own last error says why it stopped by itself, and the headless build gets the import's words`() {
        val mods = """
               0.053 System info: [CPU: arm64, 8 cores, RAM: 7438 MB]
               0.066 Error ModManager.cpp:1786: Failed to load mod "alien-biomes":
               0.152 Error Util.cpp:81: Duplicate mod elevated-rails.
               3.302 Goodbye
            X Error:  GLXBadCurrentWindow
        """.trimIndent()
        assertEquals("Factorio stopped: Duplicate mod elevated-rails.", GameEnding.gameError(mods))
        assertEquals(GameImport.HEADLESS, GameEnding.gameError(
            "Error: This is a headless executable, cannot start in graphical mode (use --start-server).\n"))
        assertNull(GameEnding.gameError("   0.000 Factorio 2.1.24\n   3.302 Goodbye\n"))
        assertTrue(GameEnding.gameError("   1.000 Error Util.cpp:81: " + "x".repeat(300))!!.endsWith("…"))
    }

    @Test fun `out of memory lowers the sprites a step whenever, a lost GPU only while they load`() {
        assertEquals(SpriteQuality.MEDIUM, GameEnding.lowerSprites(SpriteQuality.HIGH, Stage.PLAYING, Failure.OUT_OF_MEMORY))
        assertEquals(SpriteQuality.MEDIUM, GameEnding.lowerSprites(SpriteQuality.HIGH, Stage.SPRITES, Failure.LOST_GPU))
        assertEquals(SpriteQuality.MEDIUM, GameEnding.lowerSprites(SpriteQuality.HIGH, Stage.TEXTURES, Failure.LOST_GPU))
        assertNull(GameEnding.lowerSprites(SpriteQuality.HIGH, Stage.PLAYING, Failure.LOST_GPU))
        assertNull(GameEnding.lowerSprites(SpriteQuality.HIGH, Stage.STARTING, Failure.LOST_GPU))
    }

    @Test fun `Medium goes to Low, and Low, a crash or no failure passes the driver over as before`() {
        // A 3.7 GB Redmi 12C ran out of memory loading Space Age's Medium sprites.
        assertEquals(SpriteQuality.LOW, GameEnding.lowerSprites(SpriteQuality.MEDIUM, Stage.SPRITES, Failure.OUT_OF_MEMORY))
        assertEquals(SpriteQuality.LOW, GameEnding.lowerSprites(SpriteQuality.MEDIUM, Stage.SPRITES, Failure.LOST_GPU))
        assertNull(GameEnding.lowerSprites(SpriteQuality.LOW, Stage.SPRITES, Failure.OUT_OF_MEMORY))
        assertNull(GameEnding.lowerSprites(SpriteQuality.HIGH, Stage.SPRITES, Failure.CRASHED))
        assertNull(GameEnding.lowerSprites(SpriteQuality.HIGH, Stage.SPRITES, null))
    }

    @Test fun `in a sentence, out of memory the phone's`() {
        assertEquals("PanVK-kbase lost the GPU loading textures.",
                     GameEnding.sentence("PanVK-kbase", Failure.LOST_GPU, Stage.TEXTURES))
        assertEquals("The phone ran out of memory loading sprites.",
                     GameEnding.sentence("Zink + Turnip", Failure.OUT_OF_MEMORY, Stage.SPRITES))
        assertEquals("Phone's Vulkan lost the GPU loading sprites. The next game loads Low sprites.",
                     GameEnding.spritesLowered(GameEnding.sentence("Phone's Vulkan", Failure.LOST_GPU, Stage.SPRITES),
                                               SpriteQuality.LOW))
    }

    private val unread = { fail("the log was read"); "" }

    private fun played(status: Int, quit: Boolean = false, testing: Boolean = false, windowOpened: Boolean = true,
                       noWindow: Boolean = false, deviceLost: Boolean = false) =
        Played(Program.Exit(status), quit, testing, windowOpened, noWindow, deviceLost)

    @Test fun `a game the player quit ran, whatever its exit`() {
        for (status in listOf(0, 137)) {
            val verdict = GameEnding.verdict("turnip", played(status, quit = true), SpriteQuality.HIGH, unread)
            assertEquals(Outcome.RAN, verdict.outcome)
            assertNull(verdict.ending.exit)
            assertNull(GameEnding.describe(verdict.ending, "Turnip"))
        }
    }

    @Test fun `a game killed by a signal before its window opened didn't start, without reading the log`() {
        val verdict = GameEnding.verdict("panvk", played(139, windowOpened = false), SpriteQuality.HIGH, unread)
        assertEquals(Outcome.DIDNT_START, verdict.outcome)
        assertTrue(verdict.ending.noWindow)
        assertEquals("PanVK didn't start.", GameEnding.cause(verdict.ending, "PanVK"))
        assertEquals("PanVK didn't start.", GameEnding.describe(verdict.ending, "PanVK"))
    }

    @Test fun `a game that exits by itself before its window opens stopped, and its driver isn't passed over`() {
        val verdict = GameEnding.verdict("panvk", played(1, windowOpened = false), SpriteQuality.HIGH) {
            "   0.066 Error ModManager.cpp:1786: Failed to load mod \"alien-biomes\": duplicate\n"
        }
        assertEquals(Outcome.STOPPED, verdict.outcome)
        assertFalse(verdict.ending.noWindow)
        assertNull(GameEnding.cause(verdict.ending, "PanVK"))
    }

    @Test fun `a lost GPU loading High sprites lowers them and stops on the same driver`() {
        val verdict = GameEnding.verdict("panvk", played(137, deviceLost = true), SpriteQuality.HIGH) {
            "  14.745 Parallel sprite loader initialized (threads: 4)"
        }
        assertEquals(Outcome.STOPPED, verdict.outcome)
        assertEquals(Failure.LOST_GPU, verdict.ending.failure)
        assertEquals(Stage.SPRITES, verdict.ending.stage)
        assertEquals(SpriteQuality.MEDIUM, verdict.ending.spritesLoweredTo)
        assertEquals("PanVK lost the GPU loading sprites.", GameEnding.cause(verdict.ending, "PanVK"))
        assertEquals("PanVK lost the GPU loading sprites. The next game loads Medium sprites.",
                     GameEnding.describe(verdict.ending, "PanVK"))
    }

    @Test fun `a crash in the game fails the driver`() {
        val verdict = GameEnding.verdict("turnip", played(139), SpriteQuality.MEDIUM) {
            "  90.0 Factorio initialised\n 300.1 Factorio crashed. Generating symbolized stacktrace"
        }
        assertEquals(Outcome.FAILED, verdict.outcome)
        assertEquals(Failure.CRASHED, verdict.ending.failure)
        assertNull(verdict.ending.spritesLoweredTo)
        assertEquals("Turnip crashed in the game.", GameEnding.describe(verdict.ending, "Turnip"))
    }

    @Test fun `a crash after the player quit from Factorio's menu is a normal end, not the driver's`() {
        val verdict = GameEnding.verdict("mobileglues", played(139), SpriteQuality.LOW) {
            """
                90.0 Factorio initialised
              3542.493 Quitting: user-quit.
            Pocket Foundry gamepad unplugged
              3544.800 Error CrashHandler.cpp:614: Received SIGSEGV
            Factorio crashed. Generating symbolized stacktrace, please wait ...
              3544.818 Goodbye
            """.trimIndent()
        }
        assertEquals(Outcome.RAN, verdict.outcome)
        assertNull(verdict.ending.failure)
        assertNull(verdict.ending.exit)
        assertNull(GameEnding.describe(verdict.ending, "Phone's OpenGL ES"))
        val signalled = GameEnding.verdict("mobileglues", played(139), SpriteQuality.LOW) {
            "  561.734 Received SIGHUP, shutting down\n  561.738 Quitting: signal.\n  565.583 Goodbye\n"
        }
        assertEquals(Outcome.RAN, signalled.outcome)
    }

    @Test fun `a crash before Factorio quits, or an exit code after it, is still told`() {
        val crashed = GameEnding.verdict("mobileglues", played(139), SpriteQuality.LOW) {
            "  90.0 Factorio initialised\n 300.1 Factorio crashed. Generating symbolized stacktrace\n 301.0 Quitting: crash.\n"
        }
        assertEquals(Outcome.FAILED, crashed.outcome)
        val error = GameEnding.verdict("turnip", played(1), SpriteQuality.HIGH) {
            "   0.152 Error Util.cpp:81: Duplicate mod elevated-rails.\n   0.2 Quitting: error.\n"
        }
        assertEquals(Outcome.STOPPED, error.outcome)
        assertEquals("Factorio stopped: Duplicate mod elevated-rails.", GameEnding.describe(error.ending, "Turnip"))
    }

    @Test fun `Factorio stopping by itself is the game's doing, not the driver's`() {
        val verdict = GameEnding.verdict("turnip", played(1), SpriteQuality.HIGH) {
            "   0.152 Error Util.cpp:81: Duplicate mod elevated-rails.\n"
        }
        assertEquals(Outcome.STOPPED, verdict.outcome)
        assertNull(verdict.ending.failure)
        assertNull(GameEnding.cause(verdict.ending, "Turnip"))
        assertEquals("Factorio stopped: Duplicate mod elevated-rails.", GameEnding.describe(verdict.ending, "Turnip"))
        val unknown = GameEnding.verdict("turnip", played(1), SpriteQuality.HIGH) { "" }
        assertEquals("Factorio stopped unexpectedly (1).", GameEnding.describe(unknown.ending, "Turnip"))
    }

    @Test fun `a test program's ending isn't kept against the driver`() {
        assertNull(GameEnding.verdict("turnip", played(139, testing = true), SpriteQuality.HIGH) { "" }.outcome)
    }

    @Test fun `what Android said when it closed the app is the whole story`() {
        val closed = GameEnding.Ending("turnip", null, false, closedBy = "The app crashed in the game.")
        assertEquals("The app crashed in the game.", GameEnding.describe(closed, "Turnip"))
        assertNull(GameEnding.advice(closed, "PanVK") { "MobileGlues" })
    }

    @Test fun `Home says what the next game plays on, or what to try`() {
        val failed = GameEnding.verdict("panvk", played(139), SpriteQuality.LOW) { "Factorio crashed" }.ending
        assertEquals("Next game: Turnip.", GameEnding.advice(failed, "Turnip") { fail(); null })
        assertEquals("Try MobileGlues: Settings -> Driver.", GameEnding.advice(failed, null) { "MobileGlues" })
        assertEquals("See Logs.", GameEnding.advice(failed, null) { null })
        val unstarted = GameEnding.verdict("panvk", played(139, windowOpened = false), SpriteQuality.LOW, unread).ending
        assertEquals("See Logs.", GameEnding.advice(unstarted, null) { fail(); null })
    }

    @Test fun `lowered sprites and Factorio's own errors need no advice`() {
        val lowered = GameEnding.verdict("panvk", played(137), SpriteQuality.HIGH) { "" }.ending
        assertEquals(SpriteQuality.MEDIUM, lowered.spritesLoweredTo)
        assertNull(GameEnding.advice(lowered, "Turnip") { "MobileGlues" })
        val error = GameEnding.verdict("panvk", played(1), SpriteQuality.HIGH) { "Error Util.cpp:81: Duplicate mod" }.ending
        assertNull(GameEnding.advice(error, "Turnip") { "MobileGlues" })
    }
}
