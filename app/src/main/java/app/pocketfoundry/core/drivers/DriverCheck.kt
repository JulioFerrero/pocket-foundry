package app.pocketfoundry.core.drivers

import android.content.Context
import app.pocketfoundry.core.drivers.CheckRecord.Companion.NO_WAY
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.runtime.Runtime
import app.pocketfoundry.core.system.Paths

object DriverCheck {
    internal const val HIDE = "ZINK_HIDE_EXTENSIONS"
    internal const val TIMELINE_LAYER = "VK_LAYER_KHRONOS_timeline_semaphore"
    internal const val RIGHT = 0
    internal const val WRONG = 1
    /**
     * Mesa's software presentation (MESA_VK_WSI_DEBUG=sw, as PanVK presents) reads each frame back through cached or
     * uncached memory. Left to itself, PanVK-kbase times both while the game runs, moving every frame's buffer between
     * them: black frames over a Mali-G615's Factorio logo. Which is faster depends on the phone. Drivers without that
     * probe ignore it.
     */
    internal const val SW_READBACK = "PANVK_WSI_SW_CACHED"
    /**
     * PanVK-kbase's tiler heap recycling and incremental rendering. PanVK copies an upload into an AFBC image with a
     * drawing pass that takes heap for the whole image: off, a frame of Factorio's icon uploads filled a Mali-G610's
     * heap and lost the GPU; on, a Mali-G615 MC2 lost the GPU while playing. Which one keeps the GPU is found by
     * uploading such a frame.
     */
    internal const val TILER_IR = "PANVK_KBASE_TILER_IR"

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
    /** A Mali's kernel driver gives up on a GPU that stopped after about 10 s. */
    private const val ICON_UPLOADS_TIMEOUT_S = 30L
    private const val ICON_UPLOADS = "a frame of icon uploads"
    private const val REVISION = 11
    private val ANSWERS = setOf(RIGHT, WRONG)
    /**
     * The GPU can fail the driver's work even when the check's picture comes out right: Mali's kernel driver refusing
     * jobs (PanVK-kbase: "JM atom 27 failed: event=0x58"), or the device lost. A Redmi Note 10S's PanVK-kbase did both
     * in its check and drew the fastest speed test of its four drivers, then lost the GPU as soon as a map drew (#85).
     */
    private val FAULT = Regex("""JM atom \d+ failed[^\n]*|DEVICE LOST[^\n]*|VK_ERROR_DEVICE_LOST[^\n]*""")
    private val MEMORY = Regex("""drivercheck: memory (\d+) MB, (\d+) MB available""")
    private val FORMATS =
        Regex("""drivercheck: formats Vulkan (\d+\.\d+) \((.*)\): BC (\w+), ETC2 (\w+), EAC (\w+), ASTC (\w+)""")
    private const val OFF = "off: "
    private const val SPEED_CRASHED_IN = "speedtest: in "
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

    fun applied(context: Context, paths: Paths, driver: String, environment: Map<String, String>): Applied {
        if (!Route.of(paths, driver).checked) return Applied(environment)
        if (HIDE in environment) return Applied(environment, gpuCompression = false)
        val found = kept(context, driver) ?: runCheck(context, paths, driver, environment)
        ScreenLog.add("driver check: ${found.summary}")
        return Applied(forGame(paths, driver, environment, found), opens = !found.noOpenGL, keepsCache = found.cache,
                       gpuCompression = found.gpuCompresses)
    }

    /** MobileGlues isn't checked, but its speed test finds one that would crash or draw nothing in the game. */
    fun needed(context: Context, paths: Paths, driver: String, environment: Map<String, String>): Boolean {
        val route = Route.of(paths, driver)
        return kept(context, driver) == null &&
            (route.gles || route.checked && HIDE !in environment)
    }

    internal fun faults(log: String): CheckRecord.Faults? {
        val found = FAULT.findAll(log).map { it.value.trim() }.toList()
        return if (found.isEmpty()) null else CheckRecord.Faults(found.size, found.first())
    }

    /**
     * The tries before the last turned off what their faults came from, and the icon uploads lose the GPU on purpose.
     */
    internal fun checkedFaults(log: String): CheckRecord.Faults? {
        val checked = log.substring(0, log.indexOf(CheckLog.MARK + ICON_UPLOADS).takeIf { it >= 0 } ?: log.length)
        return faults(checked.substring(checked.lastIndexOf(CheckLog.MARK + OFF).coerceAtLeast(0)))
    }

    fun cacheMaker(context: Context, driver: String) = "$driver · ${version(context, driver)}"

    internal fun withFindings(environment: Map<String, String>, found: CheckRecord,
                              way: (String, Map<String, String>) -> Map<String, String>): Map<String, String> {
        var base = if (found.timelines) withTimelines(environment) else environment
        if (found.openGL33) base = withOpenGL33(base)
        val withOff = hiding(base, found.off)
        val chosen = found.textures
        val withWay = if (chosen.isEmpty() || chosen == NO_WAY) withOff else withOff + way(chosen, withOff)
        val withReadback = found.swReadback?.let { withWay + (SW_READBACK to it) } ?: withWay
        return found.tiler?.let { withReadback + (TILER_IR to it) } ?: withReadback
    }

    private fun forGame(paths: Paths, driver: String, environment: Map<String, String>, found: CheckRecord) =
        withFindings(environment, found) { way, over -> Drivers.textureWay(paths, driver, over, way) }

    fun kept(context: Context, driver: String): CheckRecord? =
        kept(DriverRecords(context), driver, version(context, driver))

    /** A check made under another runtime, phone driver or Options says nothing of this one. */
    internal fun kept(records: DriverRecords, driver: String, version: String): CheckRecord? =
        records.check(driver)?.takeIf { it.version == version }

    private fun hiding(environment: Map<String, String>, off: List<String>) =
        if (off.isEmpty()) environment else environment + (HIDE to off.joinToString(","))

    /** Vulkan layers listed first sit above. */
    private fun withTimelines(environment: Map<String, String>) = environment +
        ("VK_INSTANCE_LAYERS" to listOfNotNull(TIMELINE_LAYER, environment["VK_INSTANCE_LAYERS"]).joinToString(":"))

    /** Options can override extensions too. */
    private fun withOpenGL33(environment: Map<String, String>) = environment + OPENGL_33 +
        ("MESA_EXTENSION_OVERRIDE" to listOfNotNull(environment["MESA_EXTENSION_OVERRIDE"],
                                                    OPENGL_33["MESA_EXTENSION_OVERRIDE"]).joinToString(" "))

    fun runCheck(context: Context, paths: Paths, driver: String, environment: Map<String, String>,
                 onStep: (String, Float) -> Unit = { _, _ -> }): CheckRecord =
        Check(context, paths, driver, onStep).run(environment)

    private class Check(val context: Context, val paths: Paths, val driver: String,
                        val onStep: (String, Float) -> Unit) {
        private val route = Route.of(paths, driver)

        fun run(environment: Map<String, String>): CheckRecord {
            if (!route.checked) return timeOnly(environment)
            ScreenLog.add("driver check: drawing a test picture")
            val start = CheckLog.start(context, paths, driver, "check")
            val drawn = drawSearch(environment + route.withoutStandIns(environment), Drivers.isPhone(driver),
                                   { CheckLog.note(paths, it) }) { step, drawing ->
                onStep("drawing", 0.3f * steps.indexOf(step) / steps.size)
                draw(drawing)
            }
            onStep("drawing", 0.3f)
            val found = drawn.found
            var record = CheckRecord(version(context, driver), off = (found as? Found.Right)?.off.orEmpty(),
                                     failed = found == Found.Failed || found == Found.NoOpenGL,
                                     noOpenGL = found == Found.NoOpenGL, wrong = found == Found.Wrong,
                                     timelines = drawn.timelines, openGL33 = drawn.openGL33,
                                     why = if (found is Found.Right) "" else why(drawn.firstRun))
            if (found is Found.Right) {
                record = textures(withFindings(environment, record) { _, _ -> emptyMap() }, record)
                if (record.passed) record = timeSpeed(environment, record)
                if (record.passed) record = iconUploads(environment, record)
            }
            return keep(start, withMemory(record, CheckLog.since(paths, start)))
        }

        private fun draw(environment: Map<String, String>): Drawing {
            val ran = CheckLog.runLogged(paths, driver, listOf(paths.driverCheck.path), environment, TIMEOUT_S, ANSWERS)
            val result = when (ran.exit?.status) {
                null -> Result.HUNG
                RIGHT -> Result.RIGHT
                WRONG -> Result.WRONG
                else -> if (NO_CONFIGURATION in ran.output || NO_OPENGL_33 in ran.output) Result.NO_OPENGL
                        else Result.FAILED
            }
            return Drawing(result, ran.output)
        }

        private fun textures(drawn: Map<String, String>, record: CheckRecord): CheckRecord {
            val ways = route.textureWays(paths, drawn)
            var best: Pair<TextureWay, Atlases>? = null
            var bestRank = -1
            var formats = ""
            val tried = mutableListOf<String>()
            for ((index, way) in ways.withIndex()) {
                onStep("textures", 0.35f + 0.3f * index / ways.size)
                CheckLog.note(paths, "the game's atlases, ${way.saved}")
                // Asking Vulkan for its formats, last, can crash.
                val run = CheckLog.runLogged(paths, driver, listOf(paths.driverCheck.path, "textures"),
                                             drawn + way.environment, TEXTURES_TIMEOUT_S, ANSWERS).output
                val atlases = Atlases.parse(run)
                val wayFormats = formats(run)
                if (index == 0 && wayFormats != null) formats = wayFormats
                val rank = atlases?.let { rank(way, it) }
                val outcome = texturesOutcome(atlases, rank)
                tried += "${way.saved}: " + listOfNotNull(wayFormats, outcome).joinToString(", ")
                ScreenLog.add("driver check: the game's atlases, ${way.saved}: $outcome")
                if (rank != null && rank > bestRank) {
                    best = way to atlases
                    bestRank = rank
                }
                if (bestRank == BEST) break
            }
            val tested = record.copy(formats = formats, tried = tried.joinToString("; "))
            val (way, atlases) = best ?: return tested.copy(textures = NO_WAY)
            return tested.copy(textures = way.saved, cache = atlases.comesBack,
                               gpuCompression = gpuCompresses(way, atlases, "BC" in Gpu.textureFormats),
                               atlasMb = atlases.takesMb, atlasOf = atlases.compressedMb)
        }

        private fun timeSpeed(environment: Map<String, String>, record: CheckRecord): CheckRecord {
            onStep("speed", 0.7f)
            val game = forGame(paths, driver, environment, record)
            val readbacks = if (game["MESA_VK_WSI_DEBUG"] == "sw") listOf("0", "1") else listOf(null)
            val timed = readbacks.map { mode ->
                mode to SpeedTest.measure(context, paths, driver,
                                          game + listOfNotNull(mode?.let { SW_READBACK to it })).measured
            }
            val (readback, speed) = timed.filter { it.second.isNotEmpty() }
                .minByOrNull { (_, measured) -> measured.sumOf { it.ms } } ?: timed.first()
            if (speed.isNotEmpty()) ScreenLog.add("speed test: ${SpeedTest.summary(speed)}")
            return record.copy(swReadback = readback, speed = speed)
        }

        private fun iconUploads(environment: Map<String, String>, record: CheckRecord): CheckRecord {
            val game = forGame(paths, driver, environment, record)
            val own = game[TILER_IR] ?: return record
            onStep(ICON_UPLOADS, 0.9f)
            CheckLog.note(paths, ICON_UPLOADS)
            for (value in listOf(own, if (own == "0") "1" else "0")) {
                val ran = CheckLog.runLogged(paths, driver, listOf(paths.driverCheck.path, "uploads"),
                                             game + (TILER_IR to value), ICON_UPLOADS_TIMEOUT_S, ANSWERS)
                if (ran.exit?.status == RIGHT) {
                    ScreenLog.add("driver check: $ICON_UPLOADS keeps the GPU with $TILER_IR=$value")
                    return record.copy(tiler = value)
                }
            }
            ScreenLog.add("driver check: $ICON_UPLOADS loses the GPU with $TILER_IR at 0 and at 1")
            return record.copy(tilerLost = true)
        }

        private fun timeOnly(environment: Map<String, String>): CheckRecord {
            val start = CheckLog.start(context, paths, driver, "speed test only")
            onStep("speed", 0.1f)
            val run = SpeedTest.measure(context, paths, driver, environment)
            val speed = run.measured
            if (speed.isNotEmpty()) ScreenLog.add("speed test: ${SpeedTest.summary(speed)}")
            val timed = CheckRecord(version(context, driver), speedOnly = true, speed = speed)
            val record = run.failure?.let { failure ->
                val where = CheckLog.since(paths, start).lines().firstOrNull { it.startsWith(SPEED_CRASHED_IN) }
                    ?.removePrefix("speedtest: ")
                val why = failure + where?.let { " $it" }.orEmpty()
                ScreenLog.add("driver check: $why: the game won't start on it")
                timed.copy(failed = true, drewNothing = run.drewNothing, why = why)
            } ?: timed
            return keep(start, record)
        }

        private fun keep(start: Int, record: CheckRecord): CheckRecord {
            val kept = withFaults(record, CheckLog.since(paths, start))
            onStep("speed", 1f)
            DriverRecords(context).setCheck(driver, kept)
            return kept
        }
    }

    internal class Drawn(val found: Found, val timelines: Boolean, val openGL33: Boolean, val firstRun: String)

    internal class Drawing(val result: Result, val output: String)

    internal fun drawSearch(environment: Map<String, String>, phone: Boolean, note: (String) -> Unit,
                            draw: (List<String>, Map<String, String>) -> Drawing): Drawn {
        var base = environment
        var timelines = false
        var openGL33 = false
        var firstRun = ""
        val found = search { step ->
            val attempt = {
                note(OFF + step.joinToString(", ").ifEmpty { "nothing" })
                draw(step, hiding(base, step))
            }
            var drawing = attempt()
            // A driver from before Vulkan 1.2 has no timeline semaphores (a Huawei P40's Mali-G76 r18p0). Only the
            // phone's driver has Khronos's layer beside it.
            if ((drawing.result == Result.FAILED || drawing.result == Result.NO_OPENGL) && !timelines && phone &&
                NO_TIMELINES in drawing.output) {
                timelines = true
                base = withTimelines(base)
                note("with Khronos's timeline semaphore layer")
                drawing = attempt()
            }
            if (drawing.result == Result.NO_OPENGL && !openGL33 && NO_OPENGL_33 in drawing.output) {
                openGL33 = true
                base = withOpenGL33(base)
                note("asking for OpenGL 3.3 anyway")
                drawing = attempt()
            }
            if (firstRun.isEmpty()) firstRun = drawing.output
            drawing.result
        }
        return Drawn(found, timelines, openGL33, firstRun)
    }

    private fun withMemory(record: CheckRecord, log: String): CheckRecord {
        val (total, available) = MEMORY.findAll(log).lastOrNull()?.destructured ?: return record
        return record.copy(memoryMb = total.toInt(), availableMb = available.toInt())
    }

    private fun withFaults(record: CheckRecord, log: String): CheckRecord {
        val found = checkedFaults(log) ?: return record
        ScreenLog.add("driver check: the GPU faulted ${found.count} times: ${found.first}")
        return record.copy(faults = found)
    }

    private fun texturesOutcome(atlases: Atlases?, rank: Int?) = when {
        atlases == null -> "the program didn't finish"
        rank == null && !atlases.draws -> "read wrong"
        rank == null -> "${atlases.takesMb} MB for ${atlases.compressedMb} compressed: not kept compressed"
        else -> listOf(if (atlases.comesBack) "come back right" else "come back wrong",
                       if (atlases.copies) "copied blocks right" else "copied blocks wrong",
                       if (atlases.takesMb > 0) "${atlases.takesMb} MB" else "memory unknown")
            .joinToString(", ")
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

    internal fun formats(run: String): String? = FORMATS.findAll(run).lastOrNull()?.destructured
        ?.let { (version, _, bc, etc2, eac, astc) ->
            val sampled = listOf("BC" to bc, "ETC2" to etc2, "EAC" to eac, "ASTC" to astc)
                .filter { it.second != "no" }.map { (name, how) -> if (how == "some") "some $name" else name }
            "Vulkan $version, samples " + sampled.joinToString(", ").ifEmpty { "no compressed formats" }
        }

    private fun version(context: Context, driver: String) =
        version(Runtime.version(context), if (Drivers.isPhone(driver)) Gpu.driverVersion.orEmpty() else "",
                Drivers.overrides(context, driver), TILER_IR in Drivers.environment(context, driver))

    /** Only drivers with the tiler setting are checked again for the icon uploads. */
    internal fun version(runtime: String, phoneDriver: String, overrides: Map<String, String>, tiler: Boolean = false) =
        listOfNotNull(REVISION, runtime, phoneDriver, overrides, ICON_UPLOADS.takeIf { tiler }).joinToString(" · ")
}
