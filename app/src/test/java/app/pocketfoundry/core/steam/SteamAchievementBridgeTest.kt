package app.pocketfoundry.core.steam

import app.pocketfoundry.core.system.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SteamAchievementBridgeTest {
    private fun encodeUnlockBody(id: String): ByteArray {
        val idBytes = id.toByteArray(Charsets.UTF_8)
        return ByteArray(1 + idBytes.size).apply {
            this[0] = SteamAchievementBridge.EVENT_UNLOCK.toByte()
            System.arraycopy(idBytes, 0, this, 1, idBytes.size)
        }
    }

    private fun frame(body: ByteArray): ByteArray = ByteArray(2 + body.size).apply {
        this[0] = (body.size and 0xFF).toByte()
        this[1] = ((body.size ushr 8) and 0xFF).toByte()
        System.arraycopy(body, 0, this, 2, body.size)
    }

    private fun rawFrameWithLength(len: Int, body: ByteArray = byteArrayOf()): ByteArray =
        byteArrayOf((len and 0xFF).toByte(), ((len ushr 8) and 0xFF).toByte()) + body

    @Test fun `parseFrame accepts valid unlock frames and rejects malformed ones`() {
        assertEquals("getting-on-track", SteamAchievementBridge.parseFrame(encodeUnlockBody("getting-on-track")))
        assertEquals("ach_1.2-beta", SteamAchievementBridge.parseFrame(encodeUnlockBody("ach_1.2-beta")))
        assertEquals("a".repeat(128), SteamAchievementBridge.parseFrame(encodeUnlockBody("a".repeat(128))))

        assertNull(SteamAchievementBridge.parseFrame(byteArrayOf()))
        assertNull(SteamAchievementBridge.parseFrame(byteArrayOf(SteamAchievementBridge.EVENT_UNLOCK.toByte())))
        assertNull(SteamAchievementBridge.parseFrame(encodeUnlockBody("")))
        assertNull(SteamAchievementBridge.parseFrame(encodeUnlockBody("two words")))
        assertNull(SteamAchievementBridge.parseFrame(encodeUnlockBody("bad\tid")))
        assertNull(SteamAchievementBridge.parseFrame(encodeUnlockBody("bad!id")))
        assertNull(SteamAchievementBridge.parseFrame(encodeUnlockBody("a".repeat(129))))
        assertNull(SteamAchievementBridge.parseFrame(byteArrayOf(2, 'a'.code.toByte())))
        assertNull(SteamAchievementBridge.parseFrame(byteArrayOf(9, 'a'.code.toByte())))
    }

    @Test fun `readFrame handles clean EOF, multiple frames, truncation, and invalid lengths`() {
        assertNull(SteamAchievementBridge.readFrame(ByteArrayInputStream(byteArrayOf())))

        val first = encodeUnlockBody("getting-on-track")
        val second = encodeUnlockBody("lazy-bastard")
        val stream = ByteArrayInputStream(frame(first) + frame(second))
        assertEquals(first.toList(), SteamAchievementBridge.readFrame(stream)?.toList())
        assertEquals(second.toList(), SteamAchievementBridge.readFrame(stream)?.toList())
        assertNull(SteamAchievementBridge.readFrame(stream))

        try {
            SteamAchievementBridge.readFrame(ByteArrayInputStream(byteArrayOf(5)))
            fail("Expected EOFException for truncated header")
        } catch (_: EOFException) {
        }

        try {
            SteamAchievementBridge.readFrame(ByteArrayInputStream(rawFrameWithLength(10, byteArrayOf(1, 2, 3))))
            fail("Expected EOFException for truncated body")
        } catch (_: EOFException) {
        }

        for (badLen in listOf(0, 1, SteamAchievementBridge.MAX_BODY_LEN + 1)) {
            try {
                SteamAchievementBridge.readFrame(ByteArrayInputStream(rawFrameWithLength(badLen)))
                fail("Expected IOException for invalid length $badLen")
            } catch (_: IOException) {
            }
        }
    }

    @Test fun `environment enables preload only when toggle is on and library exists`() {
        val root = Files.createTempDirectory("pf-steam-env").toFile()
        try {
            val paths = Paths(File(root, "files"), File(root, "lib"))
            assertEquals(emptyMap<String, String>(), SteamAchievementBridge.environment(paths, enabled = false))
            assertEquals(emptyMap<String, String>(), SteamAchievementBridge.environment(paths, enabled = true))

            paths.steamAchievements.parentFile!!.mkdirs()
            paths.steamAchievements.writeBytes(byteArrayOf(1))
            assertEquals(emptyMap<String, String>(), SteamAchievementBridge.environment(paths, enabled = false))
            assertEquals(
                mapOf(
                    "LD_PRELOAD" to paths.steamAchievements.path,
                    SteamAchievementBridge.SOCKET_ENV to paths.steamSocket.path,
                ),
                SteamAchievementBridge.environment(paths, enabled = true),
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun `onFrame respects enabled toggle, deduplicates unlocks, and logs queued unlocks`() {
        val root = Files.createTempDirectory("pf-steam-frame").toFile()
        try {
            val paths = Paths(File(root, "files"), File(root, "lib"))
            var flushes = 0
            val logs = ArrayList<String>()

            assertFalse(
                SteamAchievementBridge.onFrame(
                    encodeUnlockBody("getting-on-track"),
                    paths,
                    enabled = false,
                    logs::add,
                ) { flushes++ }
            )
            assertTrue(AchievementQueue.read(paths.achievementsQueue).isEmpty())
            assertEquals(0, flushes)

            assertTrue(
                SteamAchievementBridge.onFrame(
                    encodeUnlockBody("getting-on-track"),
                    paths,
                    enabled = true,
                    logs::add,
                ) { flushes++ }
            )
            // Duplicate unlock already in queue does not log or re-schedule a flush.
            assertFalse(
                SteamAchievementBridge.onFrame(
                    encodeUnlockBody("getting-on-track"),
                    paths,
                    enabled = true,
                    logs::add,
                ) { flushes++ }
            )
            assertTrue(
                SteamAchievementBridge.onFrame(
                    encodeUnlockBody("steam-all-the-way"),
                    paths,
                    enabled = true,
                    logs::add,
                ) { flushes++ }
            )
            assertEquals(listOf("getting-on-track", "steam-all-the-way"), AchievementQueue.read(paths.achievementsQueue))
            assertEquals(2, flushes)
            assertEquals(
                listOf(
                    "Steam achievements: queued getting-on-track",
                    "Steam achievements: queued steam-all-the-way",
                ),
                logs,
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun `scheduleWith tracks generations and cancelPending clears scheduled work`() {
        try {
            val firstRan = AtomicInteger(0)
            val secondRan = CountDownLatch(1)
            val gen1 = SteamAchievementBridge.scheduleWith({ firstRan.incrementAndGet() }, delayMs = 2_000)
            assertTrue(SteamAchievementBridge.pendingScheduled())

            val gen2 = SteamAchievementBridge.scheduleWith({ secondRan.countDown() }, delayMs = 10)
            assertTrue(gen2 > gen1)
            assertTrue(secondRan.await(2, TimeUnit.SECONDS))
            assertEquals(0, firstRan.get())
            assertFalse(SteamAchievementBridge.pendingScheduled())

            // Deterministic test: block the flush executor thread, queue a stale task, cancelPending() while queued,
            // then unblock the executor and verify the stale task never runs.
            val blockerEntered = CountDownLatch(1)
            val releaseBlocker = CountDownLatch(1)
            val staleRan = AtomicInteger(0)
            val sentinelRan = CountDownLatch(1)
            SteamAchievementBridge.scheduleWith({
                blockerEntered.countDown()
                releaseBlocker.await(2, TimeUnit.SECONDS)
            }, delayMs = 0)
            assertTrue(blockerEntered.await(2, TimeUnit.SECONDS))

            SteamAchievementBridge.scheduleWith({ staleRan.incrementAndGet() }, delayMs = 0)
            assertTrue(SteamAchievementBridge.pendingScheduled())
            Thread.sleep(30) // Allow the stale task to reach the executor queue behind the blocker.
            SteamAchievementBridge.cancelPending()
            assertFalse(SteamAchievementBridge.pendingScheduled())
            releaseBlocker.countDown()

            // Schedule a later sentinel task on the same single-thread executor to flush the queue deterministically.
            SteamAchievementBridge.scheduleWith({ sentinelRan.countDown() }, delayMs = 0)
            assertTrue(sentinelRan.await(2, TimeUnit.SECONDS))
            assertEquals(0, staleRan.get())
        } finally {
            SteamAchievementBridge.cancelPending()
        }
    }

    @Test fun `flushLive arms cooldown on warning outcomes, reschedules during cooldown, handles refusal and sync deferral, and stopWithin drains ingest first`() {
        val dir = Files.createTempDirectory("pf-steam-live").toFile()
        try {
            SteamAchievementBridge.cancelPending()
            val queue = File(dir, "pocketfoundry-achievements.queue")
            AchievementQueue.enqueue(queue, "getting-on-track")
            val account = SteamState.Account("alice", "tok-1")
            var nowMs = 10_000L
            val reschedules = ArrayList<Long>()
            val screenLogs = ArrayList<String>()
            var flushCalls = 0

            // 1. Steam-level warning-only Outcome arms FAILURE_COOLDOWN_MS even if another event schedules while in flight.
            val gen1 = SteamAchievementBridge.currentGeneration()
            SteamAchievementBridge.flushLive(
                gen = gen1,
                queueFile = queue,
                account = account,
                enabled = { true },
                clockMs = { nowMs },
                isSyncRunning = { false },
                runFlush = { _, _ ->
                    flushCalls++
                    // Simulate another achievement/stat arriving while the network flush is in flight.
                    SteamAchievementBridge.scheduleWith({ }, delayMs = 60_000)
                    AchievementSync.Outcome(emptyList(), warning = "Couldn't check Steam achievements (Busy).")
                },
                onOutcome = {},
                onReschedule = { _, delayMs -> reschedules += delayMs },
                onResumeDeferred = {},
                onScreenLog = screenLogs::add,
                log = { _, _, _ -> },
            )
            assertEquals(1, flushCalls)
            assertTrue(reschedules.isEmpty())

            // 2. Event arriving 5s into the 30s cooldown does NOT hit Steam, and reschedules for remaining 25s.
            nowMs += 5_000L
            val genAfterInFlightSchedule = SteamAchievementBridge.currentGeneration()
            SteamAchievementBridge.flushLive(
                gen = genAfterInFlightSchedule,
                queueFile = queue,
                account = account,
                enabled = { true },
                clockMs = { nowMs },
                isSyncRunning = { false },
                runFlush = { _, _ ->
                    flushCalls++
                    AchievementSync.Outcome(listOf("Getting on track"))
                },
                onOutcome = {},
                onReschedule = { expectedGen, delayMs ->
                    reschedules += delayMs
                    assertNotNull(SteamAchievementBridge.scheduleIfCurrent(expectedGen, { }, delayMs = 60_000))
                },
                onResumeDeferred = {},
                onScreenLog = screenLogs::add,
                log = { _, _, _ -> },
            )
            assertEquals(1, flushCalls)
            assertEquals(listOf(25_000L), reschedules)

            // 3. After cooldown expires, flush runs and SteamRefused(again=true) marks token refused once without rescheduling.
            nowMs += 25_000L
            val genAfterCooldownSchedule = SteamAchievementBridge.currentGeneration()
            repeat(2) {
                SteamAchievementBridge.flushLive(
                    gen = genAfterCooldownSchedule,
                    queueFile = queue,
                    account = account,
                    enabled = { true },
                    clockMs = { nowMs },
                    isSyncRunning = { false },
                    runFlush = { _, _ ->
                        flushCalls++
                        throw SteamRefused(`in`.dragonbra.javasteam.enums.EResult.InvalidPassword)
                    },
                    onOutcome = {},
                    onReschedule = { _, delayMs -> reschedules += delayMs },
                    onResumeDeferred = {},
                    onScreenLog = screenLogs::add,
                    log = { _, _, _ -> },
                )
            }
            assertEquals(2, flushCalls)
            assertEquals(listOf("Steam achievements waiting: sign in to Steam again"), screenLogs)
            assertEquals(listOf(25_000L), reschedules)

            // 4. scheduleIfCurrent refuses to schedule once cancelPending() advances generation.
            val staleGen = SteamAchievementBridge.currentGeneration()
            SteamAchievementBridge.cancelPending()
            assertNull(SteamAchievementBridge.scheduleIfCurrent(staleGen, { }, delayMs = 1_000))
            assertFalse(SteamAchievementBridge.pendingScheduled())

            // 5. Deferral while SteamSync.running sets deferred flag cleanly.
            val gen2 = SteamAchievementBridge.currentGeneration()
            SteamAchievementBridge.flushLive(
                gen = gen2,
                queueFile = queue,
                account = account,
                enabled = { true },
                clockMs = { nowMs },
                isSyncRunning = { true },
                runFlush = { _, _ ->
                    flushCalls++
                    AchievementSync.Outcome(emptyList())
                },
                onOutcome = {},
                onReschedule = { _, delayMs -> reschedules += delayMs },
                onResumeDeferred = {},
                onScreenLog = screenLogs::add,
                log = { _, _, _ -> },
            )
            assertEquals(2, flushCalls)
            assertTrue(SteamAchievementBridge.consumeDeferred())
            assertFalse(SteamAchievementBridge.consumeDeferred())

            // 6. cancelPending() during an active flush prevents its catch block from arming stale cooldown.
            val gen3 = SteamAchievementBridge.currentGeneration()
            SteamAchievementBridge.flushLive(
                gen = gen3,
                queueFile = queue,
                account = account,
                enabled = { true },
                clockMs = { nowMs },
                isSyncRunning = { false },
                runFlush = { _, _ ->
                    SteamAchievementBridge.cancelPending()
                    throw IOException("aborted by cancel")
                },
                onOutcome = {},
                onReschedule = { _, delayMs -> reschedules += delayMs },
                onResumeDeferred = {},
                onScreenLog = screenLogs::add,
                log = { _, _, _ -> },
            )
            val gen4 = SteamAchievementBridge.currentGeneration()
            SteamAchievementBridge.flushLive(
                gen = gen4,
                queueFile = queue,
                account = account,
                enabled = { true },
                clockMs = { nowMs },
                isSyncRunning = { false },
                runFlush = { _, _ ->
                    flushCalls++
                    AchievementSync.Outcome(listOf("Getting on track"))
                },
                onOutcome = {},
                onReschedule = { _, delayMs -> reschedules += delayMs },
                onResumeDeferred = {},
                onScreenLog = screenLogs::add,
                log = { _, _, _ -> },
            )
            assertEquals(3, flushCalls)

            // 7. stopWithin waits for any active onFrame before cancelLocked so an in-flight frame cannot leave a pending flush.
            val ingestStarted = CountDownLatch(1)
            val releaseIngest = CountDownLatch(1)
            val ingester = Thread {
                SteamAchievementBridge.runUnderIngestLockForTest {
                    ingestStarted.countDown()
                    releaseIngest.await(2, TimeUnit.SECONDS)
                    SteamAchievementBridge.scheduleWith({ }, delayMs = 5_000)
                }
            }.apply { start() }
            assertTrue(ingestStarted.await(2, TimeUnit.SECONDS))
            val stopper = Thread { SteamAchievementBridge.stopWithin(2_000) }.apply { start() }
            Thread.sleep(20)
            releaseIngest.countDown()
            ingester.join(2_000)
            stopper.join(2_000)
            assertFalse(ingester.isAlive)
            assertFalse(stopper.isAlive)
            assertFalse(SteamAchievementBridge.pendingScheduled())
        } finally {
            SteamAchievementBridge.cancelPending()
            dir.deleteRecursively()
        }
    }
}
