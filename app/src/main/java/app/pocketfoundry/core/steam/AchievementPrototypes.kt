package app.pocketfoundry.core.steam

import app.pocketfoundry.core.runtime.Program
import app.pocketfoundry.core.system.Cancel
import app.pocketfoundry.core.system.Paths
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.Reader
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Extracts Factorio's official achievement prototype definitions once per installed game version by running
 * headless `factorio --dump-data` in a clean temporary write-data directory, streaming only `*achievement`
 * entries out of `script-output/data-raw-dump.json` via [JsonReader], and caching the compact JSON result.
 */
object AchievementPrototypes {
    data class Prototype(
        val type: String,
        val name: String,
        val amount: Double? = null,
        val distance: Double? = null,
        val minimumDistance: Double? = null,
        val minimumDamage: Double? = null,
        val minimumEnergyProduced: Double? = null,
        val moreThanManually: Boolean = false,
        val objectiveCondition: String? = null,
        val icon: String? = null,
    )

    class ProcessingCancelled : IOException("Achievement processing cancelled.")

    private const val CACHE_SCHEMA = 2
    private const val DUMP_TIMEOUT_SECONDS = 90L
    private const val CANCEL_POLL_MS = 250L
    private const val VERSION_HEADER = "; version=13\n"
    private const val DATA_RAW_DUMP = "script-output/data-raw-dump.json"

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val dumpLock = ReentrantLock()
    private val dumpDone = dumpLock.newCondition()
    @Volatile private var dumping = false
    private val activeCancel = AtomicReference<Cancel?>()

    val processing: Boolean get() = dumping && activeCancel.get()?.asked != true

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    /** Cancels only the currently running headless Factorio data dump, postponing achievement sync. */
    fun cancelProcessing() {
        val cancel = activeCancel.get() ?: return
        val wasAsked = cancel.asked
        cancel.ask()
        if (!wasAsked) notifyListeners()
    }

    private fun notifyListeners() {
        listeners.forEach { it() }
    }

    /** Identifies the installed base + official DLC versions under [gameReadData] so updates invalidate the cache. */
    fun versionSignature(gameReadData: File): String {
        val dirs = gameReadData.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedBy { it.name }
            .orEmpty()
        val parts = ArrayList<String>()
        for (dir in dirs) {
            val info = File(dir, "info.json")
            if (!info.isFile) continue
            val version = runCatching { JSONObject(info.readText(Charsets.UTF_8)).optString("version") }.getOrNull()
            if (!version.isNullOrBlank()) parts += "${dir.name}:$version"
        }
        return parts.joinToString(",")
    }

    /** Returns cached prototypes if [cacheFile] exists and matches [gameReadData]'s version signature. */
    fun loadCached(cacheFile: File, gameReadData: File): Map<String, Prototype>? {
        val signature = versionSignature(gameReadData)
        if (signature.isEmpty()) return null
        return loadCachedForSignature(cacheFile, signature)
    }

    /**
     * Loads cached prototypes matching [paths.gameReadData], or runs headless `factorio --dump-data` once to
     * rebuild the cache. Deletes the temporary `write-data` directory (including the full `data-raw-dump.json`).
     * Cancelling via [cancelProcessing] throws [ProcessingCancelled] without cancelling [cancel].
     */
    fun loadOrDump(
        paths: Paths,
        cancel: Cancel,
        onDump: () -> Unit = {},
        dump: (Paths, File, Cancel) -> Program.Exit = { p, dir, dumpCancel -> runDumpData(p, dir, dumpCancel, cancel) },
    ): Map<String, Prototype> {
        val signature = versionSignature(paths.gameReadData)
        if (signature.isEmpty()) throw IOException("Couldn't determine Factorio version from ${paths.gameReadData}.")
        loadCachedForSignature(paths.achievementsPrototypes, signature)?.let { return it }

        val dumpCancel = Cancel()
        val dumpDir = paths.achievementDumpDir
        dumpLock.withLock {
            while (dumping) {
                cancel.check()
                if (dumpCancel.asked) throw ProcessingCancelled()
                try {
                    dumpDone.await(CANCEL_POLL_MS, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Interrupted while waiting for Factorio data dump.", e)
                }
            }
            loadCachedForSignature(paths.achievementsPrototypes, signature)?.let { return it }
            cancel.check()
            activeCancel.set(dumpCancel)
            dumping = true
        }
        notifyListeners()
        try {
            onDump()
            cancel.check()
            if (dumpCancel.asked) throw ProcessingCancelled()
            dumpDir.deleteRecursively()
            if (!dumpDir.mkdirs()) throw IOException("Couldn't create temporary folder for Factorio data dump.")
            val exit = dump(paths, dumpDir, dumpCancel)
            cancel.check()
            if (dumpCancel.asked) throw ProcessingCancelled()
            if (exit.status != 0) throw IOException("Factorio --dump-data exited with $exit.")
            val rawDump = File(dumpDir, DATA_RAW_DUMP)
            if (!rawDump.isFile) throw IOException("Factorio --dump-data didn't produce $DATA_RAW_DUMP.")
            val prototypes = extractFromDataRawDump(rawDump)
            if (prototypes.isEmpty()) throw IOException("No achievement prototypes found in data dump.")
            saveCache(paths.achievementsPrototypes, signature, prototypes)
            return prototypes
        } finally {
            dumpDir.deleteRecursively()
            dumpLock.withLock {
                dumping = false
                activeCancel.compareAndSet(dumpCancel, null)
                dumpDone.signalAll()
            }
            notifyListeners()
        }
    }

    /** Streams a Factorio `data-raw-dump.json`, skipping every top-level section that doesn't end with `achievement`. */
    fun extractFromDataRawDump(file: File): Map<String, Prototype> =
        file.bufferedReader(Charsets.UTF_8, 64 * 1024).use(::extractFromDataRawDump)

    fun extractFromDataRawDump(reader: Reader): Map<String, Prototype> {
        val result = LinkedHashMap<String, Prototype>()
        try {
            JsonReader(reader).use { json ->
                json.beginObject()
                while (json.hasNext()) {
                    val sectionName = json.nextName()
                    if (sectionName.endsWith("achievement") && json.peek() == JsonToken.BEGIN_OBJECT) {
                        json.beginObject()
                        while (json.hasNext()) {
                            val entryKey = json.nextName()
                            if (json.peek() == JsonToken.BEGIN_OBJECT) {
                                val proto = readPrototype(json, defaultType = sectionName, defaultName = entryKey)
                                result[proto.name] = proto
                            } else {
                                json.skipValue()
                            }
                        }
                        json.endObject()
                    } else {
                        json.skipValue()
                    }
                }
                json.endObject()
            }
        } catch (e: IllegalStateException) {
            throw IOException("Malformed Factorio data dump: ${e.message}", e)
        }
        return result
    }

    /** Parses Factorio energy strings such as "10GJ", "500MJ", or "2.5kJ" into joules. */
    internal fun parseEnergyJoules(raw: String): Double? {
        val match = ENERGY_REGEX.matchEntire(raw.trim()) ?: return null
        val value = match.groupValues[1].toDoubleOrNull() ?: return null
        val multiplier = SI_PREFIXES[match.groupValues[2]] ?: return null
        return value * multiplier
    }

    /** Resolves a Factorio icon path such as "__base__/graphics/achievement/x.png" under [gameReadData]. */
    fun resolveIcon(gameReadData: File, icon: String?): File? {
        if (icon.isNullOrBlank()) return null
        val match = MOD_PATH_REGEX.matchEntire(icon) ?: return null
        return runCatching {
            val file = File(File(gameReadData, match.groupValues[1]), match.groupValues[2]).canonicalFile
            val root = gameReadData.canonicalFile
            file.takeIf { it.isFile && it.path.startsWith(root.path + File.separator) }
        }.getOrNull()
    }

    private fun readPrototype(json: JsonReader, defaultType: String, defaultName: String): Prototype {
        var type = defaultType
        var name = defaultName
        var amount: Double? = null
        var distance: Double? = null
        var minimumDistance: Double? = null
        var minimumDamage: Double? = null
        var minimumEnergyProduced: Double? = null
        var moreThanManually = false
        var objectiveCondition: String? = null
        var icon: String? = null

        json.beginObject()
        while (json.hasNext()) {
            when (json.nextName()) {
                "type" -> type = readStringOrSkip(json) ?: type
                "name" -> name = readStringOrSkip(json) ?: name
                "amount" -> amount = readDoubleOrSkip(json)
                "distance" -> distance = readDoubleOrSkip(json)
                "minimum_distance" -> minimumDistance = readDoubleOrSkip(json)
                "minimum_damage" -> minimumDamage = readDoubleOrSkip(json)
                "minimum_energy_produced" -> minimumEnergyProduced = readStringOrSkip(json)?.let(::parseEnergyJoules)
                "more_than_manually" -> moreThanManually = readBooleanOrSkip(json) ?: false
                "objective_condition" -> objectiveCondition = readStringOrSkip(json)
                "icon" -> icon = readStringOrSkip(json)
                else -> json.skipValue()
            }
        }
        json.endObject()

        return Prototype(
            type = type,
            name = name,
            amount = amount,
            distance = distance,
            minimumDistance = minimumDistance,
            minimumDamage = minimumDamage,
            minimumEnergyProduced = minimumEnergyProduced,
            moreThanManually = moreThanManually,
            objectiveCondition = objectiveCondition,
            icon = icon,
        )
    }

    private fun readStringOrSkip(json: JsonReader): String? =
        if (json.peek() == JsonToken.STRING) json.nextString().takeIf { it.isNotEmpty() }
        else { json.skipValue(); null }

    private fun readDoubleOrSkip(json: JsonReader): Double? =
        if (json.peek() == JsonToken.NUMBER) json.nextDouble().takeIf { !it.isNaN() }
        else { json.skipValue(); null }

    private fun readBooleanOrSkip(json: JsonReader): Boolean? =
        if (json.peek() == JsonToken.BOOLEAN) json.nextBoolean()
        else { json.skipValue(); null }

    private fun runDumpData(paths: Paths, dumpDir: File, dumpCancel: Cancel, parentCancel: Cancel): Program.Exit {
        if (!paths.gameBinary.isFile) throw IOException("Factorio binary not found.")
        val config = File(dumpDir, "config.ini")
        config.writeText(
            VERSION_HEADER +
                "[path]\n" +
                "read-data=${paths.gameReadData.path}\n" +
                "write-data=${dumpDir.path}\n"
        )
        paths.achievementDumpLog.parentFile?.mkdirs()
        // --dump-data runs headlessly without opening a window or audio device; clear display env explicitly.
        val headlessEnv = mapOf(
            "DISPLAY" to "",
            "SDL_VIDEODRIVER" to "dummy",
            "SDL_AUDIODRIVER" to "dummy",
        )
        val program = Program.start(
            paths,
            listOf(paths.gameBinary.path, "--config", config.path, "--dump-data"),
            paths.achievementDumpLog,
            environment = headlessEnv,
        )
        val deadline = System.nanoTime() + DUMP_TIMEOUT_SECONDS * 1_000_000_000L
        while (true) {
            if (parentCancel.asked || dumpCancel.asked) {
                program.kill()
                program.waitFor(1, TimeUnit.SECONDS)
                parentCancel.check()
                throw ProcessingCancelled()
            }
            program.waitFor(CANCEL_POLL_MS, TimeUnit.MILLISECONDS)?.let {
                parentCancel.check()
                if (dumpCancel.asked) throw ProcessingCancelled()
                return it
            }
            if (System.nanoTime() >= deadline) {
                program.kill()
                program.waitFor(1, TimeUnit.SECONDS)
                throw IOException("Factorio --dump-data timed out after ${DUMP_TIMEOUT_SECONDS}s.")
            }
        }
    }

    private fun loadCachedForSignature(cacheFile: File, expectedVersion: String): Map<String, Prototype>? {
        if (!cacheFile.isFile) return null
        return runCatching {
            val root = JSONObject(cacheFile.readText(Charsets.UTF_8))
            if (root.optInt("schema") != CACHE_SCHEMA) return null
            if (root.optString("version") != expectedVersion) return null
            val table = root.optJSONObject("achievements") ?: return null
            val result = LinkedHashMap<String, Prototype>()
            val keys = table.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                val obj = table.optJSONObject(name) ?: continue
                val type = obj.optString("type")
                if (type.isEmpty()) continue
                result[name] = Prototype(
                    type = type,
                    name = name,
                    amount = obj.optDoubleOrNull("amount"),
                    distance = obj.optDoubleOrNull("distance"),
                    minimumDistance = obj.optDoubleOrNull("minimum_distance"),
                    minimumDamage = obj.optDoubleOrNull("minimum_damage"),
                    minimumEnergyProduced = obj.optDoubleOrNull("minimum_energy_produced"),
                    moreThanManually = obj.optBoolean("more_than_manually", false),
                    objectiveCondition = obj.optStringOrNull("objective_condition"),
                    icon = obj.optStringOrNull("icon"),
                )
            }
            result.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun saveCache(cacheFile: File, version: String, prototypes: Map<String, Prototype>) {
        val achievements = JSONObject()
        for ((name, proto) in prototypes) {
            val obj = JSONObject().put("type", proto.type)
            proto.amount?.let { obj.put("amount", it) }
            proto.distance?.let { obj.put("distance", it) }
            proto.minimumDistance?.let { obj.put("minimum_distance", it) }
            proto.minimumDamage?.let { obj.put("minimum_damage", it) }
            proto.minimumEnergyProduced?.let { obj.put("minimum_energy_produced", it) }
            if (proto.moreThanManually) obj.put("more_than_manually", true)
            proto.objectiveCondition?.let { obj.put("objective_condition", it) }
            proto.icon?.let { obj.put("icon", it) }
            achievements.put(name, obj)
        }
        val root = JSONObject()
            .put("schema", CACHE_SCHEMA)
            .put("version", version)
            .put("achievements", achievements)
        cacheFile.parentFile?.mkdirs()
        val part = File(cacheFile.path + ".part")
        part.writeText(root.toString(), Charsets.UTF_8)
        if (!part.renameTo(cacheFile)) {
            cacheFile.writeText(root.toString(), Charsets.UTF_8)
            part.delete()
        }
    }

    private fun JSONObject.optDoubleOrNull(key: String): Double? =
        if (!has(key) || isNull(key)) null else optDouble(key).takeIf { !it.isNaN() }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private val MOD_PATH_REGEX = Regex("""^__([^/]+)__/(.+)$""")
    private val ENERGY_REGEX = Regex("""^([0-9]+(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)\s*([kKMGTPEZY]?)[jJ]$""")
    private val SI_PREFIXES = mapOf(
        "" to 1.0,
        "k" to 1e3,
        "K" to 1e3,
        "M" to 1e6,
        "G" to 1e9,
        "T" to 1e12,
        "P" to 1e15,
        "E" to 1e18,
        "Z" to 1e21,
        "Y" to 1e24,
    )
}
