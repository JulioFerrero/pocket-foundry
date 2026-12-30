package app.pocketfoundry.core.steam

import app.pocketfoundry.core.steam.CloudSaves.FACTORIO
import app.pocketfoundry.core.system.Cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamPresenceTest {
    private class FakeLink : PresenceController.Link {
        val played = ArrayList<Int>()
        var closed: Boolean? = null

        override fun showPlaying(appId: Int) {
            played += appId
        }

        override fun close(clearGame: Boolean) {
            closed = clearGame
        }
    }

    private class FakeScheduler : PresenceController.Scheduler {
        private val scheduled = ArrayList<Pair<Long, () -> Unit>>()
        private val cancelled = HashSet<Int>()

        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            val id = scheduled.size
            scheduled += delayMs to task
            return { cancelled += id }
        }

        override fun runAsync(task: () -> Unit) {
            task()
        }

        fun firePending() {
            val pending = scheduled.mapIndexedNotNull { index, pair ->
                if (index in cancelled) null else index to pair.second
            }
            pending.forEach { (index, task) ->
                cancelled += index
                task()
            }
        }

        fun lastDelay(): Long? = scheduled.lastOrNull()?.first
    }

    @Test fun `shows Factorio when enabled and signed in, and clears it on stop`() {
        val scheduler = FakeScheduler()
        val link = FakeLink()
        var connects = 0
        val controller = PresenceController(
            enabled = { true },
            hasAccount = { true },
            scheduler = scheduler,
            pauseClearMs = 300_000L,
            connect = { _, _ ->
                connects++
                link
            },
        )
        controller.start()
        assertEquals(1, connects)
        assertEquals(listOf(FACTORIO), link.played)
        controller.stop()
        assertEquals(true, link.closed)
    }

    @Test fun `says goodbye before the connection closes`() {
        for (end in listOf("quit", "long pause", "setting off")) {
            val scheduler = FakeScheduler()
            val log = ArrayList<String>()
            val controller = PresenceController(
                enabled = { true },
                hasAccount = { true },
                scheduler = scheduler,
                connect = { cancel, _ ->
                    cancel.onAsk { log += "connection cut" }
                    object : PresenceController.Link {
                        override fun showPlaying(appId: Int) {}
                        override fun close(clearGame: Boolean) { log += "goodbye, clear=$clearGame" }
                    }
                },
            )
            controller.start()
            when (end) {
                "quit" -> controller.stop()
                "long pause" -> { controller.pause(); scheduler.firePending() }
                else -> controller.onSettingChanged(false)
            }
            assertEquals(end, listOf("goodbye, clear=true"), log)
        }
    }

    @Test fun `quitting while it still connects cuts the attempt`() {
        val waiting = ArrayList<() -> Unit>()
        val scheduler = object : PresenceController.Scheduler {
            override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit = {}
            override fun runAsync(task: () -> Unit) { waiting += task }
        }
        var asked: Cancel? = null
        val link = FakeLink()
        lateinit var controller: PresenceController
        controller = PresenceController(
            enabled = { true },
            hasAccount = { true },
            scheduler = scheduler,
            connect = { cancel, _ ->
                asked = cancel
                controller.stop()
                link
            },
        )
        controller.start()
        waiting.removeAt(0)()
        assertEquals(true, asked?.asked)
        assertEquals(emptyList<Int>(), link.played)
        assertEquals(false, link.closed)
    }

    @Test fun `comes back after a drop or a failed start, waiting longer each time`() {
        val scheduler = FakeScheduler()
        val links = ArrayList<FakeLink>()
        var events: PresenceController.Events? = null
        var online = false
        var connects = 0
        val controller = PresenceController(
            enabled = { true },
            hasAccount = { true },
            scheduler = scheduler,
            retryMs = listOf(10L, 20L, 30L),
            connect = { _, callbacks ->
                connects++
                events = callbacks
                if (online) FakeLink().also { links += it } else null
            },
        )
        controller.start()
        assertEquals(10L, scheduler.lastDelay())
        scheduler.firePending()
        assertEquals(20L, scheduler.lastDelay())
        online = true
        scheduler.firePending()
        assertEquals(3, connects)
        assertEquals(listOf(FACTORIO), links.single().played)

        events!!.onDisconnected("network")
        assertEquals(false, links[0].closed)
        assertEquals(30L, scheduler.lastDelay())
        scheduler.firePending()
        assertEquals(listOf(FACTORIO), links[1].played)

        events!!.onDisconnected("network")
        assertEquals(30L, scheduler.lastDelay())
        controller.stop()
        scheduler.firePending()
        assertEquals(4, connects)
    }

    @Test fun `doesn't come back while another device plays or after signing out`() {
        val scheduler = FakeScheduler()
        var events: PresenceController.Events? = null
        var signedIn = true
        var connects = 0
        val controller = PresenceController(
            enabled = { true },
            hasAccount = { signedIn },
            scheduler = scheduler,
            connect = { _, callbacks ->
                connects++
                events = callbacks
                FakeLink()
            },
        )
        controller.start()
        events!!.onPlayingSessionState(true)
        events!!.onDisconnected("after")
        scheduler.firePending()
        assertEquals(1, connects)

        controller.start()
        assertEquals(2, connects)
        signedIn = false
        events!!.onDisconnected("signed out")
        scheduler.firePending()
        assertEquals(2, connects)
    }

    @Test fun `does not connect when disabled or signed out`() {
        var enabled = false
        var signedIn = true
        var connects = 0
        val controller = PresenceController(
            enabled = { enabled },
            hasAccount = { signedIn },
            scheduler = FakeScheduler(),
            connect = { _, _ ->
                connects++
                FakeLink()
            },
        )
        controller.start()
        assertEquals(0, connects)

        enabled = true
        signedIn = false
        controller.resume()
        assertEquals(0, connects)
    }

    @Test fun `keeps status during a short pause and cancels the timeout on resume`() {
        val scheduler = FakeScheduler()
        val link = FakeLink()
        var connects = 0
        val controller = PresenceController(
            enabled = { true },
            hasAccount = { true },
            scheduler = scheduler,
            pauseClearMs = 300_000L,
            connect = { _, _ ->
                connects++
                link
            },
        )
        controller.start()
        controller.pause()
        assertEquals(300_000L, scheduler.lastDelay())
        controller.resume()
        scheduler.firePending()
        assertEquals(1, connects)
        assertEquals(null, link.closed)
    }

    @Test fun `clears status after pause timeout and reconnects on resume`() {
        val scheduler = FakeScheduler()
        val links = ArrayList<FakeLink>()
        val controller = PresenceController(
            enabled = { true },
            hasAccount = { true },
            scheduler = scheduler,
            pauseClearMs = 300_000L,
            connect = { _, _ -> FakeLink().also { links += it } },
        )
        controller.start()
        assertEquals(1, links.size)
        controller.pause()
        scheduler.firePending()
        assertEquals(true, links[0].closed)

        controller.resume()
        assertEquals(2, links.size)
        assertEquals(listOf(FACTORIO), links[1].played)
    }

    @Test fun `never sends clearGame when another client blocks playing`() {
        val scheduler = FakeScheduler()
        val link = FakeLink()
        var events: PresenceController.Events? = null
        var connects = 0
        val controller = PresenceController(
            enabled = { true },
            hasAccount = { true },
            scheduler = scheduler,
            pauseClearMs = 300_000L,
            connect = { _, cb ->
                connects++
                events = cb
                link
            },
        )
        controller.start()
        events!!.onPlayingSessionState(blocked = true)
        assertEquals(false, link.closed)

        // Brief resume should not fight the PC session.
        controller.pause()
        controller.resume()
        assertEquals(1, connects)

        // After the long pause timeout clears blocked state, resume may check again.
        controller.pause()
        scheduler.firePending()
        controller.resume()
        assertEquals(2, connects)
    }

    @Test fun `disconnect closes without sending ClientGamesPlayed`() {
        val scheduler = FakeScheduler()
        val link = FakeLink()
        var events: PresenceController.Events? = null
        val controller = PresenceController(
            enabled = { true },
            hasAccount = { true },
            scheduler = scheduler,
            connect = { _, cb ->
                events = cb
                link
            },
        )
        controller.start()
        events!!.onDisconnected("dropped")
        assertEquals(false, link.closed)
    }

    @Test fun `stop cancels an in-flight connect`() {
        var cancelSeen: Cancel? = null
        val link = FakeLink()
        lateinit var pending: () -> Unit
        val scheduler = object : PresenceController.Scheduler {
            override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit = {}
            override fun runAsync(task: () -> Unit) { pending = task }
        }
        val controller = PresenceController(
            enabled = { true },
            hasAccount = { true },
            scheduler = scheduler,
            connect = { cancel, _ ->
                cancelSeen = cancel
                link
            },
        )
        controller.start()
        controller.stop()
        pending()
        assertTrue(cancelSeen!!.asked)
        assertTrue(link.played.isEmpty())
        assertEquals(false, link.closed)
    }

    @Test fun `turning the setting off clears an active session and turning it on starts one`() {
        var enabled = true
        val links = ArrayList<FakeLink>()
        val controller = PresenceController(
            enabled = { enabled },
            hasAccount = { true },
            scheduler = FakeScheduler(),
            connect = { _, _ -> FakeLink().also { links += it } },
        )
        controller.start()
        assertEquals(1, links.size)
        enabled = false
        controller.onSettingChanged(false)
        assertEquals(true, links[0].closed)
        assertFalse(links[0].played.isEmpty())

        enabled = true
        controller.onSettingChanged(true)
        assertEquals(2, links.size)
        assertEquals(listOf(FACTORIO), links[1].played)
    }

    @Test fun `pause timeout still clears blocked state when generation changes during pause`() {
        val scheduler = FakeScheduler()
        var events: PresenceController.Events? = null
        val links = ArrayList<FakeLink>()
        val controller = PresenceController(
            enabled = { true },
            hasAccount = { true },
            scheduler = scheduler,
            pauseClearMs = 300_000L,
            connect = { _, cb ->
                events = cb
                FakeLink().also { links += it }
            },
        )
        controller.start()
        controller.pause()
        // PC starts playing right after the phone pauses, bumping generation.
        events!!.onPlayingSessionState(blocked = true)
        assertEquals(false, links[0].closed)

        scheduler.firePending()
        controller.resume()
        assertEquals(2, links.size)
        assertEquals(listOf(FACTORIO), links[1].played)
    }

    @Test fun `stale pause timeout does not clear a newer pause`() {
        val scheduled = ArrayList<() -> Unit>()
        val links = ArrayList<FakeLink>()
        val scheduler = object : PresenceController.Scheduler {
            override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
                scheduled += task
                return {}
            }
            override fun runAsync(task: () -> Unit) = task()
        }
        val controller = PresenceController(
            enabled = { true },
            hasAccount = { true },
            scheduler = scheduler,
            connect = { _, _ -> FakeLink().also { links += it } },
        )
        controller.start()
        controller.pause()
        controller.resume()
        controller.pause()
        // Even if the first timer still fires despite cancel(), it must not tear down the second pause.
        scheduled[0]()
        assertEquals(null, links[0].closed)
        scheduled[1]()
        assertEquals(true, links[0].closed)
    }
}
