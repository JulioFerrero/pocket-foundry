package app.pocketfoundry.core.steam

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** Thrown when Factorio's achievements.dat doesn't match the documented 2.x format. */
class UnparseableAchievements(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Parses Factorio 2.x's local achievements.dat (read-only) and evaluates completion using prototype definitions
 * loaded dynamically from Factorio's own data/<mod>/prototypes/achievements.lua (via [AchievementPrototypes]).
 *
 * Record payload sizes and completion semantics are verified against Factorio 2.1.28 linux-arm64
 * (Achievement::save() / gained() / onPlayerWon()).
 */
object AchievementsDat {
    class Record(val type: String, val name: String, val payload: ByteArray)

    // Payload sizes in bytes per Factorio 2.x record type.
    private val PAYLOAD_SIZES = mapOf(
        "achievement" to 0,
        "build-entity-achievement" to 4,
        "change-surface-achievement" to 1,
        "combat-robot-count-achievement" to 4,
        "complete-objective-achievement" to 0,
        "construct-with-robots-achievement" to 8,
        "create-platform-achievement" to 4,
        "deconstruct-with-robots-achievement" to 4,
        "deliver-by-robots-achievement" to 4,
        "deplete-resource-achievement" to 4,
        "destroy-cliff-achievement" to 4,
        "dont-build-entity-achievement" to 5,
        "dont-craft-manually-achievement" to 4,
        "dont-kill-manually-achievement" to 2,
        "dont-research-before-researching-achievement" to 2,
        "dont-use-entity-in-energy-production-achievement" to 8,
        "equip-armor-achievement" to 4,
        "group-attack-achievement" to 4,
        "kill-achievement" to 8,
        "module-transfer-achievement" to 4,
        "place-equipment-achievement" to 4,
        "player-damaged-achievement" to 5,
        "produce-achievement" to 8,
        "produce-per-hour-achievement" to 8,
        "research-achievement" to 0,
        "research-with-science-pack-achievement" to 4,
        "shoot-achievement" to 4,
        "space-connection-distance-traveled-achievement" to 4,
        "train-path-achievement" to 8,
        "use-entity-in-energy-production-achievement" to 5,
        "use-item-achievement" to 4,
    )

    // 0-byte record types: presence in the content section means the achievement was earned.
    private val RECORD_ONLY_TYPES = setOf(
        "achievement",
        "complete-objective-achievement",
        "research-achievement",
    )

    private val DOUBLE_AMOUNT_TYPES = setOf(
        "produce-achievement",
        "produce-per-hour-achievement",
        "kill-achievement",
    )

    private val U32_AMOUNT_TYPES = setOf(
        "combat-robot-count-achievement",
        "deconstruct-with-robots-achievement",
        "deliver-by-robots-achievement",
        "build-entity-achievement",
        "create-platform-achievement",
        "deplete-resource-achievement",
        "destroy-cliff-achievement",
        "equip-armor-achievement",
        "group-attack-achievement",
        "module-transfer-achievement",
        "place-equipment-achievement",
        "research-with-science-pack-achievement",
        "shoot-achievement",
        "use-item-achievement",
    )

    fun parse(file: File): List<Record> = parse(file.readBytes())

    fun parse(data: ByteArray): List<Record> {
        val reader = Reader(data)
        val major = reader.u16()
        val minor = reader.u16()
        val patch = reader.u16()
        reader.u16() // dev
        if (major != 2) throw UnparseableAchievements("Unsupported achievements.dat version $major.$minor.$patch")
        val flag = reader.u8()
        if (flag > 1) throw UnparseableAchievements("Invalid header flag $flag in achievements.dat")

        // Header table: type name -> (achievement id, index). Only the trailing list references the indices.
        val groups = reader.u16()
        repeat(groups) {
            reader.spaceOptimizedString()
            val entries = reader.u16()
            repeat(entries) {
                reader.spaceOptimizedString()
                reader.u16()
            }
        }

        val recordCount = reader.u32Long()
        if (recordCount > reader.remaining) {
            throw UnparseableAchievements("achievements.dat record count $recordCount exceeds remaining bytes")
        }
        val records = ArrayList<Record>(recordCount.toInt())
        repeat(recordCount.toInt()) {
            val type = reader.spaceOptimizedString()
            val name = reader.spaceOptimizedString()
            val size = PAYLOAD_SIZES[type]
                ?: throw UnparseableAchievements("Unknown achievement type '$type'")
            records += Record(type, name, reader.bytes(size))
        }

        // Trailing list of tracked achievement indices.
        val trackedCount = reader.u32Long()
        if (trackedCount * 2L > reader.remaining) {
            throw UnparseableAchievements("achievements.dat tracked count $trackedCount exceeds remaining bytes")
        }
        reader.skip((trackedCount * 2L).toInt())

        if (reader.remaining != 0) {
            throw UnparseableAchievements("Unexpected data after byte ${reader.offset} of achievements.dat")
        }
        return records
    }

    fun unlocked(records: List<Record>, prototypes: Map<String, AchievementPrototypes.Prototype>): Set<String> = buildSet {
        for (record in records) {
            if (isUnlocked(record, prototypes[record.name])) add(record.name)
        }
    }

    /** Returns achievements that transitioned from absent/incomplete in [before] to completed in [after]. */
    fun diff(
        before: List<Record>,
        after: List<Record>,
        prototypes: Map<String, AchievementPrototypes.Prototype>,
    ): Set<String> {
        val previousByName = before.associateBy { it.name }
        return buildSet {
            for (record in after) {
                val proto = prototypes[record.name]
                val previous = previousByName[record.name]
                if (isUnlocked(record, proto) && (previous == null || !isUnlocked(previous, proto))) {
                    add(record.name)
                }
            }
        }
    }

    internal fun isUnlocked(record: Record, proto: AchievementPrototypes.Prototype?): Boolean {
        val payload = record.payload
        if (record.type in RECORD_ONLY_TYPES) return true
        return when (record.type) {
            "change-surface-achievement" -> payload[0] != 0.toByte()
            // +0x11 bool gained (byte 0), +0x14 u32 unused/counter (bytes 1..4)
            "use-entity-in-energy-production-achievement" -> payload[0] != 0.toByte()
            // +0x11 bool failed (byte 0), +0x12 bool gained (byte 1)
            "dont-kill-manually-achievement" -> payload[1] != 0.toByte()
            // +0x11 bool gained (byte 0), +0x12 bool failed (byte 1)
            "dont-research-before-researching-achievement" -> payload[0] != 0.toByte()
            // Absent from global achievements.dat before gained; +0x14 u32 manual craft count (bytes 0..3)
            "dont-craft-manually-achievement" -> {
                val maxCrafts = proto?.amount ?: return false
                u32Le(payload, 0).toDouble() <= maxCrafts
            }
            // +0x11 bool gained (byte 0, late-research objectives), +0x14 u32 forbidden build count (bytes 1..4)
            "dont-build-entity-achievement" -> {
                if (proto == null) return false
                if (proto.objectiveCondition == "late-research") payload[0] != 0.toByte()
                else u32Le(payload, 1) == 0u
            }
            // +0x18 double energy produced (bytes 0..7)
            "dont-use-entity-in-energy-production-achievement" -> {
                if (proto == null) return false
                val value = doubleLe(payload, 0)
                val minEnergy = proto.minimumEnergyProduced
                if (minEnergy != null) !value.isNaN() && value >= minEnergy
                else value == 0.0
            }
            // +0x14 u32 robot constructions (bytes 0..3), +0x18 u32 manual constructions (bytes 4..7)
            "construct-with-robots-achievement" -> {
                if (proto == null) return false
                if (proto.moreThanManually) u32Le(payload, 0) > u32Le(payload, 4)
                else u32Le(payload, 0).toDouble() >= (proto.amount ?: 1.0)
            }
            // +0x14 float damage (bytes 0..3), +0x18 bool condition satisfied (byte 4)
            "player-damaged-achievement" -> {
                if (proto == null) return false
                val damage = floatLe(payload, 0)
                val minDamage = (proto.minimumDamage ?: 0.0).toFloat()
                payload[4] != 0.toByte() && !damage.isNaN() && damage >= minDamage
            }
            "train-path-achievement" -> {
                val threshold = proto?.minimumDistance ?: return false
                val value = doubleLe(payload, 0)
                !value.isNaN() && value >= threshold
            }
            "space-connection-distance-traveled-achievement" -> {
                val threshold = proto?.distance ?: return false
                u32Le(payload, 0).toDouble() >= threshold
            }
            in DOUBLE_AMOUNT_TYPES -> {
                if (proto == null) return false
                val value = doubleLe(payload, 0)
                !value.isNaN() && value >= (proto.amount ?: 1.0)
            }
            in U32_AMOUNT_TYPES -> {
                if (proto == null) return false
                u32Le(payload, 0).toDouble() >= (proto.amount ?: 1.0)
            }
            else -> false
        }
    }

    private fun u32Le(bytes: ByteArray, offset: Int): UInt =
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int.toUInt()

    private fun floatLe(bytes: ByteArray, offset: Int): Float =
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).float

    private fun doubleLe(bytes: ByteArray, offset: Int): Double =
        ByteBuffer.wrap(bytes, offset, 8).order(ByteOrder.LITTLE_ENDIAN).double

    private class Reader(private val data: ByteArray) {
        var offset = 0
            private set
        val remaining get() = data.size - offset
        private val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)

        private fun need(size: Int) {
            if (size < 0 || size > remaining) throw UnparseableAchievements("achievements.dat ends early")
        }

        fun u8(): Int {
            need(1)
            return data[offset++].toInt() and 0xFF
        }

        fun u16(): Int {
            need(2)
            val value = (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
            offset += 2
            return value
        }

        fun u32Long(): Long {
            need(4)
            val value = ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int.toUInt().toLong()
            offset += 4
            return value
        }

        fun skip(size: Int) {
            need(size)
            offset += size
        }

        fun bytes(size: Int): ByteArray {
            need(size)
            return data.copyOfRange(offset, offset + size).also { offset += size }
        }

        fun spaceOptimizedString(): String {
            val short = u8()
            val length = if (short == 255) {
                val long = u32Long()
                if (long > remaining) throw UnparseableAchievements("achievements.dat string length $long exceeds file")
                long.toInt()
            } else {
                short
            }
            val raw = bytes(length)
            return try {
                decoder.reset().decode(ByteBuffer.wrap(raw)).toString()
            } catch (e: CharacterCodingException) {
                throw UnparseableAchievements("Invalid UTF-8 string in achievements.dat", e)
            }
        }
    }
}
