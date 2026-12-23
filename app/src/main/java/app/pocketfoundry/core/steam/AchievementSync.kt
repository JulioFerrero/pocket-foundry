package app.pocketfoundry.core.steam

import android.util.Log
import app.pocketfoundry.core.steam.CloudSaves.FACTORIO
import app.pocketfoundry.core.system.Cancel
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.handlers.steamuserstats.AchievementBlocks
import `in`.dragonbra.javasteam.steam.handlers.steamuserstats.Stats
import `in`.dragonbra.javasteam.types.KeyValue
import java.io.File
import java.io.IOException

/** One-way queued sync of unlocked Factorio achievements up to Steam with per-achievement confirmation. */
object AchievementSync {
    enum class Action { SYNC, POSTPONE, DISCARD }

    data class Item(val id: String, val displayName: String, val description: String?, val icon: File? = null)

    class Outcome(
        val sent: Int,
        val pending: List<Item> = emptyList(),
        val postponed: Int = 0,
        val warning: String? = null,
        val cleared: Int = 0,
    )

    data class Location(
        val statId: Int,
        val bitIndex: Int,
        val displayName: String? = null,
        val description: String? = null,
    )

    /** [updates] holds (statId, mergedBitmask) pairs for every block that gains at least one new unlock. */
    class Plan(val toUnlock: List<String>, val updates: List<Pair<Int, Int>>)

    fun sync(
        achievementsFile: File,
        snapshotFile: File,
        queueFile: File,
        loadPrototypes: () -> Map<String, AchievementPrototypes.Prototype>,
        steam: SteamConnection,
        cancel: Cancel,
        actions: Map<String, Action> = emptyMap(),
        gameReadData: File? = null,
        prototypesCache: File? = null,
    ): Outcome {
        var prototypes: Map<String, AchievementPrototypes.Prototype> = emptyMap()
        val trackedLoad: () -> Map<String, AchievementPrototypes.Prototype> = {
            loadPrototypes().also { prototypes = it }
        }
        val collectWarning = AchievementQueue.collectChanges(achievementsFile, snapshotFile, queueFile, trackedLoad)
        val queued = AchievementQueue.read(queueFile)
        if (queued.isEmpty()) return Outcome(0, warning = collectWarning)

        if (gameReadData != null && prototypesCache != null && prototypes.isEmpty()) {
            prototypes = AchievementPrototypes.loadCached(prototypesCache, gameReadData).orEmpty()
        }

        val steamId = steam.steamId ?: return Outcome(
            0,
            postponed = queued.size,
            warning = combine(collectWarning, "Steam didn't report an account ID, so achievements weren't synced."),
        )
        try {
            cancel.check()
            var snapshot = SteamConnection.await(steam.userStats.getUserStats(FACTORIO, steamId).toFuture())
            if (snapshot.result != EResult.OK) {
                Log.w(TAG, "getUserStats failed: ${snapshot.result}")
                return Outcome(0, postponed = queued.size, warning = combine(collectWarning, "Couldn't check Steam achievements (${snapshot.result})."))
            }

            var locations = achievementLocations(snapshot.schemaKeyValues)
            if (locations.isEmpty()) {
                Log.w(TAG, "Steam returned an empty achievement schema; preserving queue")
                return Outcome(
                    0,
                    postponed = queued.size,
                    warning = combine(collectWarning, EMPTY_SCHEMA_WARNING),
                )
            }
            val alreadyUnlocked = unlockedIds(locations, snapshot.achievementBlocks, snapshot.stats)
            val classified = classifyQueue(
                queued = queued,
                locations = locations,
                alreadyUnlocked = alreadyUnlocked,
                actions = actions,
                resolveIcon = { id -> gameReadData?.let { AchievementPrototypes.resolveIcon(it, prototypes[id]?.icon) } },
            )
            if (classified.emptySchema) {
                Log.w(TAG, "Steam returned an empty achievement schema; preserving queue")
                return Outcome(
                    0,
                    postponed = classified.postponed,
                    warning = combine(collectWarning, EMPTY_SCHEMA_WARNING),
                )
            }
            for (id in classified.missingFromSchema) {
                Log.w(TAG, "Achievement '$id' not found in Steam schema; removing from queue")
            }
            val pending = classified.pending
            val chosenSync = classified.chosenSync
            val postponed = classified.postponed
            if (classified.toDrop.isNotEmpty()) AchievementQueue.remove(queueFile, classified.toDrop)
            if (chosenSync.isEmpty()) return Outcome(0, pending, postponed, collectWarning)

            // Retry once if Steam says our stats CRC went stale between fetch and store.
            repeat(2) { attempt ->
                cancel.check()
                if (attempt > 0) {
                    snapshot = SteamConnection.await(steam.userStats.getUserStats(FACTORIO, steamId).toFuture())
                    if (snapshot.result != EResult.OK) {
                        Log.w(TAG, "getUserStats retry failed: ${snapshot.result}")
                        return Outcome(
                            0,
                            pending,
                            postponed + chosenSync.size,
                            combine(collectWarning, "Couldn't check Steam achievements (${snapshot.result})."),
                        )
                    }
                    locations = achievementLocations(snapshot.schemaKeyValues)
                    if (locations.isEmpty()) {
                        Log.w(TAG, "Steam returned an empty achievement schema on retry; preserving queue")
                        return Outcome(
                            0,
                            pending,
                            postponed + chosenSync.size,
                            combine(collectWarning, EMPTY_SCHEMA_WARNING),
                        )
                    }
                }
                val plan = plan(chosenSync.toSet(), snapshot.schemaKeyValues, snapshot.achievementBlocks, snapshot.stats)
                if (plan.updates.isEmpty()) {
                    AchievementQueue.remove(queueFile, chosenSync)
                    return Outcome(0, pending, postponed, collectWarning)
                }
                cancel.check()
                val stored = SteamConnection.await(
                    steam.userStatsWriter.storeUserStats(FACTORIO, steamId, snapshot.crcStats, plan.updates).toFuture()
                )
                if (stored.result == EResult.OK && !stored.statsOutOfDate && stored.failedValidation.isEmpty()) {
                    AchievementQueue.remove(queueFile, chosenSync)
                    return Outcome(plan.toUnlock.size, pending, postponed, collectWarning)
                }
                Log.w(TAG, "storeUserStats attempt ${attempt + 1}: result=${stored.result}, " +
                    "outOfDate=${stored.statsOutOfDate}, failedValidation=${stored.failedValidation}")
                if (!stored.statsOutOfDate || attempt == 1) {
                    return Outcome(
                        0,
                        pending,
                        postponed + chosenSync.size,
                        combine(collectWarning, "Steam didn't accept achievements (${stored.result})."),
                    )
                }
            }
            return Outcome(0, pending, postponed + chosenSync.size, collectWarning)
        } catch (e: Cancel.Cancelled) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Skipping achievement sync: ${e.message}", e)
            return Outcome(0, postponed = AchievementQueue.read(queueFile).size, warning = combine(collectWarning, "Couldn't reach Steam to sync achievements."))
        }
    }

    internal fun plan(
        localUnlocked: Set<String>,
        schemaKeyValues: KeyValue,
        blocks: List<AchievementBlocks>,
        stats: List<Stats>,
    ): Plan {
        val locations = achievementLocations(schemaKeyValues)
        if (locations.isEmpty()) return Plan(emptyList(), emptyList())

        val blockMasks = currentBlockMasks(locations, blocks, stats)
        val toUnlock = ArrayList<String>()
        val changedBlocks = LinkedHashSet<Int>()
        for (name in localUnlocked.sorted()) {
            val location = locations[name] ?: continue
            val bit = 1 shl location.bitIndex
            val current = blockMasks[location.statId] ?: 0
            if ((current and bit) != 0) continue
            blockMasks[location.statId] = current or bit
            changedBlocks += location.statId
            toUnlock += name
        }
        val updates = changedBlocks.sorted().map { statId -> statId to blockMasks.getValue(statId) }
        return Plan(toUnlock, updates)
    }

    internal fun unlockedIds(
        locations: Map<String, Location>,
        blocks: List<AchievementBlocks>,
        stats: List<Stats>,
    ): Set<String> {
        val blockMasks = currentBlockMasks(locations, blocks, stats)
        return buildSet {
            for ((name, loc) in locations) {
                val mask = blockMasks[loc.statId] ?: 0
                if ((mask and (1 shl loc.bitIndex)) != 0) add(name)
            }
        }
    }

    internal fun achievementLocations(schemaKeyValues: KeyValue, language: String = "english"): Map<String, Location> {
        val statsNode = schemaKeyValues["stats"]
        if (statsNode == KeyValue.INVALID) return emptyMap()
        val result = HashMap<String, Location>()
        for (entry in statsNode.children) {
            val statId = entry.name?.toIntOrNull() ?: continue
            val bits = entry["bits"]
            if (statId <= 0 || bits == KeyValue.INVALID) continue
            for (bitEntry in bits.children) {
                val bitIndex = bitEntry["bit"].asInteger(-1)
                val name = bitEntry["name"].value
                if (!name.isNullOrEmpty() && bitIndex in 0..31) {
                    val display = bitEntry["display"]
                    val displayName = display["name"][language].value?.takeIf { it.isNotBlank() }
                    val description = display["desc"][language].value?.takeIf { it.isNotBlank() }
                    result[name] = Location(statId, bitIndex, displayName, description)
                }
            }
        }
        return result
    }

    private fun currentBlockMasks(
        locations: Map<String, Location>,
        blocks: List<AchievementBlocks>,
        stats: List<Stats>,
    ): HashMap<Int, Int> {
        val achievementStatIds = locations.values.mapTo(HashSet()) { it.statId }
        val blockMasks = HashMap<Int, Int>()
        for (block in blocks) {
            var mask = 0
            for (i in 0 until minOf(block.unlockTime.size, 32)) {
                if (block.unlockTime[i] != 0) mask = mask or (1 shl i)
            }
            blockMasks[block.achievementId] = mask
        }
        for (stat in stats) {
            if (stat.statId in achievementStatIds) {
                blockMasks[stat.statId] = (blockMasks[stat.statId] ?: 0) or stat.statValue
            }
        }
        return blockMasks
    }

    internal class QueueClassification(
        val toDrop: List<String>,
        val missingFromSchema: List<String>,
        val pending: List<Item>,
        val chosenSync: List<String>,
        val postponed: Int,
        val emptySchema: Boolean = false,
    )

    internal fun classifyQueue(
        queued: List<String>,
        locations: Map<String, Location>,
        alreadyUnlocked: Set<String>,
        actions: Map<String, Action>,
        resolveIcon: (String) -> File? = { null },
    ): QueueClassification {
        if (locations.isEmpty()) {
            return QueueClassification(
                toDrop = emptyList(),
                missingFromSchema = emptyList(),
                pending = emptyList(),
                chosenSync = emptyList(),
                postponed = queued.size,
                emptySchema = true,
            )
        }
        val toDrop = ArrayList<String>()
        val missingFromSchema = ArrayList<String>()
        val pending = ArrayList<Item>()
        val chosenSync = ArrayList<String>()
        var postponed = 0
        for (id in queued) {
            val loc = locations[id]
            if (loc == null) {
                missingFromSchema += id
                toDrop += id
            } else if (id in alreadyUnlocked) {
                toDrop += id
            } else {
                when (actions[id]) {
                    Action.SYNC -> chosenSync += id
                    Action.DISCARD -> toDrop += id
                    Action.POSTPONE -> postponed++
                    null -> pending += Item(id, loc.displayName ?: readableName(id), loc.description, resolveIcon(id))
                }
            }
        }
        return QueueClassification(toDrop, missingFromSchema, pending, chosenSync, postponed)
    }

    internal fun readableName(id: String): String =
        id.split('-').filter { it.isNotEmpty() }.joinToString(" ") { part ->
            part.replaceFirstChar { it.uppercaseChar() }
        }

    private fun combine(first: String?, second: String?): String? =
        listOfNotNull(first, second).takeIf { it.isNotEmpty() }?.joinToString(" ")

    private const val EMPTY_SCHEMA_WARNING = "Couldn't read Steam's achievement list, so achievements weren't synced."
    private const val TAG = "SteamAchievements"
}
