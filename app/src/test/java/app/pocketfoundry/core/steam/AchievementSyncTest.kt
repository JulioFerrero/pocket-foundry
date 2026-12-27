package app.pocketfoundry.core.steam

import app.pocketfoundry.core.system.Cancel
import `in`.dragonbra.javasteam.base.PacketClientMsgProtobuf
import `in`.dragonbra.javasteam.enums.EMsg
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.handlers.steamuserstats.AchievementBlocks
import `in`.dragonbra.javasteam.steam.handlers.steamuserstats.Stats
import `in`.dragonbra.javasteam.types.KeyValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AchievementSyncTest {
    private fun achievementBit(
        bitIndex: Int,
        name: String,
        displayName: String? = null,
        displayChildren: List<Pair<String, String>>? = null,
    ): KeyValue = KeyValue("$bitIndex").apply {
        children += KeyValue("bit", bitIndex.toString())
        children += KeyValue("name", name)
        if (displayName != null || displayChildren != null) {
            children += KeyValue("display").apply {
                children += if (displayChildren != null) {
                    KeyValue("name").apply {
                        for ((lang, text) in displayChildren) {
                            children += KeyValue(lang, text)
                        }
                    }
                } else {
                    KeyValue("name", displayName!!)
                }
            }
        }
    }

    private fun schema(): KeyValue = KeyValue("427520").apply {
        children += KeyValue("stats").apply {
            children += KeyValue("-1").apply {
                children += KeyValue("bits").apply {
                    children += achievementBit(0, "invalid-neg", displayChildren = listOf("english" to "Invalid"))
                }
            }
            children += KeyValue("0").apply {
                children += KeyValue("bits").apply {
                    children += achievementBit(0, "zero-block", displayName = "Zero block")
                    children += achievementBit(31, "top-bit", displayChildren = listOf("german" to "Oberstes Bit"))
                }
            }
            children += KeyValue("1").apply {
                children += KeyValue("bits").apply {
                    children += achievementBit(
                        0,
                        "getting-on-track",
                        displayChildren = listOf("english" to "Getting on track"),
                    )
                    children += achievementBit(
                        3,
                        "lazy-bastard",
                        displayChildren = listOf("english" to "Lazy bastard"),
                    )
                }
            }
            children += KeyValue("2").apply {
                children += KeyValue("bits").apply {
                    children += achievementBit(
                        1,
                        "steam-all-the-way",
                        displayChildren = listOf("english" to "Steam all the way"),
                    )
                }
            }
        }
    }

    @Test fun `AchievementQueue enqueues, deduplicates, removes, clears part, and preserves unreadable paths`() {
        val dir = Files.createTempDirectory("pf-ach-q").toFile()
        try {
            val queue = File(dir, "pocketfoundry-achievements.queue")
            assertTrue(AchievementQueue.read(queue).isEmpty())

            assertTrue(AchievementQueue.enqueue(queue, "getting-on-track"))
            assertFalse(AchievementQueue.enqueue(queue, "getting-on-track"))
            assertTrue(
                AchievementQueue.enqueue(
                    queue,
                    listOf("lazy-bastard", "getting-on-track", "  ", "smoke-me-a-kipper", "bad/id", "has=eq", "bad\nline", "has space"),
                )
            )
            assertEquals(listOf("getting-on-track", "lazy-bastard", "smoke-me-a-kipper"), AchievementQueue.read(queue))

            AchievementQueue.remove(queue, listOf("lazy-bastard"))
            assertEquals(listOf("getting-on-track", "smoke-me-a-kipper"), AchievementQueue.read(queue))

            // Stale .part file is cleaned when queue becomes empty.
            val stalePart = File(queue.path + ".part").apply { writeText("stale") }
            AchievementQueue.remove(queue, listOf("getting-on-track", "smoke-me-a-kipper"))
            assertFalse(queue.exists())
            assertFalse(stalePart.exists())

            AchievementQueue.enqueue(queue, "lazy-bastard")
            val part = File(queue.path + ".part").apply { writeText("stale") }
            AchievementQueue.clear(queue)
            assertFalse(queue.exists())
            assertFalse(part.exists())

            // Unreadable existing path (directory) is preserved without overwriting or deleting.
            val unreadableDir = File(dir, "unreadable.queue").apply { mkdirs() }
            assertFalse(AchievementQueue.enqueue(unreadableDir, "getting-on-track"))
            AchievementQueue.remove(unreadableDir, listOf("getting-on-track"))
            assertTrue(unreadableDir.isDirectory)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `achievementLocations handles statId 0, bit 31, display fallbacks, and token skip`() {
        val locations = AchievementSync.achievementLocations(schema())
        assertNull(locations["invalid-neg"])
        assertEquals(AchievementSync.Location(0, 0, "Zero block"), locations["zero-block"])
        assertEquals(AchievementSync.Location(0, 31, "Oberstes Bit"), locations["top-bit"])
        assertEquals(AchievementSync.Location(1, 0, "Getting on track"), locations["getting-on-track"])
        assertEquals(AchievementSync.Location(2, 1, "Steam all the way"), locations["steam-all-the-way"])
        assertTrue(AchievementSync.achievementLocations(KeyValue("empty")).isEmpty())

        val tokenSchema = KeyValue("schema").apply {
            children += KeyValue("stats").apply {
                children += KeyValue("1").apply {
                    children += KeyValue("bits").apply {
                        children += KeyValue("0").apply {
                            children += KeyValue("bit", "0")
                            children += KeyValue("name", "tok-ach")
                            children += KeyValue("display").apply {
                                children += KeyValue("name").apply {
                                    children += KeyValue("token", "NEW_ACHIEVEMENT_1_0_NAME")
                                    children += KeyValue("german", "Auf Kurs")
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals("Auf Kurs", AchievementSync.achievementLocations(tokenSchema)["tok-ach"]?.displayName)
    }

    @Test fun `unlockedIds combines achievement blocks and stat bitmasks including statId 0 and bit 31`() {
        val locations = AchievementSync.achievementLocations(schema())
        val blocks = listOf(
            AchievementBlocks(achievementId = 0, unlockTime = List(32) { if (it == 31) 1234 else 0 }),
            AchievementBlocks(achievementId = 1, unlockTime = listOf(1000, 0, 0, 0)),
        )
        val stats = listOf(
            Stats(statId = 0, statValue = 1),
            Stats(statId = 2, statValue = 1 shl 1),
        )
        assertEquals(
            setOf("zero-block", "top-bit", "getting-on-track", "steam-all-the-way"),
            AchievementSync.unlockedIds(locations, blocks, stats),
        )
    }

    @Test fun `plan merges existing bits, skips already unlocked, and reports missing IDs`() {
        val blocks = listOf(AchievementBlocks(achievementId = 1, unlockTime = listOf(1000)))
        val plan = AchievementSync.plan(
            toUnlock = listOf("getting-on-track", "lazy-bastard", "steam-all-the-way", "unknown-ach", "lazy-bastard"),
            schemaKeyValues = schema(),
            blocks = blocks,
            stats = emptyList(),
        )
        assertEquals(listOf(1 to ((1 shl 0) or (1 shl 3)), 2 to (1 shl 1)), plan.updates)
        assertEquals(listOf("lazy-bastard", "steam-all-the-way"), plan.unlocked)
        assertEquals(listOf("getting-on-track"), plan.alreadyUnlocked)
        assertEquals(listOf("unknown-ach"), plan.missingFromSchema)

        val emptyPlan = AchievementSync.plan(listOf("getting-on-track"), KeyValue("empty"), emptyList(), emptyList())
        assertTrue(emptyPlan.updates.isEmpty())
        assertTrue(emptyPlan.unlocked.isEmpty())
        assertEquals(listOf("getting-on-track"), emptyPlan.missingFromSchema)
    }

    @Test fun `flushQueue handles statsOutOfDate retry, failedValidation, empty schema, unknown IDs, and cancellation`() {
        val dir = Files.createTempDirectory("pf-ach-flush").toFile()
        try {
            val s = schema()

            // 1. Empty schema preserves queue and warns.
            val emptyQ = File(dir, "empty.queue")
            AchievementQueue.enqueue(emptyQ, "getting-on-track")
            val emptyOutcome = AchievementSync.flushQueue(
                emptyQ,
                fetch = { AchievementSync.StatsSnapshot(EResult.OK, crcStats = 1, schemaKeyValues = KeyValue("empty")) },
                store = { _, _ -> throw AssertionError("store must not be called") },
                cancel = Cancel(),
                log = { _, _ -> },
            )
            assertTrue(emptyOutcome.unlocked.isEmpty())
            assertNotNull(emptyOutcome.warning)
            assertEquals(listOf("getting-on-track"), AchievementQueue.read(emptyQ))

            // 2. Unknown achievement is dropped without calling store().
            val dropQ = File(dir, "drop.queue")
            AchievementQueue.enqueue(dropQ, "not-in-schema")
            val dropOutcome = AchievementSync.flushQueue(
                dropQ,
                fetch = { AchievementSync.StatsSnapshot(EResult.OK, crcStats = 1, schemaKeyValues = s) },
                store = { _, _ -> throw AssertionError("store must not be called") },
                cancel = Cancel(),
                log = { _, _ -> },
            )
            assertTrue(dropOutcome.unlocked.isEmpty())
            assertNull(dropOutcome.warning)
            assertTrue(AchievementQueue.read(dropQ).isEmpty())

            // 3. statsOutOfDate retry + partial already-unlocked cleanup on retry.
            val retryQ = File(dir, "retry.queue")
            AchievementQueue.enqueue(retryQ, listOf("getting-on-track", "lazy-bastard"))
            var fetches = 0
            val stores = ArrayList<Pair<Int, List<Pair<Int, Int>>>>()
            val retryOutcome = AchievementSync.flushQueue(
                retryQ,
                fetch = {
                    fetches++
                    if (fetches == 1) {
                        AchievementSync.StatsSnapshot(EResult.OK, crcStats = 11, schemaKeyValues = s)
                    } else {
                        AchievementSync.StatsSnapshot(
                            EResult.OK,
                            crcStats = 22,
                            schemaKeyValues = s,
                            achievementBlocks = listOf(AchievementBlocks(1, listOf(1000))),
                        )
                    }
                },
                store = { crc, updates ->
                    stores += crc to updates
                    if (stores.size == 1) AchievementSync.StoreOutcome(EResult.Fail, statsOutOfDate = true)
                    else AchievementSync.StoreOutcome(EResult.OK)
                },
                cancel = Cancel(),
                log = { _, _ -> },
            )
            assertEquals(2, fetches)
            assertEquals(2, stores.size)
            assertEquals(listOf("Lazy bastard"), retryOutcome.unlocked)
            assertNull(retryOutcome.warning)
            assertTrue(AchievementQueue.read(retryQ).isEmpty())

            // 4. failedValidation on EResult.OK keeps failed achievement block and removes succeeded block.
            val partialQ = File(dir, "partial.queue")
            AchievementQueue.enqueue(partialQ, listOf("zero-block", "getting-on-track"))
            val partialLogs = ArrayList<String>()
            val partialOutcome = AchievementSync.flushQueue(
                partialQ,
                fetch = { AchievementSync.StatsSnapshot(EResult.OK, crcStats = 3, schemaKeyValues = s) },
                store = { _, _ -> AchievementSync.StoreOutcome(EResult.OK, failedValidation = listOf(1)) },
                cancel = Cancel(),
                log = { warn, msg -> if (warn) partialLogs += msg },
            )
            assertEquals(listOf("Zero block"), partialOutcome.unlocked)
            assertNotNull(partialOutcome.warning)
            assertTrue(partialLogs.any { it.contains("failedValidation") })
            assertEquals(listOf("getting-on-track"), AchievementQueue.read(partialQ))

            // 5. Persistent statsOutOfDate stops after 2 attempts and keeps queue intact.
            val staleTwiceQ = File(dir, "stale-twice.queue")
            AchievementQueue.enqueue(staleTwiceQ, "getting-on-track")
            var staleStoreCalls = 0
            val staleOutcome = AchievementSync.flushQueue(
                staleTwiceQ,
                fetch = { AchievementSync.StatsSnapshot(EResult.OK, crcStats = 9, schemaKeyValues = s) },
                store = { _, _ ->
                    staleStoreCalls++
                    AchievementSync.StoreOutcome(EResult.InvalidParam, statsOutOfDate = true)
                },
                cancel = Cancel(),
                log = { _, _ -> },
            )
            assertEquals(2, staleStoreCalls)
            assertNotNull(staleOutcome.warning)
            assertEquals(listOf("getting-on-track"), AchievementQueue.read(staleTwiceQ))

            // 6. Cancel triggered between fetch() and store() aborts before calling store().
            val cancelBetweenQ = File(dir, "cancel-between.queue")
            AchievementQueue.enqueue(cancelBetweenQ, "getting-on-track")
            val midCancel = Cancel()
            var storeCalledAfterCancel = false
            val threwCancelled = try {
                AchievementSync.flushQueue(
                    cancelBetweenQ,
                    fetch = {
                        midCancel.ask()
                        AchievementSync.StatsSnapshot(EResult.OK, crcStats = 10, schemaKeyValues = s)
                    },
                    store = { _, _ ->
                        storeCalledAfterCancel = true
                        AchievementSync.StoreOutcome(EResult.OK)
                    },
                    cancel = midCancel,
                    log = { _, _ -> },
                )
                false
            } catch (_: Cancel.Cancelled) {
                true
            }
            assertTrue(threwCancelled)
            assertFalse(storeCalledAfterCancel)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `StoreUserStatsCallback falls back to Fail on unknown EResult and preserves uint32 bit 31`() {
        fun varint(value: Long): ByteArray {
            val out = ArrayList<Byte>()
            var v = value
            do {
                var b = (v and 0x7FL).toInt()
                v = v ushr 7
                if (v != 0L) b = b or 0x80
                out += b.toByte()
            } while (v != 0L)
            return out.toByteArray()
        }
        fun le32(value: Int): ByteArray = byteArrayOf(
            (value and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
            ((value ushr 16) and 0xFF).toByte(),
            ((value ushr 24) and 0xFF).toByte(),
        )
        val failedEntry = byteArrayOf(0x08) + varint(1L shl 31)
        val body = byteArrayOf(0x10) + varint(999_999L) +
            byteArrayOf(0x22) + varint(failedEntry.size.toLong()) + failedEntry +
            byteArrayOf(0x28, 0x01)
        val packet = le32(EMsg.ClientStoreUserStatsResponse.code() or 0x80000000.toInt()) + le32(0) + body
        val callback = StoreUserStatsCallback(PacketClientMsgProtobuf(EMsg.ClientStoreUserStatsResponse, packet))
        assertEquals(EResult.Fail, callback.result)
        assertTrue(callback.statsOutOfDate)
        assertEquals(listOf(1 shl 31), callback.failedValidation)
    }
}
