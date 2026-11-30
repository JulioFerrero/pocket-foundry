package app.pocketfoundry.core.drivers

import android.content.Context
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.runtime.Program
import app.pocketfoundry.core.runtime.Runtime
import app.pocketfoundry.core.system.Paths
import org.json.JSONObject

object DriverCheck {
    internal const val HIDE = "ZINK_HIDE_EXTENSIONS"
    internal const val TIMELINE_LAYER = "VK_LAYER_KHRONOS_timeline_semaphore"
    private const val NO_TIMELINES = "KHR_timeline_semaphore is required"
    private const val NO_CONFIGURATION = "drivercheck: no OpenGL configuration"
    private const val NO_OPENGL_33 = "drivercheck: no OpenGL 3.3 context"
    /**
     * Mesa offers OpenGL 3.3 through Zink only on Vulkan drivers with depth clamp and vertex attribute divisors.
     * Asked for anyway, a Mali-G610's driver gave a context that draws right.
     */
    private val OPENGL_33 = mapOf("MESA_GL_VERSION_OVERRIDE" to "3.3",
                                  "MESA_EXTENSION_OVERRIDE" to "+GL_ARB_instanced_arrays")
    private const val TIMEOUT_S = 20L
    /** The atlases can go through the converter on the CPU: a few seconds on a fast phone. */
    private const val TEXTURES_TIMEOUT_S = 120L
    private const val REVISION = 11
    /**
     * The GPU can fail the driver's work even when the check's picture comes out right: Mali's kernel driver refusing
     * jobs (PanVK-kbase: "JM atom 27 failed: event=0x58"), or the device lost. A Redmi Note 10S's PanVK-kbase did both
     * in its check and drew the fastest speed test of its four drivers, then lost the GPU as soon as a map drew (#85).
     */
    private val FAULT = Regex("""JM atom \d+ failed[^\n]*|DEVICE LOST[^\n]*|VK_ERROR_DEVICE_LOST[^\n]*""")
    internal const val RIGHT = 0
    internal const val WRONG = 1
    private val MEMORY = Regex("""drivercheck: memory (\d+) MB, (\d+) MB available""")
    private const val NO_WAY = "none"
    private const val SPEED_ONLY = "speedOnly"

    /**
     * Mesa's software presentation (MESA_VK_WSI_DEBUG=sw, as PanVK presents) reads each frame back through cached or
     * uncached memory. Left to itself, PanVK-kbase times both while the game runs, moving every frame's buffer between
     * them: black frames over a Mali-G615's Factorio logo. Which is faster depends on the phone. Drivers without that
     * probe ignore it.
     */
    internal const val SW_READBACK = "PANVK_WSI_SW_CACHED"

    internal data class Atlases(val draws: Boolean, val comesBack: Boolean, val copies: Boolean, val takesMb: Int,
                                val compressedMb: Int) {
        /**
         * Converted to ASTC, an atlas takes as much as in BC3 and twice BC1 (the compat layer keeps the original
         * blocks on storage, for reading back). Unpacked, four times or more.
         */
        val compressed: Boolean? get() = if (takesMb <= 0) null else takesMb < 3 * compressedMb

        companion object {
            private val LINE =
                Regex("""drivercheck: atlases draws=(\d) comesBack=(\d) copies=(\d) takes=(-?\d+) of=(\d+)""")

            fun parse(log: String) = LINE.findAll(log).lastOrNull()?.destructured?.let { (d, c, p, t, o) ->
                Atlases(d == "1", c == "1", p == "1", t.toInt(), o.toInt())
            }
        }
    }

    internal fun rank(way: TextureWay, atlases: Atlases): Int? {
        val compressed = atlases.compressed ?: way.convertsWhatsMissing.takeIf { it }
        if (!atlases.draws || compressed == false) return null
        return (if (compressed == true) 2 else 0) + (if (atlases.comesBack) 1 else 0)
    }

    private const val BEST = 3

    /**
     * Zink drops the newer ones with an older one anyway. Arm's r38p1 driver on a Mali-G610 drew only black with
     * extended dynamic state.
     */
    private val SUSPECTS = listOf(
        listOf("VK_EXT_extended_dynamic_state3", "VK_EXT_color_write_enable", "VK_EXT_vertex_input_dynamic_state"),
        listOf("VK_EXT_extended_dynamic_state2"),
        listOf("VK_EXT_extended_dynamic_state"),
    )

    private val steps = SUSPECTS.runningFold(emptyList<String>()) { off, step -> off + step }

    enum class Result { RIGHT, WRONG, FAILED, NO_OPENGL, HUNG }

    sealed interface Found {
        data class Right(val off: List<String>) : Found
        data object Wrong : Found
        data object Failed : Found
        data object NoOpenGL : Found
    }

    /** A crash may come from what the next step turns off. */
    internal fun search(draw: (List<String>) -> Result): Found {
        var drew = false
        for (step in steps) when (draw(step)) {
            Result.RIGHT -> return Found.Right(step)
            Result.WRONG -> drew = true
            Result.FAILED -> {}
            Result.NO_OPENGL -> return if (drew) Found.Wrong else Found.NoOpenGL
            Result.HUNG -> return Found.Failed
        }
        return if (drew) Found.Wrong else Found.Failed
    }

    class Applied(val environment: Map<String, String>, val opens: Boolean = true, val keepsCache: Boolean = true,
                  val gpuCompression: Boolean? = null)

    fun apply(context: Context, paths: Paths, driver: String, environment: Map<String, String>): Applied {
        if (!Route.of(paths, driver).checked) return Applied(environment)
        if (HIDE in environment) return Applied(environment, gpuCompression = false)
        val found = current(context, driver) ?: check(context, paths, driver, environment)
        ScreenLog.add("driver check: ${summary(found)}")
        return Applied(withFindings(environment, found) { way, over -> Drivers.textureWay(paths, driver, over, way) },
                       opens = !found.optBoolean("noOpenGL"),
                       keepsCache = found.optBoolean("cache", true),
                       gpuCompression = found.optBoolean("gpuCompression"))
    }

    /** A MobileGlues whose speed test crashes would crash the game. */
    fun needed(context: Context, paths: Paths, driver: String, environment: Map<String, String>): Boolean {
        val route = Route.of(paths, driver)
        return current(context, driver) == null &&
            (route == Route.MOBILEGLUES || route.checked && HIDE !in environment)
    }

    fun passed(context: Context, driver: String) = current(context, driver)?.let(::passed)

    internal fun passed(saved: JSONObject) =
        !saved.optBoolean("failed") && !saved.optBoolean("wrong") && saved.optString("textures") != NO_WAY &&
            !saved.has(FAULTS)

    internal fun faults(log: String): JSONObject? {
        val found = FAULT.findAll(log).map { it.value.trim() }.toList()
        return if (found.isEmpty()) null else JSONObject().put("count", found.size).put("first", found.first())
    }

    private const val FAULTS = "faults"

    fun freeMemory(context: Context, driver: String) =
        current(context, driver)?.optInt("available")?.takeIf { it > 0 }

    fun textureCost(context: Context, driver: String): Double {
        val saved = current(context, driver) ?: return 1.0
        val taken = saved.optInt("atlasMb")
        return if (taken > 0 && saved.optInt("atlasOf") > 0) taken.toDouble() / saved.optInt("atlasOf") else 1.0
    }

    fun cacheMaker(context: Context, driver: String) = "$driver · ${version(context, driver)}"

    internal fun withFindings(environment: Map<String, String>, found: JSONObject,
                              way: (String, Map<String, String>) -> Map<String, String>): Map<String, String> {
        var base = if (found.optBoolean("timelines")) withTimelines(environment) else environment
        if (found.optBoolean("openGL33")) base = withOpenGL33(base)
        val withOff = hiding(base, offIn(found))
        val chosen = found.optString("textures")
        val withWay = if (chosen.isEmpty() || chosen == NO_WAY) withOff else withOff + way(chosen, withOff)
        val readback = found.optString("swReadback")
        return if (readback.isEmpty()) withWay else withWay + (SW_READBACK to readback)
    }

    fun speed(context: Context, driver: String) =
        SpeedTest.fromJson(current(context, driver)?.optJSONArray("speed"))

    fun brief(context: Context, driver: String) = current(context, driver)?.let(::brief)

    internal fun brief(saved: JSONObject): String = when {
        saved.has(FAULTS) -> "GPU faults"
        saved.optBoolean(SPEED_ONLY) && saved.optBoolean("failed") -> "Crashed"
        saved.optBoolean(SPEED_ONLY) -> "Speed tested"
        saved.optBoolean("noOpenGL") -> "No OpenGL"
        saved.optBoolean("failed") -> "Couldn't draw"
        saved.optBoolean("wrong") -> "Wrong picture"
        saved.optString("textures") == NO_WAY -> "Textures don't stay compressed"
        else -> listOfNotNull(
            "Passed",
            offIn(saved).size.takeIf { it > 0 }?.let { if (it == 1) "1 feature off" else "$it features off" },
            "fast start off".takeIf { !saved.optBoolean("cache", true) },
        ).joinToString(" · ")
    }

    fun gpuCompression(context: Context, driver: String) = current(context, driver)?.optBoolean("gpuCompression")

    fun summary(context: Context, driver: String) = current(context, driver)?.let(::summary)

    private fun current(context: Context, driver: String) =
        DriverRecords.check(context, driver)?.takeIf { it.optString("version") == version(context, driver) }

    internal fun summary(saved: JSONObject): String {
        saved.optJSONObject(FAULTS)?.let {
            return "the GPU faulted while it drew, ${it.optInt("count")} times: ${it.optString("first")}"
        }
        if (saved.optBoolean(SPEED_ONLY)) return saved.optString("why").takeIf { saved.optBoolean("failed") }
            ?: "only the speed test: the check's program can't reach it"
        val drew = passed(saved) || saved.optString("textures") == NO_WAY
        return (listOfNotNull(
            "Zink got no OpenGL from the driver".takeIf { saved.optBoolean("noOpenGL") },
            "the test couldn't draw".takeIf { saved.optBoolean("failed") && !saved.optBoolean("noOpenGL") },
            "the test picture is wrong whatever is off".takeIf { saved.optBoolean("wrong") },
            saved.optString("why").takeIf { it.isNotEmpty() }?.let { "first try: $it" },
            "OpenGL 3.3 asked for".takeIf { saved.optBoolean("openGL33") },
            "timeline semaphores from Khronos's layer".takeIf { saved.optBoolean("timelines") },
            offIn(saved).takeIf { it.isNotEmpty() }?.let { it.joinToString(", ") + " off" },
            "the game's textures don't stay compressed any way (${saved.optString("tried")})"
                .takeIf { saved.optString("textures") == NO_WAY },
            "textures through the compat layer".takeIf { saved.optString("textures") == TextureWay.LAYER },
            "textures through the compat layer, Vulkan 1.3 asked for"
                .takeIf { saved.optString("textures") == TextureWay.LAYER_VULKAN_13 },
            "fast start off: the atlases come back wrong".takeIf { drew && !saved.optBoolean("cache", true) },
            saved.optString("swReadback").takeIf { it.isNotEmpty() }
                ?.let { "frames read back through ${if (it == "1") "cached" else "uncached"} memory" },
            "the CPU compresses: copied blocks read wrong"
                .takeIf { passed(saved) && saved.has("gpuCompression") && !saved.optBoolean("gpuCompression") },
        ).ifEmpty { listOf("the test picture is right") } + listOfNotNull(
            saved.optString("formats").takeIf { it.isNotEmpty() },
            saved.optInt("memory").takeIf { it > 0 }?.let { "GPU memory $it MB, ${saved.optInt("available")} free" },
        )).joinToString(" · ")
    }

    private fun offIn(saved: JSONObject) = saved.optString("off").split(',').filter { it.isNotEmpty() }

    private fun hiding(environment: Map<String, String>, off: List<String>) =
        if (off.isEmpty()) environment else environment + (HIDE to off.joinToString(","))

    /** Vulkan layers listed first sit above. */
    private fun withTimelines(environment: Map<String, String>) = environment +
        ("VK_INSTANCE_LAYERS" to listOfNotNull(TIMELINE_LAYER, environment["VK_INSTANCE_LAYERS"]).joinToString(":"))

    /** Options can override extensions too. */
    private fun withOpenGL33(environment: Map<String, String>) = environment + OPENGL_33 +
        ("MESA_EXTENSION_OVERRIDE" to listOfNotNull(environment["MESA_EXTENSION_OVERRIDE"],
                                                    OPENGL_33["MESA_EXTENSION_OVERRIDE"]).joinToString(" "))

    fun check(context: Context, paths: Paths, driver: String, environment: Map<String, String>,
              onStep: (String, Float) -> Unit = { _, _ -> }): JSONObject {
        if (!Route.of(paths, driver).checked) return timeOnly(context, paths, driver, environment, onStep)
        ScreenLog.add("driver check: drawing a test picture")
        val start = startLog(context, paths, driver, "check")
        var timelines = false
        var openGL33 = false
        var base = environment + Route.of(paths, driver).withoutStandIns(environment)
        var tries = 0
        var first = ""
        val found = search { step ->
            onStep("drawing", 0.3f * tries++ / steps.size)
            var run = ""
            fun attempt(): Result {
                paths.driverCheckLog.appendText("── off: ${step.joinToString(", ").ifEmpty { "nothing" }}\n")
                val (result, output) = drawRun(paths, driver, hiding(base, step))
                run = output
                return result
            }
            var result = attempt()
            // A driver from before Vulkan 1.2 has no timeline semaphores (a Huawei P40's Mali-G76 r18p0). Only the
            // phone's driver has Khronos's layer beside it.
            if ((result == Result.FAILED || result == Result.NO_OPENGL) && !timelines && Drivers.isPhone(driver) &&
                NO_TIMELINES in run) {
                timelines = true
                base = withTimelines(base)
                paths.driverCheckLog.appendText("── with Khronos's timeline semaphore layer\n")
                result = attempt()
            }
            if (result == Result.NO_OPENGL && !openGL33 && NO_OPENGL_33 in run) {
                openGL33 = true
                base = withOpenGL33(base)
                paths.driverCheckLog.appendText("── asking for OpenGL 3.3 anyway\n")
                result = attempt()
            }
            if (first.isEmpty()) first = run
            result
        }
        onStep("drawing", 0.3f)
        val off = (found as? Found.Right)?.off.orEmpty()
        val result = JSONObject().put("version", version(context, driver)).put("off", off.joinToString(","))
            .put("failed", found == Found.Failed || found == Found.NoOpenGL)
            .put("noOpenGL", found == Found.NoOpenGL).put("wrong", found == Found.Wrong)
            .put("timelines", timelines).put("openGL33", openGL33)
        if (found !is Found.Right) result.put("why", why(first))
        if (found is Found.Right) {
            textures(paths, driver, withFindings(environment, result) { _, _ -> emptyMap() }, result, onStep)
            if (passed(result)) {
                onStep("speed", 0.7f)
                val game = withFindings(environment, result) { way, over ->
                    Drivers.textureWay(paths, driver, over, way)
                }
                val readbacks = if (game["MESA_VK_WSI_DEBUG"] == "sw") listOf("0", "1") else listOf(null)
                val timed = readbacks.map { mode ->
                    mode to SpeedTest.measure(context, paths, driver,
                                              game + listOfNotNull(mode?.let { SW_READBACK to it })).measured
                }
                val (readback, speed) = timed.filter { it.second.isNotEmpty() }
                    .minByOrNull { (_, measured) -> measured.sumOf { it.ms } } ?: timed.first()
                if (readback != null) result.put("swReadback", readback)
                result.put("speed", SpeedTest.toJson(speed))
                if (speed.isNotEmpty()) ScreenLog.add("speed test: ${SpeedTest.summary(speed)}")
            }
        }
        MEMORY.findAll(since(paths, start)).lastOrNull()?.destructured?.let { (total, available) ->
            result.put("memory", total.toInt()).put("available", available.toInt())
        }
        noteFaults(paths, start, result)
        onStep("speed", 1f)
        DriverRecords.setCheck(context, driver, result)
        return result
    }

    /** The tries before the last turned off what their faults came from. */
    private fun noteFaults(paths: Paths, start: Int, result: JSONObject) {
        val log = since(paths, start)
        val found = faults(log.substring(log.lastIndexOf("── off: ").coerceAtLeast(0))) ?: return
        result.put(FAULTS, found)
        ScreenLog.add("driver check: the GPU faulted ${found.optInt("count")} times: ${found.optString("first")}")
    }

    /**
     * A driver that crashes the speed test crashes the game the same way: a Pixel 11's and a Galaxy S24's ANGLE did
     * both, and the game was started on it all the same (#65).
     */
    private fun timeOnly(context: Context, paths: Paths, driver: String, environment: Map<String, String>,
                         onStep: (String, Float) -> Unit): JSONObject {
        val start = startLog(context, paths, driver, "speed test only")
        onStep("speed", 0.1f)
        val run = SpeedTest.measure(context, paths, driver, environment)
        val speed = run.measured
        if (speed.isNotEmpty()) ScreenLog.add("speed test: ${SpeedTest.summary(speed)}")
        val result = JSONObject().put("version", version(context, driver)).put(SPEED_ONLY, true)
            .put("speed", SpeedTest.toJson(speed))
        if (run.crash != null) {
            val where = since(paths, start).lines().firstOrNull { it.startsWith(SPEED_CRASHED_IN) }
                ?.removePrefix("speedtest: ")
            val why = "the speed test crashed (${run.crash})" + where?.let { " $it" }.orEmpty()
            result.put("failed", true).put("why", why)
            ScreenLog.add("driver check: $why: the game won't start on it")
        }
        noteFaults(paths, start, result)
        onStep("speed", 1f)
        DriverRecords.setCheck(context, driver, result)
        return result
    }

    fun timed(context: Context, driver: String) = current(context, driver)?.has("speed") == true

    private fun textures(paths: Paths, driver: String, drawn: Map<String, String>, result: JSONObject,
                         onStep: (String, Float) -> Unit) {
        val ways = Route.of(paths, driver).textureWays(paths, drawn)
        var best: Pair<TextureWay, Atlases>? = null
        var bestRank = -1
        val tried = mutableListOf<String>()
        for ((index, way) in ways.withIndex()) {
            onStep("textures", 0.35f + 0.3f * index / ways.size)
            paths.driverCheckLog.appendText("── the game's atlases, ${way.saved}\n")
            // Asking Vulkan for its formats, last, can crash.
            val (_, run) = drawRun(paths, driver, drawn + way.environment, listOf("textures"), TEXTURES_TIMEOUT_S)
            val atlases = Atlases.parse(run)
            val formats = formats(run)
            if (index == 0 && formats != null) result.put("formats", formats)
            val rank = atlases?.let { rank(way, it) }
            val outcome = when {
                atlases == null -> "the program didn't finish"
                rank == null && !atlases.draws -> "read wrong"
                rank == null -> "${atlases.takesMb} MB for ${atlases.compressedMb} compressed: not kept compressed"
                else -> listOf(if (atlases.comesBack) "come back right" else "come back wrong",
                               if (atlases.copies) "copied blocks right" else "copied blocks wrong",
                               if (atlases.takesMb > 0) "${atlases.takesMb} MB" else "memory unknown")
                    .joinToString(", ")
            }
            tried += "${way.saved}: " + listOfNotNull(formats, outcome).joinToString(", ")
            ScreenLog.add("driver check: the game's atlases, ${way.saved}: $outcome")
            if (rank != null && rank > bestRank) {
                best = way to atlases
                bestRank = rank
            }
            if (bestRank == BEST) break
        }
        result.put("tried", tried.joinToString("; "))
        val (way, atlases) = best ?: run {
            result.put("textures", NO_WAY)
            return
        }
        result.put("textures", way.saved).put("cache", atlases.comesBack)
            .put("gpuCompression", gpuCompresses(way, atlases, "BC" in Gpu.textureFormats))
            .put("atlasMb", atlases.takesMb).put("atlasOf", atlases.compressedMb)
    }

    /**
     * Converted, the compat layer keeps the original blocks on storage, which the GPU's copies never reach, and
     * Factorio's test of its compressor reads them back wrong.
     */
    internal fun gpuCompresses(way: TextureWay, atlases: Atlases, gpuHasBc: Boolean) =
        atlases.copies && !(way.convertsWhatsMissing && !gpuHasBc)

    internal fun why(run: String) = run.lines().filter { it.startsWith("drivercheck: ") }
        .map { it.removePrefix("drivercheck: ") }
        .filter { "instead of" in it || "crashed" in it || "X error" in it || it.startsWith("no ") ||
                  it.startsWith("in ") }
        .take(3).joinToString("; ")

    /** Before one game, a Galaxy S24's Phone's Vulkan crashed its check, then Phone's OpenGL ES its speed test. */
    private fun startLog(context: Context, paths: Paths, driver: String, what: String): Int {
        val log = paths.driverCheckLog
        val name = Drivers.find(context, driver)?.name ?: driver
        val text = kept(if (log.exists()) log.readText() else "", LOG_KEEP) + "$PART$name, $what\n"
        log.writeText(text)
        return text.length
    }

    internal fun kept(log: String, keep: Int): String {
        if (log.length <= keep) return log
        val tail = log.takeLast(keep)
        val start = tail.indexOf("\n$PART")
        return if (start < 0) "" else tail.substring(start + 1)
    }

    private fun since(paths: Paths, start: Int) =
        paths.driverCheckLog.readText().let { it.substring(start.coerceAtMost(it.length)) }

    private const val PART = "── driver: "
    private const val SPEED_CRASHED_IN = "speedtest: in "
    private const val LOG_KEEP = 256 * 1024

    private fun lastRun(paths: Paths) = paths.driverCheckLog.readText().substringAfterLast("\n── ")

    private fun drawRun(paths: Paths, driver: String, environment: Map<String, String>,
                        args: List<String> = emptyList(), timeoutS: Long = TIMEOUT_S): Pair<Result, String> {
        val start = paths.driverCheckLog.readText().length
        val result = draw(paths, driver, environment, args, timeoutS)
        return result to paths.driverCheckLog.readText().substring(start).substringBefore("── exited with")
    }

    private val FORMATS =
        Regex("""drivercheck: formats Vulkan (\d+\.\d+) \((.*)\): BC (\w+), ETC2 (\w+), EAC (\w+), ASTC (\w+)""")

    internal fun formats(run: String): String? = FORMATS.findAll(run).lastOrNull()?.destructured
        ?.let { (version, _, bc, etc2, eac, astc) ->
            val sampled = listOf("BC" to bc, "ETC2" to etc2, "EAC" to eac, "ASTC" to astc)
                .filter { it.second != "no" }.map { (name, how) -> if (how == "some") "some $name" else name }
            "Vulkan $version, samples " + sampled.joinToString(", ").ifEmpty { "no compressed formats" }
        }

    private fun draw(paths: Paths, driver: String, environment: Map<String, String>, args: List<String> = emptyList(),
                     timeoutS: Long = TIMEOUT_S): Result {
        val command = listOf(paths.driverCheck.path) + args
        val program = Program.start(paths, command, paths.driverCheckLog, environment,
                                    Route.of(paths, driver).libraryPath(paths, driver), appendLog = true)
        val exit = program.waitFor(timeoutS) ?: run {
            program.kill()
            program.waitFor()
            paths.driverCheckLog.appendText("── still drawing after $timeoutS s: stopped\n")
            return Result.HUNG
        }
        return when (exit.status) {
            RIGHT -> Result.RIGHT
            WRONG -> Result.WRONG
            else -> {
                val run = lastRun(paths)
                paths.driverCheckLog.appendText("── exited with $exit\n")
                if (NO_CONFIGURATION in run || NO_OPENGL_33 in run) Result.NO_OPENGL else Result.FAILED
            }
        }
    }

    private fun version(context: Context, driver: String) = listOf(
        REVISION, Runtime.version(context), if (Drivers.isPhone(driver)) Gpu.driverVersion.orEmpty() else "",
        Drivers.overrides(context, driver),
    ).joinToString(" · ")
}
