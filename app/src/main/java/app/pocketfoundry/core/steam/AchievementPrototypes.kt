package app.pocketfoundry.core.steam

import app.pocketfoundry.core.runtime.Program
import app.pocketfoundry.core.system.Cancel
import app.pocketfoundry.core.system.Paths
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.Reader

/**
 * Extracts Factorio's official achievement prototype definitions once per installed game version by running
 * `factorio --dump-data` in a clean temporary write-data directory, stream-filtering only `*achievement`
 * entries out of `script-output/data-raw-dump.json`, and caching the compact result as JSON.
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
    )

    private const val DUMP_TIMEOUT_SECONDS = 90L
    private const val VERSION_HEADER = "; version=13\n"
    private const val DATA_RAW_DUMP = "script-output/data-raw-dump.json"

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
     * Loads cached prototypes matching [paths.gameReadData], or runs `factorio --dump-data` once to rebuild
     * the cache. Deletes the temporary `write-data` directory (including the full `data-raw-dump.json`).
     */
    fun loadOrDump(
        paths: Paths,
        cancel: Cancel,
        onDump: () -> Unit = {},
        dump: (Paths, File, Cancel) -> Program.Exit = ::runDumpData,
    ): Map<String, Prototype> {
        val signature = versionSignature(paths.gameReadData)
        if (signature.isEmpty()) throw IOException("Couldn't determine Factorio version from ${paths.gameReadData}.")
        loadCachedForSignature(paths.achievementsPrototypes, signature)?.let { return it }

        onDump()
        val dumpDir = paths.achievementDumpDir
        dumpDir.deleteRecursively()
        if (!dumpDir.mkdirs()) throw IOException("Couldn't create temporary folder for Factorio data dump.")
        try {
            val exit = dump(paths, dumpDir, cancel)
            if (exit.status != 0) throw IOException("Factorio --dump-data exited with $exit.")
            val rawDump = File(dumpDir, DATA_RAW_DUMP)
            if (!rawDump.isFile) throw IOException("Factorio --dump-data didn't produce $DATA_RAW_DUMP.")
            val prototypes = extractFromDataRawDump(rawDump)
            if (prototypes.isEmpty()) throw IOException("No achievement prototypes found in data dump.")
            saveCache(paths.achievementsPrototypes, signature, prototypes)
            return prototypes
        } finally {
            dumpDir.deleteRecursively()
        }
    }

    /**
     * Streams a Factorio `data-raw-dump.json` file, skipping every top-level section that doesn't end with
     * `achievement` without loading the multi-MB dump into memory.
     */
    fun extractFromDataRawDump(file: File): Map<String, Prototype> =
        file.bufferedReader(Charsets.UTF_8, 64 * 1024).use(::extractFromDataRawDump)

    fun extractFromDataRawDump(reader: Reader): Map<String, Prototype> {
        val input = if (reader is BufferedReader) reader else BufferedReader(reader)
        val result = LinkedHashMap<String, Prototype>()
        val first = nextNonWhitespace(input)
        if (first != '{'.code) throw IOException("Unexpected start of data-raw-dump.json")

        var ch = nextNonWhitespace(input)
        if (ch == '}'.code) return result
        while (ch != -1) {
            if (ch != '"'.code) throw IOException("Expected top-level key in data-raw-dump.json")
            val key = readJsonString(input)
            if (nextNonWhitespace(input) != ':'.code) throw IOException("Expected ':' after '$key' in data-raw-dump.json")
            val valStart = nextNonWhitespace(input)
            if (key.endsWith("achievement") && valStart == '{'.code) {
                val sectionText = readRawValue(input, valStart)
                val section = try {
                    JSONObject(sectionText)
                } catch (e: JSONException) {
                    throw IOException("Invalid JSON in '$key' section of data-raw-dump.json", e)
                }
                val names = section.keys()
                while (names.hasNext()) {
                    val name = names.next()
                    val obj = section.optJSONObject(name) ?: continue
                    val proto = prototypeFromJson(obj, defaultType = key, defaultName = name)
                    result[proto.name] = proto
                }
            } else {
                skipValue(input, valStart)
            }
            ch = nextNonWhitespace(input)
            when (ch) {
                ','.code -> ch = nextNonWhitespace(input)
                '}'.code -> return result
                else -> throw IOException("Unexpected token after '$key' in data-raw-dump.json")
            }
        }
        throw IOException("Truncated data-raw-dump.json")
    }

    /** Parses Factorio energy strings such as "10GJ", "500MJ", or "2.5kJ" into joules. */
    internal fun parseEnergyJoules(raw: String): Double? {
        val match = ENERGY_REGEX.matchEntire(raw.trim()) ?: return null
        val value = match.groupValues[1].toDoubleOrNull() ?: return null
        val multiplier = SI_PREFIXES[match.groupValues[2]] ?: return null
        return value * multiplier
    }

    private fun runDumpData(paths: Paths, dumpDir: File, cancel: Cancel): Program.Exit {
        if (!paths.gameBinary.isFile) throw IOException("Factorio binary not found.")
        val config = File(dumpDir, "config.ini")
        config.writeText(
            VERSION_HEADER +
                "[path]\n" +
                "read-data=${paths.gameReadData.path}\n" +
                "write-data=${dumpDir.path}\n"
        )
        paths.achievementDumpLog.parentFile?.mkdirs()
        val program = Program.start(
            paths,
            listOf(paths.gameBinary.path, "--config", config.path, "--dump-data"),
            paths.achievementDumpLog,
        )
        val deadline = System.nanoTime() + DUMP_TIMEOUT_SECONDS * 1_000_000_000L
        while (true) {
            if (cancel.asked) {
                program.kill()
                cancel.check()
            }
            program.waitFor(1)?.let { return it }
            if (System.nanoTime() >= deadline) {
                program.kill()
                throw IOException("Factorio --dump-data timed out after ${DUMP_TIMEOUT_SECONDS}s.")
            }
        }
    }

    private fun loadCachedForSignature(cacheFile: File, expectedVersion: String): Map<String, Prototype>? {
        if (!cacheFile.isFile) return null
        return runCatching {
            val root = JSONObject(cacheFile.readText(Charsets.UTF_8))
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
            achievements.put(name, obj)
        }
        val root = JSONObject()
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

    private fun prototypeFromJson(obj: JSONObject, defaultType: String, defaultName: String): Prototype =
        Prototype(
            type = obj.optStringOrNull("type") ?: defaultType,
            name = obj.optStringOrNull("name") ?: defaultName,
            amount = obj.optDoubleOrNull("amount"),
            distance = obj.optDoubleOrNull("distance"),
            minimumDistance = obj.optDoubleOrNull("minimum_distance"),
            minimumDamage = obj.optDoubleOrNull("minimum_damage"),
            minimumEnergyProduced = obj.optStringOrNull("minimum_energy_produced")?.let(::parseEnergyJoules),
            moreThanManually = obj.optBoolean("more_than_manually", false),
            objectiveCondition = obj.optStringOrNull("objective_condition"),
        )

    private fun JSONObject.optDoubleOrNull(key: String): Double? =
        if (!has(key) || isNull(key)) null else optDouble(key).takeIf { !it.isNaN() }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private fun nextNonWhitespace(reader: BufferedReader): Int {
        while (true) {
            val c = reader.read()
            if (c == -1 || c > ' '.code) return c
        }
    }

    /** Reads a JSON string whose opening quote has already been consumed. */
    private fun readJsonString(reader: BufferedReader): String {
        val sb = StringBuilder()
        while (true) {
            val c = reader.read()
            if (c == -1) throw IOException("Unterminated string in data-raw-dump.json")
            if (c == '"'.code) return sb.toString()
            if (c == '\\'.code) {
                val esc = reader.read()
                when (esc) {
                    '"'.code, '\\'.code, '/'.code -> sb.append(esc.toChar())
                    'b'.code -> sb.append('\b')
                    'f'.code -> sb.append('\u000C')
                    'n'.code -> sb.append('\n')
                    'r'.code -> sb.append('\r')
                    't'.code -> sb.append('\t')
                    'u'.code -> {
                        val hex = CharArray(4)
                        for (i in 0..3) {
                            val h = reader.read()
                            if (h == -1) throw IOException("Truncated unicode escape in data-raw-dump.json")
                            hex[i] = h.toChar()
                        }
                        sb.append(String(hex).toInt(16).toChar())
                    }
                    else -> throw IOException("Invalid escape in data-raw-dump.json")
                }
            } else {
                sb.append(c.toChar())
            }
        }
    }

    private fun readRawValue(reader: BufferedReader, firstChar: Int): String {
        val sb = StringBuilder()
        sb.append(firstChar.toChar())
        var depth = 1
        var inString = false
        var escaped = false
        while (depth > 0) {
            val c = reader.read()
            if (c == -1) throw IOException("Truncated JSON value in data-raw-dump.json")
            sb.append(c.toChar())
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\'.code) escaped = true
                else if (c == '"'.code) inString = false
            } else {
                when (c) {
                    '"'.code -> inString = true
                    '{'.code, '['.code -> depth++
                    '}'.code, ']'.code -> depth--
                }
            }
        }
        return sb.toString()
    }

    private fun skipValue(reader: BufferedReader, firstChar: Int) {
        when (firstChar) {
            '{'.code, '['.code -> {
                var depth = 1
                var inString = false
                var escaped = false
                while (depth > 0) {
                    val c = reader.read()
                    if (c == -1) throw IOException("Truncated JSON value in data-raw-dump.json")
                    if (inString) {
                        if (escaped) escaped = false
                        else if (c == '\\'.code) escaped = true
                        else if (c == '"'.code) inString = false
                    } else {
                        when (c) {
                            '"'.code -> inString = true
                            '{'.code, '['.code -> depth++
                            '}'.code, ']'.code -> depth--
                        }
                    }
                }
            }
            '"'.code -> {
                var escaped = false
                while (true) {
                    val c = reader.read()
                    if (c == -1) throw IOException("Unterminated string in data-raw-dump.json")
                    if (escaped) escaped = false
                    else if (c == '\\'.code) escaped = true
                    else if (c == '"'.code) return
                }
            }
            else -> {
                while (true) {
                    reader.mark(1)
                    val c = reader.read()
                    if (c == -1 || c == ','.code || c == '}'.code || c == ']'.code || c <= ' '.code) {
                        if (c != -1) reader.reset()
                        return
                    }
                }
            }
        }
    }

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
