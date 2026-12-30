package app.pocketfoundry.core.steam

import android.util.Log
import app.pocketfoundry.core.steam.CloudSaves.FACTORIO
import app.pocketfoundry.core.system.Cancel
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.handlers.steamuserstats.AchievementBlocks
import `in`.dragonbra.javasteam.steam.handlers.steamuserstats.Stats
import `in`.dragonbra.javasteam.types.KeyValue
import java.io.File

/** Unlocks queued Factorio achievements on Steam via JavaSteam's user stats messages. */
object AchievementSync {
    internal data class Location(val statId: Int, val bitIndex: Int, val displayName: String?)

    internal class Plan(
        val updates: List<Pair<Int, Int>>,
        val unlocked: List<String>,
        val alreadyUnlocked: List<String>,
        val missingFromSchema: List<String>,
    )

    internal data class StatsSnapshot(
        val result: EResult,
        val crcStats: Int = 0,
        val schemaKeyValues: KeyValue = KeyValue(),
        val achievementBlocks: List<AchievementBlocks> = emptyList(),
        val stats: List<Stats> = emptyList(),
    )

    internal data class StoreOutcome(
        val result: EResult,
        val statsOutOfDate: Boolean = false,
        val failedValidation: List<Int> = emptyList(),
    )

    class Outcome(val unlocked: List<String>, val warning: String? = null)

    /** Serializes live unlock flushes against CloudSync so two ClientStoreUserStats2 writes never overlap. */
    internal val flushLock = Any()

    fun flushQueue(queueFile: File, steam: SteamConnection, cancel: Cancel): Outcome {
        val steamId = steam.steamId ?: return Outcome(
            emptyList(),
            warning = "Steam didn't report an account ID, so achievements weren't synced.",
        )
        return flushQueue(
            queueFile = queueFile,
            fetch = {
                val cb = SteamConnection.await(steam.userStats.getUserStats(FACTORIO, steamId).toFuture())
                StatsSnapshot(cb.result, cb.crcStats, cb.schemaKeyValues, cb.achievementBlocks, cb.stats)
            },
            store = { crcStats, updates ->
                val cb = SteamConnection.await(
                    steam.userStatsWriter.storeUserStats(FACTORIO, steamId, crcStats, updates).toFuture()
                )
                StoreOutcome(cb.result, cb.statsOutOfDate, cb.failedValidation)
            },
            cancel = cancel,
        )
    }

    internal fun flushQueue(
        queueFile: File,
        fetch: () -> StatsSnapshot,
        store: (crcStats: Int, updates: List<Pair<Int, Int>>) -> StoreOutcome,
        cancel: Cancel,
        log: (warn: Boolean, message: String) -> Unit = { warn, msg -> if (warn) Log.w(TAG, msg) else Log.i(TAG, msg) },
    ): Outcome = synchronized(flushLock) {
        val pending = AchievementQueue.read(queueFile)
        if (pending.isEmpty()) return Outcome(emptyList())
        log(false, "Flushing ${pending.size} achievement(s) to Steam")

        // Retry once if Steam says our stats CRC went stale between fetch and store.
        repeat(2) { attempt ->
            cancel.check()
            val snapshot = fetch()
            if (snapshot.result != EResult.OK) {
                log(true, "getUserStats failed: ${snapshot.result}")
                return Outcome(emptyList(), warning = "Couldn't check Steam achievements (${snapshot.result}).")
            }
            val locations = achievementLocations(snapshot.schemaKeyValues)
            if (locations.isEmpty()) {
                log(true, "Steam returned an empty achievement schema; preserving queue")
                return Outcome(emptyList(), warning = EMPTY_SCHEMA_WARNING)
            }

            val plan = plan(pending, locations, snapshot.achievementBlocks, snapshot.stats)
            for (id in plan.missingFromSchema) {
                log(true, "Achievement '$id' not found in Steam schema; removing from queue")
            }
            if (plan.alreadyUnlocked.isNotEmpty()) {
                log(false, "Already unlocked on Steam: ${plan.alreadyUnlocked.joinToString(", ")}")
            }
            val dropNow = plan.missingFromSchema + plan.alreadyUnlocked
            if (plan.updates.isEmpty()) {
                AchievementQueue.remove(queueFile, dropNow)
                return Outcome(emptyList())
            }

            log(false, "Sending ${plan.unlocked.size} achievement unlock(s) [${plan.unlocked.joinToString(", ")}] (crc=${snapshot.crcStats})")
            cancel.check()
            val response = store(snapshot.crcStats, plan.updates)
            when {
                response.result == EResult.OK -> {
                    val failedBlocks = response.failedValidation.toSet()
                    if (failedBlocks.isNotEmpty()) log(true, "storeUserStats failedValidation=$failedBlocks")
                    val confirmedIds = plan.unlocked.filter { locations[it]?.statId !in failedBlocks }
                    AchievementQueue.remove(queueFile, dropNow + confirmedIds)
                    val names = confirmedIds.map { id -> locations[id]?.displayName ?: id }
                    if (confirmedIds.isNotEmpty()) {
                        log(false, "Steam confirmed ${confirmedIds.size} achievement unlock(s): ${names.joinToString(", ")}")
                    }
                    val warning = if (confirmedIds.size < plan.unlocked.size) {
                        "Some Steam achievements couldn't be validated and will be retried."
                    } else {
                        null
                    }
                    return Outcome(names, warning)
                }
                response.statsOutOfDate && attempt == 0 -> {
                    log(false, "Steam reported stats out of date; retrying achievement unlock")
                }
                else -> {
                    log(true, "storeUserStats failed: ${response.result} (failedValidation=${response.failedValidation})")
                    AchievementQueue.remove(queueFile, dropNow)
                    return Outcome(emptyList(), warning = "Couldn't unlock Steam achievements (${response.result}).")
                }
            }
        }
        return Outcome(emptyList(), warning = "Couldn't unlock Steam achievements.")
    }

    internal fun achievementLocations(schemaKeyValues: KeyValue, language: String = "english"): Map<String, Location> {
        val statsNode = schemaKeyValues["stats"]
        if (statsNode == KeyValue.INVALID) return emptyMap()
        val result = HashMap<String, Location>()
        for (entry in statsNode.children) {
            val statId = entry.name?.toIntOrNull() ?: continue
            val bits = entry["bits"]
            if (statId < 0 || bits == KeyValue.INVALID) continue
            for (bitEntry in bits.children) {
                val bitIndex = bitEntry["bit"].asInteger(bitEntry.name?.toIntOrNull() ?: -1)
                val name = bitEntry["name"].value
                if (!name.isNullOrEmpty() && bitIndex in 0..31) {
                    val nameNode = bitEntry["display"]["name"]
                    val displayName = nameNode[language].value?.takeIf { it.isNotBlank() }
                        ?: nameNode.value?.takeIf { it.isNotBlank() }
                        ?: nameNode.children.firstOrNull {
                            !it.name.equals("token", ignoreCase = true) && !it.value.isNullOrBlank()
                        }?.value
                    result[name] = Location(statId, bitIndex, displayName)
                }
            }
        }
        return result
    }

    internal fun unlockedIds(
        locations: Map<String, Location>,
        blocks: List<AchievementBlocks>,
        stats: List<Stats>,
    ): Set<String> {
        val masks = currentBlockMasks(locations, blocks, stats)
        return locations.entries
            .filter { (_, loc) -> ((masks[loc.statId] ?: 0) and (1 shl loc.bitIndex)) != 0 }
            .mapTo(HashSet()) { it.key }
    }

    internal fun plan(
        toUnlock: Collection<String>,
        schemaKeyValues: KeyValue,
        blocks: List<AchievementBlocks>,
        stats: List<Stats>,
    ): Plan = plan(toUnlock, achievementLocations(schemaKeyValues), blocks, stats)

    internal fun plan(
        toUnlock: Collection<String>,
        locations: Map<String, Location>,
        blocks: List<AchievementBlocks>,
        stats: List<Stats>,
    ): Plan {
        val blockMasks = currentBlockMasks(locations, blocks, stats)
        val updatedMasks = LinkedHashMap<Int, Int>()
        val unlocked = ArrayList<String>()
        val alreadyUnlocked = ArrayList<String>()
        val missing = ArrayList<String>()

        for (id in toUnlock.distinct()) {
            val loc = locations[id]
            if (loc == null) {
                missing += id
                continue
            }
            val currentMask = updatedMasks[loc.statId] ?: blockMasks[loc.statId] ?: 0
            val bit = 1 shl loc.bitIndex
            if ((currentMask and bit) == 0) {
                updatedMasks[loc.statId] = currentMask or bit
                unlocked += id
            } else {
                alreadyUnlocked += id
            }
        }

        val updates = updatedMasks.entries.map { (statId, mask) -> statId to mask }
        return Plan(updates, unlocked, alreadyUnlocked, missing)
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
            blockMasks[block.achievementId] = (blockMasks[block.achievementId] ?: 0) or mask
        }
        for (stat in stats) {
            if (stat.statId in achievementStatIds) {
                blockMasks[stat.statId] = (blockMasks[stat.statId] ?: 0) or stat.statValue
            }
        }
        return blockMasks
    }

    private const val EMPTY_SCHEMA_WARNING = "Couldn't read Steam's achievement list, so achievements weren't synced."
    private const val TAG = "SteamAchievements"
}
