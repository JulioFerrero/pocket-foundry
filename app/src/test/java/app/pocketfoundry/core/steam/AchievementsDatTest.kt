package app.pocketfoundry.core.steam

import app.pocketfoundry.core.runtime.Program
import app.pocketfoundry.core.system.Cancel
import app.pocketfoundry.core.system.Paths
import `in`.dragonbra.javasteam.steam.handlers.steamuserstats.AchievementBlocks
import `in`.dragonbra.javasteam.steam.handlers.steamuserstats.Stats
import `in`.dragonbra.javasteam.types.KeyValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AchievementsDatTest {
    @get:Rule val temp = TemporaryFolder()

    private fun ByteArrayOutputStream.u8(v: Int) = write(v and 0xFF)
    private fun ByteArrayOutputStream.u16(v: Int) = write(
        ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()
    )
    private fun ByteArrayOutputStream.u32(v: Long) = write(
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v.toInt()).array()
    )
    private fun ByteArrayOutputStream.f32(v: Float) = write(
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array()
    )
    private fun ByteArrayOutputStream.soString(s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        if (bytes.size < 255) {
            u8(bytes.size)
        } else {
            u8(255)
            u32(bytes.size.toLong())
        }
        write(bytes)
    }

    private fun f64Bytes(v: Double) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(v).array()
    private fun u32Bytes(v: Long) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v.toInt()).array()
    private fun f32BoolBytes(v: Float, b: Int) = ByteArrayOutputStream().apply { f32(v); u8(b) }.toByteArray()

    private fun datFile(
        records: List<Triple<String, String, ByteArray>>,
        major: Int = 2,
        minor: Int = 1,
        flag: Int = 0,
        tracked: List<Int> = emptyList(),
        longHeaderString: String = "mass-production-1",
    ): ByteArray = ByteArrayOutputStream().apply {
        u16(major); u16(minor); u16(28); u16(0)
        u8(flag)
        u16(1)
        soString("produce-achievement")
        u16(1)
        soString(longHeaderString)
        u16(7)
        u32(records.size.toLong())
        for ((type, name, payload) in records) {
            soString(type)
            soString(name)
            write(payload)
        }
        u32(tracked.size.toLong())
        for (id in tracked) u16(id)
    }.toByteArray()

    private fun writeGameInfo(readData: File, mod: String, version: String) {
        val info = File(readData, "$mod/info.json")
        info.parentFile?.mkdirs()
        info.writeText("""{"name":"$mod","version":"$version"}""", Charsets.UTF_8)
    }

    private val sampleDataRawDump = """
        {
          "noise-string": "contains { braces } and \"escaped\" quotes",
          "noise-number": 12345.67,
          "noise-bool": false,
          "noise-null": null,
          "item": {
            "iron-plate": { "type": "item", "name": "iron-plate", "stack_size": 100, "icons": [{"a": 1}] }
          },
          "produce-achievement": {
            "mass-production-2": { "type": "produce-achievement", "name": "mass-production-2", "amount": 1000000 },
            "mass-production-3": { "type": "produce-achievement", "name": "mass-production-3", "amount": 20000000 },
            "future-custom-goal": { "type": "produce-achievement", "name": "future-custom-goal", "amount": 42 }
          },
          "deliver-by-robots-achievement": {
            "delivery-service": { "type": "deliver-by-robots-achievement", "name": "delivery-service", "amount": 10000 }
          },
          "construct-with-robots-achievement": {
            "automated-construction": { "type": "construct-with-robots-achievement", "name": "automated-construction", "amount": 100 },
            "you-are-doing-it-right": { "type": "construct-with-robots-achievement", "name": "you-are-doing-it-right", "more_than_manually": true }
          },
          "change-surface-achievement": {
            "visit-fulgora": { "type": "change-surface-achievement", "name": "visit-fulgora" },
            "visit-aquilo": { "type": "change-surface-achievement", "name": "visit-aquilo" }
          },
          "player-damaged-achievement": {
            "golem": { "type": "player-damaged-achievement", "name": "golem", "minimum_damage": 500, "should_survive": true },
            "watch-your-step": { "type": "player-damaged-achievement", "name": "watch-your-step", "minimum_damage": 0, "should_survive": false }
          },
          "dont-use-entity-in-energy-production-achievement": {
            "solaris": { "type": "dont-use-entity-in-energy-production-achievement", "name": "solaris", "minimum_energy_produced": "10GJ" },
            "steam-all-the-way": { "type": "dont-use-entity-in-energy-production-achievement", "name": "steam-all-the-way", "objective_condition": "rocket-launched" }
          },
          "use-entity-in-energy-production-achievement": {
            "steam-power": { "type": "use-entity-in-energy-production-achievement", "name": "steam-power" },
            "nuclear-power": { "type": "use-entity-in-energy-production-achievement", "name": "nuclear-power" },
            "fusion-power": { "type": "use-entity-in-energy-production-achievement", "name": "fusion-power" }
          },
          "build-entity-achievement": {
            "automate-this": { "type": "build-entity-achievement", "name": "automate-this" },
            "getting-on-track-like-a-pro": { "type": "build-entity-achievement", "name": "getting-on-track-like-a-pro", "within": 324000 }
          },
          "dont-craft-manually-achievement": {
            "lazy-bastard": { "type": "dont-craft-manually-achievement", "name": "lazy-bastard", "amount": 111 }
          },
          "dont-kill-manually-achievement": {
            "keeping-your-hands-clean": { "type": "dont-kill-manually-achievement", "name": "keeping-your-hands-clean" }
          },
          "dont-research-before-researching-achievement": {
            "rush-to-space": { "type": "dont-research-before-researching-achievement", "name": "rush-to-space" }
          },
          "dont-build-entity-achievement": {
            "raining-bullets": { "type": "dont-build-entity-achievement", "name": "raining-bullets", "objective_condition": "rocket-launched" },
            "logistic-network-embargo": { "type": "dont-build-entity-achievement", "name": "logistic-network-embargo", "objective_condition": "late-research" }
          },
          "kill-achievement": {
            "if-it-bleeds": { "type": "kill-achievement", "name": "if-it-bleeds", "amount": 1 }
          },
          "train-path-achievement": {
            "trans-factorio-express": { "type": "train-path-achievement", "name": "trans-factorio-express", "minimum_distance": 1000 }
          },
          "space-connection-distance-traveled-achievement": {
            "shattered-planet-1": { "type": "space-connection-distance-traveled-achievement", "name": "shattered-planet-1", "distance": 10000 }
          },
          "complete-objective-achievement": {
            "express-delivery": { "type": "complete-objective-achievement", "name": "express-delivery" }
          },
          "research-achievement": {
            "eco-unfriendly": { "type": "research-achievement", "name": "eco-unfriendly" }
          },
          "achievement": {
            "so-long-and-thanks-for-all-the-fish": { "type": "achievement", "name": "so-long-and-thanks-for-all-the-fish" }
          },
          "recipe": {
            "ignored": { "type": "recipe", "name": "not-an-achievement", "ingredients": [] }
          }
        }
    """.trimIndent()

    @Test fun `streams only achievement sections out of data-raw-dump json`() {
        val protos = AchievementPrototypes.extractFromDataRawDump(sampleDataRawDump.reader())
        assertFalse("not-an-achievement" in protos)
        assertEquals(20_000_000.0, protos.getValue("mass-production-3").amount)
        assertEquals(10_000_000_000.0, protos.getValue("solaris").minimumEnergyProduced)
        assertEquals(1_000.0, protos.getValue("trans-factorio-express").minimumDistance)
        assertEquals(10_000.0, protos.getValue("shattered-planet-1").distance)
        assertEquals(500.0, protos.getValue("golem").minimumDamage)
        assertTrue(protos.getValue("you-are-doing-it-right").moreThanManually)
        assertEquals("late-research", protos.getValue("logistic-network-embargo").objectiveCondition)
        assertEquals(42.0, protos.getValue("future-custom-goal").amount)
        assertNull(protos.getValue("getting-on-track-like-a-pro").amount)
        assertEquals(2_500.0, AchievementPrototypes.parseEnergyJoules("2.5kJ"))
        assertNull(AchievementPrototypes.parseEnergyJoules("10W"))
    }

    @Test fun `extracts and safely resolves Factorio mod icon paths`() {
        val data = temp.newFolder("data")
        val png = File(data, "base/graphics/achievement/mass-production-3.png")
        png.parentFile?.mkdirs()
        png.writeBytes(byteArrayOf(1, 2, 3))

        val json = """
            {"produce-achievement":{"mass-production-3":{"type":"produce-achievement","name":"mass-production-3","amount":20000000,"icon":"__base__/graphics/achievement/mass-production-3.png"}}}
        """.trimIndent()
        val protos = AchievementPrototypes.extractFromDataRawDump(json.reader())
        val icon = protos.getValue("mass-production-3").icon
        assertEquals("__base__/graphics/achievement/mass-production-3.png", icon)
        assertEquals(png.canonicalFile, AchievementPrototypes.resolveIcon(data, icon))
        assertNull(AchievementPrototypes.resolveIcon(data, "__base__/../../secret.png"))
        assertNull(AchievementPrototypes.resolveIcon(data, "__base__/graphics/achievement/missing.png"))
        assertNull(AchievementPrototypes.resolveIcon(data, "relative/path.png"))
    }

    @Test fun `caches dumped prototypes once per game version and cleans up temp dump dir`() {
        val files = temp.newFolder("files")
        val paths = Paths(files, temp.newFolder("native"))
        writeGameInfo(paths.gameReadData, "base", "2.1.28")

        var dumpCalls = 0
        val fakeDump: (Paths, File, Cancel) -> Program.Exit = { _, dumpDir, _ ->
            dumpCalls++
            val out = File(dumpDir, "script-output/data-raw-dump.json")
            out.parentFile?.mkdirs()
            out.writeText(sampleDataRawDump, Charsets.UTF_8)
            Program.Exit(0)
        }

        val first = AchievementPrototypes.loadOrDump(paths, Cancel(), dump = fakeDump)
        assertEquals(1, dumpCalls)
        assertFalse(paths.achievementDumpDir.exists())
        assertTrue(paths.achievementsPrototypes.isFile)
        assertEquals(10_000.0, first.getValue("shattered-planet-1").distance)

        // Second call with same version must hit cache without re-running --dump-data.
        val second = AchievementPrototypes.loadOrDump(paths, Cancel(), dump = fakeDump)
        assertEquals(1, dumpCalls)
        assertEquals(first, second)

        // Bumping Factorio version invalidates the cache and triggers exactly one new dump.
        writeGameInfo(paths.gameReadData, "base", "2.1.29")
        assertNull(AchievementPrototypes.loadCached(paths.achievementsPrototypes, paths.gameReadData))
        AchievementPrototypes.loadOrDump(paths, Cancel(), dump = fakeDump)
        assertEquals(2, dumpCalls)
    }

    @Test fun `diff evaluates completion strictly from dumped prototypes and ignores incomplete or failed records`() {
        val protos = AchievementPrototypes.extractFromDataRawDump(sampleDataRawDump.reader())
        val before = AchievementsDat.parse(
            datFile(
                listOf(
                    Triple("produce-achievement", "mass-production-2", f64Bytes(1_000_000.0)),
                    Triple("produce-achievement", "mass-production-3", f64Bytes(6_177_830.0)),
                    Triple("produce-achievement", "future-custom-goal", f64Bytes(41.0)),
                    Triple("deliver-by-robots-achievement", "delivery-service", u32Bytes(8_466)),
                    Triple("construct-with-robots-achievement", "automated-construction", u32Bytes(100) + u32Bytes(1_250)),
                    Triple("change-surface-achievement", "visit-fulgora", byteArrayOf(1)),
                    Triple("change-surface-achievement", "visit-aquilo", byteArrayOf(0)),
                    Triple("player-damaged-achievement", "golem", f32BoolBytes(36f, 1)),
                    Triple("player-damaged-achievement", "watch-your-step", f32BoolBytes(0f, 0)),
                    Triple("dont-use-entity-in-energy-production-achievement", "solaris", f64Bytes(2_193_050_000.0)),
                    Triple("use-entity-in-energy-production-achievement", "steam-power", byteArrayOf(1, 0, 0, 0, 0)),
                    Triple("use-entity-in-energy-production-achievement", "nuclear-power", byteArrayOf(0, 0, 0, 0, 0)),
                    Triple("use-entity-in-energy-production-achievement", "fusion-power", byteArrayOf(0, 0, 0, 0, 0)),
                    Triple("build-entity-achievement", "automate-this", u32Bytes(1)),
                    Triple("build-entity-achievement", "getting-on-track-like-a-pro", u32Bytes(0)),
                    Triple("kill-achievement", "if-it-bleeds", f64Bytes(0.0)),
                    Triple("train-path-achievement", "trans-factorio-express", f64Bytes(999.0)),
                    Triple("space-connection-distance-traveled-achievement", "shattered-planet-1", u32Bytes(0)),
                )
            )
        )
        val after = AchievementsDat.parse(
            datFile(
                listOf(
                    Triple("produce-achievement", "mass-production-2", f64Bytes(1_200_000.0)),
                    Triple("produce-achievement", "mass-production-3", f64Bytes(6_900_000.0)),
                    Triple("produce-achievement", "unknown-unlisted-goal", f64Bytes(999_999.0)),
                    Triple("deliver-by-robots-achievement", "delivery-service", u32Bytes(9_000)),
                    Triple("construct-with-robots-achievement", "automated-construction", u32Bytes(100) + u32Bytes(2_000)),
                    Triple("change-surface-achievement", "visit-fulgora", byteArrayOf(1)),
                    Triple("use-entity-in-energy-production-achievement", "steam-power", byteArrayOf(1, 0, 0, 0, 0)),
                    Triple("use-entity-in-energy-production-achievement", "fusion-power", byteArrayOf(0, 1, 0, 0, 0)),
                    Triple("build-entity-achievement", "automate-this", u32Bytes(1)),
                    Triple("construct-with-robots-achievement", "you-are-doing-it-right", u32Bytes(100) + u32Bytes(100)),
                    Triple("dont-use-entity-in-energy-production-achievement", "steam-all-the-way", f64Bytes(200.0)),
                    Triple("dont-craft-manually-achievement", "lazy-bastard", u32Bytes(112)),
                    Triple("dont-kill-manually-achievement", "keeping-your-hands-clean", byteArrayOf(1, 0)),
                    Triple("dont-research-before-researching-achievement", "rush-to-space", byteArrayOf(0, 1)),
                    Triple("dont-build-entity-achievement", "raining-bullets", byteArrayOf(0, 1, 0, 0, 0)),
                    Triple("dont-build-entity-achievement", "logistic-network-embargo", byteArrayOf(0, 0, 0, 0, 0)),
                    Triple("produce-achievement", "future-custom-goal", f64Bytes(42.0)),
                    Triple("use-entity-in-energy-production-achievement", "nuclear-power", byteArrayOf(1, 0, 0, 0, 0)),
                    Triple("build-entity-achievement", "getting-on-track-like-a-pro", u32Bytes(1)),
                    Triple("change-surface-achievement", "visit-aquilo", byteArrayOf(1)),
                    Triple("player-damaged-achievement", "golem", f32BoolBytes(500f, 1)),
                    Triple("player-damaged-achievement", "watch-your-step", f32BoolBytes(250f, 1)),
                    Triple("dont-use-entity-in-energy-production-achievement", "solaris", f64Bytes(10_000_000_000.0)),
                    Triple("kill-achievement", "if-it-bleeds", f64Bytes(1.0)),
                    Triple("train-path-achievement", "trans-factorio-express", f64Bytes(1_000.0)),
                    Triple("space-connection-distance-traveled-achievement", "shattered-planet-1", u32Bytes(10_000)),
                    Triple("complete-objective-achievement", "express-delivery", byteArrayOf()),
                    Triple("research-achievement", "eco-unfriendly", byteArrayOf()),
                    Triple("achievement", "so-long-and-thanks-for-all-the-fish", byteArrayOf()),
                )
            )
        )
        assertEquals(
            setOf(
                "future-custom-goal",
                "nuclear-power",
                "getting-on-track-like-a-pro",
                "visit-aquilo",
                "golem",
                "watch-your-step",
                "solaris",
                "if-it-bleeds",
                "trans-factorio-express",
                "shattered-planet-1",
                "express-delivery",
                "eco-unfriendly",
                "so-long-and-thanks-for-all-the-fish",
            ),
            AchievementsDat.diff(before, after, protos),
        )

        val completedRestrictions = AchievementsDat.parse(
            datFile(
                listOf(
                    Triple("construct-with-robots-achievement", "you-are-doing-it-right", u32Bytes(150) + u32Bytes(100)),
                    Triple("dont-use-entity-in-energy-production-achievement", "steam-all-the-way", f64Bytes(0.0)),
                    Triple("dont-craft-manually-achievement", "lazy-bastard", u32Bytes(111)),
                    Triple("dont-kill-manually-achievement", "keeping-your-hands-clean", byteArrayOf(0, 1)),
                    Triple("dont-research-before-researching-achievement", "rush-to-space", byteArrayOf(1, 0)),
                    Triple("dont-build-entity-achievement", "raining-bullets", byteArrayOf(0, 0, 0, 0, 0)),
                    Triple("dont-build-entity-achievement", "logistic-network-embargo", byteArrayOf(1, 0, 0, 0, 0)),
                )
            )
        )
        assertEquals(
            setOf(
                "you-are-doing-it-right",
                "steam-all-the-way",
                "lazy-bastard",
                "keeping-your-hands-clean",
                "rush-to-space",
                "raining-bullets",
                "logistic-network-embargo",
            ),
            AchievementsDat.diff(emptyList(), completedRestrictions, protos),
        )
    }

    @Test fun `queue records baseline on first sync, skips unchanged files, and queues new unlocks`() {
        val current = temp.newFile("achievements.dat").apply { delete() }
        val snapshot = temp.newFile("achievements.before.dat").apply { delete() }
        val queue = temp.newFile("achievements.queue").apply { delete() }
        val protos = AchievementPrototypes.extractFromDataRawDump(sampleDataRawDump.reader())
        var loads = 0

        // First sync creates a 0-byte baseline without invoking prototype loading.
        assertNull(AchievementQueue.collectChanges(current, snapshot, queue) { loads++; protos })
        assertTrue(snapshot.exists() && snapshot.length() == 0L)
        assertEquals(0, loads)

        // Unlock happens before the next sync; sync loads prototypes lazily and queues the unlock.
        current.writeBytes(datFile(listOf(Triple("build-entity-achievement", "automate-this", u32Bytes(1)))))
        assertNull(AchievementQueue.collectChanges(current, snapshot, queue) { loads++; protos })
        assertEquals(1, loads)
        assertEquals(listOf("automate-this"), AchievementQueue.read(queue))

        // Unchanged achievements.dat on the next sync does not reload prototypes.
        assertNull(AchievementQueue.collectChanges(current, snapshot, queue) { loads++; protos })
        assertEquals(1, loads)

        AchievementQueue.remove(queue, listOf("automate-this"))
        assertFalse(queue.exists())
    }

    @Test fun `queue warns without failing when achievements_dat is unparseable or prototypes loader fails`() {
        val current = temp.newFile("achievements.dat")
        val snapshot = temp.newFile("achievements.before.dat")
        val queue = temp.newFile("achievements.queue").apply { delete() }
        val protos = AchievementPrototypes.extractFromDataRawDump(sampleDataRawDump.reader())
        snapshot.writeBytes(datFile(emptyList()))
        current.writeBytes(byteArrayOf(1, 2, 3))
        AchievementQueue.enqueue(queue, listOf("eco-unfriendly"))

        assertNotNull(AchievementQueue.collectChanges(current, snapshot, queue) { protos })
        assertEquals(listOf("eco-unfriendly"), AchievementQueue.read(queue))

        current.writeBytes(datFile(listOf(Triple("build-entity-achievement", "automate-this", u32Bytes(1)))))
        assertNotNull(AchievementQueue.collectChanges(current, snapshot, queue) { emptyMap() })
        assertEquals(listOf("eco-unfriendly"), AchievementQueue.read(queue))
    }

    @Test fun `supports space-optimized strings of 255 or more bytes`() {
        val protos = AchievementPrototypes.extractFromDataRawDump(sampleDataRawDump.reader())
        val data = datFile(
            records = listOf(Triple("achievement", "so-long-and-thanks-for-all-the-fish", byteArrayOf())),
            longHeaderString = "a".repeat(260),
        )
        assertEquals(
            setOf("so-long-and-thanks-for-all-the-fish"),
            AchievementsDat.unlocked(AchievementsDat.parse(data), protos),
        )
    }

    @Test(expected = UnparseableAchievements::class)
    fun `rejects Factorio 1_x format`() {
        AchievementsDat.parse(datFile(emptyList(), major = 1, minor = 1))
    }

    @Test(expected = UnparseableAchievements::class)
    fun `rejects unknown achievement record type`() {
        AchievementsDat.parse(datFile(listOf(Triple("future-achievement", "x-1", byteArrayOf()))))
    }

    @Test(expected = UnparseableAchievements::class)
    fun `rejects truncated file`() {
        val data = datFile(listOf(Triple("kill-achievement", "pyromaniac", f64Bytes(1.0))))
        AchievementsDat.parse(data.copyOf(data.size - 3))
    }

    @Test(expected = UnparseableAchievements::class)
    fun `rejects trailing bytes`() {
        AchievementsDat.parse(datFile(emptyList()) + byteArrayOf(0))
    }

    @Test(expected = UnparseableAchievements::class)
    fun `rejects invalid header flag`() {
        AchievementsDat.parse(datFile(emptyList(), flag = 2))
    }

    @Test fun `reads schema display metadata and plans bitmask updates preserving existing unlocks`() {
        val root = KeyValue("UserGameStatsSchema")
        val stats = KeyValue("stats")
        val block1 = KeyValue("1").apply {
            children.add(KeyValue("bits").apply {
                children.add(KeyValue("0").apply {
                    children.add(KeyValue("bit", "0"))
                    children.add(KeyValue("name", "automate-this"))
                    children.add(KeyValue("display").apply {
                        children.add(KeyValue("name").apply { children.add(KeyValue("english", "Automate this")) })
                        children.add(KeyValue("desc").apply { children.add(KeyValue("english", "Build an assembling machine.")) })
                    })
                })
                children.add(KeyValue("1").apply {
                    children.add(KeyValue("bit", "1"))
                    children.add(KeyValue("name", "eco-unfriendly"))
                })
            })
        }
        val block2 = KeyValue("2").apply {
            children.add(KeyValue("bits").apply {
                children.add(KeyValue("0").apply {
                    children.add(KeyValue("bit", "0"))
                    children.add(KeyValue("name", "visit-fulgora"))
                })
            })
        }
        stats.children.add(block1)
        stats.children.add(block2)
        root.children.add(stats)

        val locations = AchievementSync.achievementLocations(root)
        assertEquals("Automate this", locations.getValue("automate-this").displayName)
        assertEquals("Build an assembling machine.", locations.getValue("automate-this").description)

        val blocks = listOf(
            AchievementBlocks(achievementId = 1, unlockTime = listOf(1700000000, 0)),
            AchievementBlocks(achievementId = 2, unlockTime = listOf(0)),
        )
        val rawStats = listOf(Stats(statId = 1, statValue = 0b0001))

        assertEquals(setOf("automate-this"), AchievementSync.unlockedIds(locations, blocks, rawStats))

        val plan = AchievementSync.plan(
            localUnlocked = setOf("automate-this", "eco-unfriendly", "visit-fulgora", "not-on-steam"),
            schemaKeyValues = root,
            blocks = blocks,
            stats = rawStats,
        )
        assertEquals(listOf("eco-unfriendly", "visit-fulgora"), plan.toUnlock)
        assertEquals(listOf(1 to 0b0011, 2 to 0b0001), plan.updates)
        assertFalse("not-on-steam" in plan.toUnlock)
        assertTrue(AchievementSync.plan(setOf("automate-this"), root, blocks, rawStats).updates.isEmpty())
    }

    @Test(expected = Cancel.Cancelled::class)
    fun `queue collectChanges propagates Cancel_Cancelled from loadPrototypes`() {
        val current = temp.newFile("achievements.dat")
        val snapshot = temp.newFile("achievements.before.dat")
        val queue = temp.newFile("achievements.queue").apply { delete() }
        snapshot.writeBytes(datFile(emptyList()))
        current.writeBytes(datFile(listOf(Triple("build-entity-achievement", "automate-this", u32Bytes(1)))))

        AchievementQueue.collectChanges(current, snapshot, queue) { throw Cancel.Cancelled() }
    }

    @Test fun `queue collectChanges warns when saving snapshot fails`() {
        val current = temp.newFile("achievements.dat").apply { delete() }
        val snapshotDir = temp.newFolder("achievements.before.dat")
        File(snapshotDir, "blocker").writeText("keep")
        val queue = temp.newFile("achievements.queue").apply { delete() }

        val warning = AchievementQueue.collectChanges(current, snapshotDir, queue) { emptyMap() }
        assertNotNull(warning)
        assertTrue("Expected snapshot warning, got: $warning", warning!!.contains("snapshot"))
        assertFalse(File(snapshotDir.path + ".part").exists())
    }

    @Test fun `classifyQueue preserves queue when Steam returns an empty schema`() {
        val queued = listOf("automate-this", "eco-unfriendly")
        val empty = AchievementSync.classifyQueue(
            queued = queued,
            locations = emptyMap(),
            alreadyUnlocked = emptySet(),
            actions = mapOf("automate-this" to AchievementSync.Action.DISCARD),
        )
        assertTrue(empty.emptySchema)
        assertTrue(empty.toDrop.isEmpty())
        assertTrue(empty.chosenSync.isEmpty())
        assertTrue(empty.pending.isEmpty())
        assertEquals(2, empty.postponed)

        val locations = mapOf(
            "a" to AchievementSync.Location(1, 0, "A", "Desc A"),
            "b" to AchievementSync.Location(1, 1),
            "c" to AchievementSync.Location(1, 2),
            "d" to AchievementSync.Location(1, 3),
            "already" to AchievementSync.Location(1, 4),
        )
        val classified = AchievementSync.classifyQueue(
            queued = listOf("a", "b", "c", "d", "already", "missing"),
            locations = locations,
            alreadyUnlocked = setOf("already"),
            actions = mapOf(
                "b" to AchievementSync.Action.SYNC,
                "c" to AchievementSync.Action.DISCARD,
                "d" to AchievementSync.Action.POSTPONE,
            ),
        )
        assertFalse(classified.emptySchema)
        assertEquals(listOf("c", "already", "missing"), classified.toDrop)
        assertEquals(listOf("missing"), classified.missingFromSchema)
        assertEquals(listOf("b"), classified.chosenSync)
        assertEquals(1, classified.postponed)
        assertEquals(listOf("a"), classified.pending.map { it.id })
        assertEquals("A", classified.pending.single().displayName)
    }

    @Test fun `loadOrDump cleans up dumpDir and clears processing on cancellation and failure paths`() {
        val files = temp.newFolder("files-errors")
        val paths = Paths(files, temp.newFolder("native-errors"))
        writeGameInfo(paths.gameReadData, "base", "2.1.28")

        fun assertFailsCleanly(expectCancelled: Boolean = false, block: () -> Unit) {
            var threw: Throwable? = null
            try {
                block()
            } catch (t: Throwable) {
                threw = t
            }
            if (expectCancelled) {
                assertTrue("Expected Cancel.Cancelled, got $threw", threw is Cancel.Cancelled)
            } else {
                assertTrue("Expected IOException, got $threw", threw is IOException && threw !is Cancel.Cancelled)
            }
            assertFalse(paths.achievementDumpDir.exists())
            assertFalse(AchievementPrototypes.processing)
        }

        // Non-zero exit
        assertFailsCleanly {
            AchievementPrototypes.loadOrDump(paths, Cancel()) { _, dumpDir, _ ->
                File(dumpDir, "artifact.tmp").writeText("leftover")
                Program.Exit(1)
            }
        }

        // Missing dump file
        assertFailsCleanly {
            AchievementPrototypes.loadOrDump(paths, Cancel()) { _, _, _ -> Program.Exit(0) }
        }

        // Empty prototypes
        assertFailsCleanly {
            AchievementPrototypes.loadOrDump(paths, Cancel()) { _, dumpDir, _ ->
                val out = File(dumpDir, "script-output/data-raw-dump.json")
                out.parentFile?.mkdirs()
                out.writeText("{}", Charsets.UTF_8)
                Program.Exit(0)
            }
        }

        // Parent sync cancelled during dump -> Cancel.Cancelled
        var threw: Throwable? = null
        try {
            val cancel = Cancel()
            AchievementPrototypes.loadOrDump(paths, cancel) { _, dumpDir, _ ->
                File(dumpDir, "partial.tmp").writeText("partial")
                cancel.ask()
                Program.Exit(0)
            }
        } catch (t: Throwable) {
            threw = t
        }
        assertTrue("Expected Cancel.Cancelled, got $threw", threw is Cancel.Cancelled)
        assertFalse(paths.achievementDumpDir.exists())
        assertFalse(AchievementPrototypes.processing)

        // Processing dialog cancelled during dump -> ProcessingCancelled (parent stays uncancelled)
        var dumpThrew: Throwable? = null
        val parent = Cancel()
        try {
            AchievementPrototypes.loadOrDump(paths, parent) { _, dumpDir, c ->
                File(dumpDir, "partial.tmp").writeText("partial")
                c.ask()
                Program.Exit(0)
            }
        } catch (t: Throwable) {
            dumpThrew = t
        }
        assertTrue("Expected ProcessingCancelled, got $dumpThrew", dumpThrew is AchievementPrototypes.ProcessingCancelled)
        assertFalse(parent.asked)
        assertFalse(paths.achievementDumpDir.exists())
        assertFalse(AchievementPrototypes.processing)
    }

    @Test(expected = IOException::class)
    fun `extractFromDataRawDump wraps malformed root json as IOException`() {
        AchievementPrototypes.extractFromDataRawDump("[]".reader())
    }

    @Test fun `cancelProcessing flips processing to false immediately and notifies listeners`() {
        val files = temp.newFolder("files-cancel")
        val paths = Paths(files, temp.newFolder("native-cancel"))
        writeGameInfo(paths.gameReadData, "base", "2.1.28")

        val entered = CountDownLatch(1)
        val allowReturn = CountDownLatch(1)
        val notifications = AtomicInteger()
        val sawFalseOnCancel = AtomicBoolean(false)
        val cancelInvoked = AtomicBoolean(false)

        val listener: () -> Unit = {
            notifications.incrementAndGet()
            if (cancelInvoked.get() && !AchievementPrototypes.processing) {
                sawFalseOnCancel.set(true)
            }
        }
        AchievementPrototypes.addListener(listener)
        try {
            val parentCancel = Cancel()
            var workerError: Throwable? = null
            val worker = Thread {
                try {
                    AchievementPrototypes.loadOrDump(paths, parentCancel, onDump = {
                        entered.countDown()
                        allowReturn.await(5, TimeUnit.SECONDS)
                    }) { _, _, _ -> Program.Exit(0) }
                } catch (t: Throwable) {
                    workerError = t
                }
            }
            worker.start()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(AchievementPrototypes.processing)

            val beforeCancel = notifications.get()
            cancelInvoked.set(true)
            AchievementPrototypes.cancelProcessing()
            assertFalse(AchievementPrototypes.processing)
            assertFalse(parentCancel.asked)
            assertTrue("Expected listener notification on cancel", notifications.get() > beforeCancel)
            assertTrue("Expected listener to observe processing == false", sawFalseOnCancel.get())

            allowReturn.countDown()
            worker.join(5_000)
            assertFalse(worker.isAlive)
            assertTrue(
                "Expected ProcessingCancelled, got $workerError",
                workerError is AchievementPrototypes.ProcessingCancelled,
            )
            assertFalse(parentCancel.asked)
            assertFalse(AchievementPrototypes.processing)
            assertFalse(paths.achievementDumpDir.exists())
        } finally {
            allowReturn.countDown()
            AchievementPrototypes.removeListener(listener)
        }
    }

    @Test fun `queue preserves diff base when advanceSnapshot is false and propagates ProcessingCancelled`() {
        val current = temp.newFile("achievements-defer.dat").apply { delete() }
        val snapshot = temp.newFile("achievements-defer.before.dat").apply { delete() }
        val queue = temp.newFile("achievements-defer.queue").apply { delete() }
        val protos = AchievementPrototypes.extractFromDataRawDump(sampleDataRawDump.reader())

        // Baseline created on first sync.
        assertNull(AchievementQueue.collectChanges(current, snapshot, queue, advanceSnapshot = false) { protos })
        assertTrue(snapshot.exists() && snapshot.length() == 0L)

        // New unlock queued without advancing snapshot (postpone keeps both queue and diff base intact).
        current.writeBytes(datFile(listOf(Triple("build-entity-achievement", "automate-this", u32Bytes(1)))))
        assertNull(AchievementQueue.collectChanges(current, snapshot, queue, advanceSnapshot = false) { protos })
        assertEquals(listOf("automate-this"), AchievementQueue.read(queue))
        assertEquals(0L, snapshot.length())

        // ProcessingCancelled bubbles out instead of turning into a warning string.
        current.writeBytes(datFile(listOf(Triple("build-entity-achievement", "automate-this", u32Bytes(2)))))
        val cancelled = try {
            AchievementQueue.collectChanges(current, snapshot, queue, advanceSnapshot = false) {
                throw AchievementPrototypes.ProcessingCancelled()
            }
            false
        } catch (_: AchievementPrototypes.ProcessingCancelled) {
            true
        }
        assertTrue(cancelled)
        assertEquals(listOf("automate-this"), AchievementQueue.read(queue))
        assertEquals(0L, snapshot.length())
    }
}
