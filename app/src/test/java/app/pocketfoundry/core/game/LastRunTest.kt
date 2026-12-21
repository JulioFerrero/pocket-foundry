package app.pocketfoundry.core.game

import android.app.ApplicationExitInfo.REASON_ANR
import android.app.ApplicationExitInfo.REASON_CRASH_NATIVE
import android.app.ApplicationExitInfo.REASON_LOW_MEMORY
import android.app.ApplicationExitInfo.REASON_OTHER
import android.app.ApplicationExitInfo.REASON_PACKAGE_UPDATED
import android.app.ApplicationExitInfo.REASON_SIGNALED
import android.app.ApplicationExitInfo.REASON_USER_REQUESTED
import app.pocketfoundry.core.game.GameEnding.Stage
import app.pocketfoundry.core.game.LastRun.Exit
import app.pocketfoundry.core.system.Settings.SpriteQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LastRunTest {
    private fun exit(reason: Int, status: Int = 0, description: String? = null, reported: Boolean = true,
                     rssKb: Long = 310 * 1024L) =
        Exit(reason, status, description, rssKb, importance = 125, timestamp = 0L, lowMemoryKillsReported = reported)

    @Test fun `what ended the app, in a sentence for Home and the report`() {
        // Issue 82: the Tab S8 building Fast start's cache.
        assertEquals("The phone ran out of memory loading sprites: Android closed the app.",
                     LastRun.sentence(exit(REASON_LOW_MEMORY), 36, Stage.SPRITES))
        assertEquals("The app crashed in the game.", LastRun.sentence(exit(REASON_CRASH_NATIVE, 11), 36, Stage.PLAYING))
        assertEquals("The app was killed (SIGKILL) while starting.",
                     LastRun.sentence(exit(REASON_SIGNALED, 9), 36, Stage.STARTING))
        assertEquals("The phone ran out of memory before the game started: Android closed the app.",
                     LastRun.sentence(exit(REASON_LOW_MEMORY), 36, null))
    }

    @Test fun `a stop the player asked for, or an update, isn't a failure`() {
        assertNull(LastRun.sentence(exit(REASON_USER_REQUESTED), 36, Stage.PLAYING))
        assertNull(LastRun.sentence(exit(REASON_PACKAGE_UPDATED), 36, Stage.PLAYING))
    }

    @Test fun `without Android's record it says the app closed, and why it can't say more`() {
        assertEquals("The app closed loading sprites (Android 10 doesn't say why).",
                     LastRun.sentence(null, 29, Stage.SPRITES))
        assertEquals("The app closed loading sprites.", LastRun.sentence(null, 36, Stage.SPRITES))
        assertEquals("The phone restarted in the game.", LastRun.sentence(null, 34, Stage.PLAYING, restarted = true))
        assertEquals("the app ended during this game: Android 10 doesn't record why · last memory: game 1 MB",
                     LastRun.line(null, 29, "game 1 MB"))
    }

    @Test fun `screen log gets Android's own words and the last memory read`() {
        assertEquals("the app ended (Android: LOW_MEMORY, \"lmk\"; app 310 MB, importance 125) · " +
                         "last memory: game 3215 MB, phone free 412 MB",
                     LastRun.line(exit(REASON_LOW_MEMORY, description = "lmk"), 36,
                                  "game 3215 MB, phone free 412 MB"))
        // The vivo X200 Ultra's record of a kill -9, which had no memory for the app.
        assertEquals("the app ended (Android: SIGNALED, status 9; importance 125)",
                     LastRun.line(exit(REASON_SIGNALED, 9, rssKb = 0), 36, null))
    }

    @Test fun `a plain kill on a phone that doesn't report memory kills says so`() {
        val line = LastRun.line(exit(REASON_SIGNALED, 9, reported = false), 36, null)
        assertTrue(line, line.endsWith("; this phone doesn't report low-memory kills)"))
        assertTrue(!LastRun.line(exit(REASON_LOW_MEMORY, reported = false), 36, null).contains("doesn't report"))
    }

    private val anr = """
        ----- pid 4321 at 2026-12-01 18:02:11.512 -----
        Cmd line: dev.pocketfoundry

        "main" prio=5 tid=1 Blocked
          | group="main" sCount=1 ucsCount=0 flags=1 obj=0x72b4d2a0 self=0xb400007a1c2c2be0
          | sysTid=4321 nice=-10 cgrp=top-app sched=0/0 handle=0x7b5e8ec4f8
          at com.termux.x11.MainActivity.onTouch(MainActivity.java:812)
          - waiting to lock <0x0a1b2c3d> (a java.lang.Object) held by thread 23
          at android.view.View.dispatchTouchEvent(View.java:15050)

        "Signal Catcher" daemon prio=10 tid=4 Runnable
          native: #00 pc 000000000009fa48  /apex/com.android.runtime/lib64/bionic/libc.so (__ioctl+8)

        "pocketfoundry-screen" prio=5 tid=23 Native
          | held mutexes=
          native: #00 pc 0000000000056b8c  /apex/com.android.runtime/lib64/bionic/libc.so (read+12) (BuildId: 3e0b1d0c8a7f)
          at com.termux.x11.LorieView.nativeDraw(Native method)
          - locked <0x0a1b2c3d> (a java.lang.Object)
        """.trimIndent()

    @Test fun `a stop in answering keeps the main thread and the thread holding its lock`() {
        assertEquals(listOf(
            "\"main\" prio=5 tid=1 Blocked",
            "at com.termux.x11.MainActivity.onTouch(MainActivity.java:812)",
            "- waiting to lock <0x0a1b2c3d> (a java.lang.Object) held by thread 23",
            "at android.view.View.dispatchTouchEvent(View.java:15050)",
            "\"pocketfoundry-screen\" prio=5 tid=23 Native",
            "native: #00 pc 0000000000056b8c  /apex/com.android.runtime/lib64/bionic/libc.so (read+12)",
            "at com.termux.x11.LorieView.nativeDraw(Native method)",
            "- locked <0x0a1b2c3d> (a java.lang.Object)"), LastRun.anrThreads(anr.lineSequence()))
        assertEquals(emptyList<String>(), LastRun.anrThreads("no threads here".lineSequence()))
    }

    @Test fun `the threads go under the screen log's line, for a stop in answering or a native crash`() {
        val traced = Exit(REASON_ANR, 0, null, 0, 100, 0L, true, listOf("\"main\" prio=5 tid=1 Native", "at a.B.c(B.java:1)"))
        assertEquals("\n          the app's threads when it stopped responding:" +
                         "\n          \"main\" prio=5 tid=1 Native\n          at a.B.c(B.java:1)", LastRun.traceLines(traced))
        val crashed = Exit(REASON_CRASH_NATIVE, 6, null, 0, 125, 0L, true, listOf("signal 6 (SIGABRT)", "#00 pc 1  libc.so"))
        assertEquals("\n          where the app crashed:\n          signal 6 (SIGABRT)\n          #00 pc 1  libc.so",
                     LastRun.traceLines(crashed))
        assertEquals("", LastRun.traceLines(exit(REASON_CRASH_NATIVE, 6)))
        assertEquals("", LastRun.traceLines(exit(REASON_LOW_MEMORY)))
        assertEquals("", LastRun.traceLines(null))
    }

    @Test fun `Android closing the app for memory with High sprites lowers them, whenever`() {
        // A Galaxy Tab S9 at 2560x1600, three times.
        assertEquals(SpriteQuality.MEDIUM, LastRun.lowerSprites(exit(REASON_LOW_MEMORY), Stage.SPRITES, SpriteQuality.HIGH))
        assertEquals(SpriteQuality.MEDIUM, LastRun.lowerSprites(exit(REASON_LOW_MEMORY), Stage.PLAYING, SpriteQuality.HIGH))
        assertEquals(SpriteQuality.LOW, LastRun.lowerSprites(exit(REASON_LOW_MEMORY), Stage.SPRITES, SpriteQuality.MEDIUM))
        assertNull(LastRun.lowerSprites(exit(REASON_LOW_MEMORY), Stage.SPRITES, SpriteQuality.LOW))
    }

    @Test fun `closed without a word of memory, it lowers them only while they load`() {
        // A OnePlus Ace 3 Pro's ColorOS, and a Redmi K50i that kept no record.
        assertEquals(SpriteQuality.MEDIUM, LastRun.lowerSprites(exit(REASON_OTHER, description = "[UNKNOWN] o-kill(109)"),
                                                           Stage.SPRITES, SpriteQuality.HIGH))
        assertEquals(SpriteQuality.MEDIUM, LastRun.lowerSprites(null, Stage.TEXTURES, SpriteQuality.HIGH))
        assertNull(LastRun.lowerSprites(exit(REASON_OTHER), Stage.PLAYING, SpriteQuality.HIGH))
        assertNull(LastRun.lowerSprites(exit(REASON_CRASH_NATIVE, 11), Stage.SPRITES, SpriteQuality.HIGH))
    }
}
