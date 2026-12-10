package app.pocketfoundry.core.drivers

import app.pocketfoundry.core.drivers.DriverCheck.Drawing
import app.pocketfoundry.core.drivers.DriverCheck.Found
import app.pocketfoundry.core.drivers.DriverCheck.Result
import app.pocketfoundry.core.system.FakePrefs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DriverCheckTest {
    @Test fun `a kept check counts only under the runtime, phone driver, Options and settings it was made with`() {
        val records = DriverRecords(FakePrefs()) { "" }
        val flip = listOf(Catalog.Setting("flip", "Show frames directly", "", mapOf("TERMUX_X11_FORCE_FLIP" to "1")))
        fun version(runtime: String = "0123456789abcdef", phone: String = "", debug: Map<String, String> = emptyMap()) =
            DriverCheck.version(runtime, phone, Drivers.overrides(records, "turnip", flip, debug))
        fun kept(version: String = version()) = DriverCheck.kept(records, "turnip", version)
        records.setCheck("turnip", CheckRecord(version()))
        assertNotNull(kept())
        assertNull(kept(version(runtime = "fedcba9876543210")))
        assertNull(kept(version(phone = "Arm r38p1")))
        assertNull(kept(version(debug = mapOf("MESA_DEBUG" to "1"))))
        records.setOptions("turnip", "TU_DEBUG=noconform")
        assertNull(kept())
        records.setOptions("turnip", "")
        records.setSetting("turnip", "flip", true)
        assertNull(kept())
        records.setSetting("turnip", "flip", false)
        assertNotNull(kept())
    }

    private val eds1 = "VK_EXT_extended_dynamic_state"
    private val eds2 = "VK_EXT_extended_dynamic_state2"
    private val first = listOf("VK_EXT_extended_dynamic_state3", "VK_EXT_color_write_enable",
                               "VK_EXT_vertex_input_dynamic_state")
    private val everyTry = listOf(emptyList(), first, first + eds2, first + eds2 + eds1)

    @Test fun `the first try turns nothing off and each next one turns off more`() {
        val tried = mutableListOf<List<String>>()
        DriverCheck.search { tried += it; Result.WRONG }
        assertEquals(everyTry, tried)
    }

    @Test fun `a driver that draws right keeps everything, after one try`() {
        val tried = mutableListOf<List<String>>()
        assertEquals(Found.Right(emptyList()), DriverCheck.search { tried += it; Result.RIGHT })
        assertEquals(1, tried.size)
    }

    @Test fun `the first step that draws right is what gets turned off`() {
        // Like Arm's r38p1 driver: black until extended dynamic state itself is off.
        val found = DriverCheck.search { if (eds1 in it) Result.RIGHT else Result.WRONG }
        assertEquals(Found.Right(everyTry.last()), found)
    }

    @Test fun `it stops at the step that fixes it`() {
        val tried = mutableListOf<List<String>>()
        val found = DriverCheck.search { tried += it; if (eds2 in it) Result.RIGHT else Result.WRONG }
        assertEquals(Found.Right(tried.last()), found)
        assertEquals(false, eds1 in tried.last())
    }

    @Test fun `wrong whatever is off`() {
        val tried = mutableListOf<List<String>>()
        assertEquals(Found.Wrong, DriverCheck.search { tried += it; Result.WRONG })
        assertEquals(everyTry, tried)
    }

    @Test fun `a driver that crashes until extended dynamic state is off runs with it off`() {
        // Like a Mali-G72's driver: the check crashes with extended dynamic state 1 and 2 on.
        val found = DriverCheck.search { if (eds1 in it) Result.RIGHT else Result.FAILED }
        assertEquals(Found.Right(everyTry.last()), found)
    }

    @Test fun `a check that crashes whatever is off couldn't draw`() {
        val tried = mutableListOf<List<String>>()
        assertEquals(Found.Failed, DriverCheck.search { tried += it; Result.FAILED })
        assertEquals(everyTry, tried)
    }

    @Test fun `a check that drew wrong once and crashed after is wrong`() {
        assertEquals(Found.Wrong, DriverCheck.search { if (it.isEmpty()) Result.WRONG else Result.FAILED })
    }

    @Test fun `no OpenGL at all stops at the first try, since fewer features can't give it`() {
        val tried = mutableListOf<List<String>>()
        assertEquals(Found.NoOpenGL, DriverCheck.search { tried += it; Result.NO_OPENGL })
        assertEquals(listOf(emptyList<String>()), tried)
    }

    @Test fun `a check that drew wrong before losing OpenGL is wrong`() {
        assertEquals(Found.Wrong, DriverCheck.search { if (it.isEmpty()) Result.WRONG else Result.NO_OPENGL })
    }

    @Test fun `a check that hangs stops there`() {
        val tried = mutableListOf<List<String>>()
        assertEquals(Found.Failed, DriverCheck.search { tried += it; if (it.isEmpty()) Result.WRONG else Result.HUNG })
        assertEquals(2, tried.size)
    }

    private class Drawer(vararg val answers: Drawing) {
        val drawn = mutableListOf<Map<String, String>>()
        val notes = mutableListOf<String>()
        fun search(phone: Boolean) = DriverCheck.drawSearch(mapOf("A" to "1"), phone, { notes += it }) { _, env ->
            drawn += env
            answers.getOrElse(drawn.size - 1) { answers.last() }
        }
    }

    private val noTimelines = Drawing(Result.FAILED, "zink: KHR_timeline_semaphore is required")

    @Test fun `the phone's driver without timeline semaphores draws again under Khronos's layer, and keeps it`() {
        val drawer = Drawer(noTimelines, Drawing(Result.RIGHT, "drivercheck: right"))
        val drawn = drawer.search(phone = true)
        assertEquals(Found.Right(emptyList()), drawn.found)
        assertEquals(true, drawn.timelines)
        assertEquals(listOf(mapOf("A" to "1"), mapOf("A" to "1", "VK_INSTANCE_LAYERS" to DriverCheck.TIMELINE_LAYER)),
                     drawer.drawn)
        assertEquals(listOf("off: nothing", "with Khronos's timeline semaphore layer", "off: nothing"), drawer.notes)
        assertEquals("drivercheck: right", drawn.firstRun)
    }

    @Test fun `only the phone's driver has Khronos's layer to try`() {
        val drawer = Drawer(noTimelines)
        val drawn = drawer.search(phone = false)
        assertEquals(Found.Failed, drawn.found)
        assertEquals(false, drawn.timelines)
        assertEquals(everyTry.size, drawer.drawn.size)
        assertEquals(noTimelines.output, drawn.firstRun)
    }

    @Test fun `a driver Zink gives no OpenGL 3_3 is asked for it anyway, once`() {
        val noGl33 = Drawing(Result.NO_OPENGL, "drivercheck: no OpenGL 3.3 context")
        val drawer = Drawer(noGl33, Drawing(Result.WRONG, "drivercheck: wrong"), Drawing(Result.RIGHT, "right"))
        val drawn = drawer.search(phone = false)
        assertEquals(Found.Right(first), drawn.found)
        assertEquals(true, drawn.openGL33)
        assertEquals("3.3", drawer.drawn[1]["MESA_GL_VERSION_OVERRIDE"])
        assertEquals("3.3", drawer.drawn[2]["MESA_GL_VERSION_OVERRIDE"])
        assertEquals("drivercheck: wrong", drawn.firstRun)
    }

    private fun saved(vararg pairs: Pair<String, Any>) =
        CheckRecord.fromJson(JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } })
    private val plays = arrayOf("off" to "", "textures" to "driver", "cache" to true, "gpuCompression" to true)

    @Test fun `a driver that draws right as it is says so`() {
        assertEquals("the test picture is right", saved(*plays).summary)
    }

    @Test fun `the summary names what's off`() {
        assertEquals("$eds2, $eds1 off", saved(*plays, "off" to "$eds2,$eds1").summary)
    }

    @Test fun `a driver wrong whatever is off says so`() {
        assertEquals("the test picture is wrong whatever is off",
                     saved("off" to "", "failed" to false, "wrong" to true).summary)
    }

    @Test fun `a driver that failed says what its first try got wrong`() {
        val run = """
            drivercheck: zink Vulkan 1.4(Mali-G615 MC2 (MESA_PANVK))
            drivercheck: memory 5571 MB, 5564 MB available
            drivercheck: the BC1 square is 237,237,67 instead of 255,255,0 at texel 0,0
            drivercheck: the BC3 square is 237,67,237 instead of 255,0,255 at texel 0,0
            drivercheck: the picture is wrong""".trimIndent()
        val why = DriverCheck.why(run)
        assertEquals("the BC1 square is 237,237,67 instead of 255,255,0 at texel 0,0; " +
                         "the BC3 square is 237,67,237 instead of 255,0,255 at texel 0,0", why)
        assertEquals("the test picture is wrong whatever is off · first try: $why",
                     saved("off" to "", "wrong" to true, "why" to why).summary)
    }

    @Test fun `the formats the driver samples come in a few words`() {
        assertEquals("Vulkan 1.4, samples ETC2, EAC, ASTC", DriverCheck.formats(
            "drivercheck: formats Vulkan 1.4 (Mali-G615 MC2): BC no, ETC2 yes, EAC yes, ASTC yes"))
        assertEquals("Vulkan 1.3, samples some BC, ASTC", DriverCheck.formats(
            "drivercheck: formats Vulkan 1.3 (Mali (x)): BC some, ETC2 no, EAC no, ASTC yes"))
        assertEquals(null, DriverCheck.formats("drivercheck: formats unknown: no Vulkan device"))
    }

    @Test fun `a check that crashed says where`() {
        assertEquals("crashed with signal 11, touching 0x0; in /vendor/lib64/hw/vulkan.mali.so+0x1234",
                     DriverCheck.why("drivercheck: crashed with signal 11, touching 0x0\n" +
                                         "drivercheck: in /vendor/lib64/hw/vulkan.mali.so+0x1234\n"))
    }

    @Test fun `a driver that needed help to draw says which`() {
        assertEquals("OpenGL 3.3 asked for · timeline semaphores from Khronos's layer",
                     saved(*plays, "timelines" to true, "openGL33" to true).summary)
    }

    @Test fun `a check that couldn't draw is remembered as that`() {
        assertEquals("the test couldn't draw", saved("off" to "", "failed" to true).summary)
    }

    @Test fun `a driver that gives no OpenGL says so`() {
        val saved = saved("off" to "", "failed" to true, "noOpenGL" to true)
        assertEquals("Zink got no OpenGL from the driver", saved.summary)
        assertEquals("No OpenGL", saved.brief)
    }

    @Test fun `what the check found goes over the game's environment`() {
        val environment = mapOf("VK_INSTANCE_LAYERS" to "VK_LAYER_HYBRIS_compat", "A" to "1")
        val found = saved("timelines" to true, "off" to "$eds2,$eds1", "textures" to "layer")
        assertEquals(mapOf("VK_INSTANCE_LAYERS" to "VK_LAYER_KHRONOS_timeline_semaphore:VK_LAYER_HYBRIS_compat",
                           "A" to "1", "ZINK_HIDE_EXTENSIONS" to "$eds2,$eds1", "HYBRIS_BC_TEXTURES" to "1"),
                     DriverCheck.withFindings(environment, found) { way, _ ->
                         if (way == "layer") mapOf("HYBRIS_BC_TEXTURES" to "1") else emptyMap()
                     })
    }

    @Test fun `the textures' way goes over what else the check found`() {
        val found = saved("off" to eds1, "textures" to "layer")
        assertEquals(mapOf("ZINK_HIDE_EXTENSIONS" to eds1, "SEEN" to eds1),
                     DriverCheck.withFindings(emptyMap(), found) { _, over ->
                         mapOf("SEEN" to over[DriverCheck.HIDE]!!)
                     })
    }

    @Test fun `OpenGL 3_3 asked for keeps the Options' own extension overrides`() {
        val found = saved("off" to "", "openGL33" to true)
        assertEquals(mapOf("MESA_EXTENSION_OVERRIDE" to "-GL_X +GL_ARB_instanced_arrays",
                           "MESA_GL_VERSION_OVERRIDE" to "3.3"),
                     DriverCheck.withFindings(mapOf("MESA_EXTENSION_OVERRIDE" to "-GL_X"), found) { _, _ ->
                         emptyMap()
                     })
    }

    @Test fun `the faster readback the speed test found goes to the game`() {
        val found = saved("off" to "", "textures" to "driver", "swReadback" to "0")
        assertEquals(mapOf("A" to "1", "PANVK_WSI_SW_CACHED" to "0"),
                     DriverCheck.withFindings(mapOf("A" to "1"), found) { _, _ -> emptyMap() })
        assertEquals("frames read back through uncached memory",
                     saved(*plays, "swReadback" to "0").summary)
    }

    @Test fun `the tiler setting whose icon uploads kept the GPU goes to the game, over the driver's own`() {
        val found = saved("off" to "", "textures" to "driver", "tiler" to "1")
        assertEquals(mapOf("PANVK_KBASE_TILER_IR" to "1"),
                     DriverCheck.withFindings(mapOf("PANVK_KBASE_TILER_IR" to "0"), found) { _, _ -> emptyMap() })
        assertEquals("a frame of icon uploads keeps the GPU with incremental rendering on",
                     saved(*plays, "tiler" to "1").summary)
        assertEquals("a frame of icon uploads loses the GPU with incremental rendering on and off",
                     saved(*plays, "tilerLost" to true).summary)
        assertEquals(true, saved(*plays, "tilerLost" to true).passed)
    }

    @Test fun `a driver with the tiler setting is checked again for its icon uploads, and only that one`() {
        assertEquals(DriverCheck.version("0123456789abcdef", "", emptyMap()),
                     DriverCheck.version("0123456789abcdef", "", emptyMap(), tiler = false))
        assertNotEquals(DriverCheck.version("0123456789abcdef", "", emptyMap()),
                        DriverCheck.version("0123456789abcdef", "", emptyMap(), tiler = true))
    }

    @Test fun `the icon uploads losing the GPU on purpose isn't a fault of the driver`() {
        val lost = "MESA: error: zink: DEVICE LOST! (../src/gallium/drivers/zink/zink_screen.c:2709)\n"
        val drew = "${CheckLog.MARK}off: \ndrivercheck: the picture is right\nspeed: 8.4 ms\n"
        val uploads = "${CheckLog.MARK}a frame of icon uploads\n"
        assertNull(DriverCheck.checkedFaults(drew + uploads + lost))
        assertEquals(1, DriverCheck.checkedFaults(drew + lost + uploads + lost)?.count)
    }

    @Test fun `a check that found nothing leaves the environment as it is`() {
        val environment = mapOf("HYBRIS_BC_TEXTURES" to "0")
        assertEquals(environment,
                     DriverCheck.withFindings(environment, saved("off" to "")) { _, _ -> mapOf("X" to "1") })
    }

    @Test fun `a driver that can't keep the textures compressed can't play`() {
        val saved = saved("off" to "", "textures" to "none", "tried" to "layer: read wrong")
        assertEquals(false, saved.passed)
        assertEquals("Textures don't stay compressed", saved.brief)
        assertEquals("the game's textures don't stay compressed any way (layer: read wrong)",
                     saved.summary)
    }

    @Test fun `atlases that come back wrong turn fast start off, and wrong copies the GPU compressor`() {
        val saved = saved(*plays, "textures" to "layer", "cache" to false, "gpuCompression" to false)
        assertEquals("textures through the compat layer · fast start off: the atlases come back wrong · " +
                         "the CPU compresses: copied blocks read wrong", saved.summary)
        assertEquals("Passed · fast start off", saved.brief)
    }

    @Test fun `the driver's memory comes after what the picture showed`() {
        assertEquals("the test picture is right · GPU memory 2322 MB, 1980 free",
                     saved(*plays, "memory" to 2322, "available" to 1980).summary)
    }

    @Test fun `only a driver that drew right and keeps the textures compressed passes`() {
        assertEquals(true, saved(*plays, "off" to eds1, "cache" to false).passed)
        assertEquals(false, saved("wrong" to true).passed)
        assertEquals(false, saved("failed" to true, "noOpenGL" to true).passed)
    }

    @Test fun `the driver screen gets the check in a few words`() {
        assertEquals("Passed", saved(*plays).brief)
        assertEquals("Passed · 2 features off", saved(*plays, "off" to "$eds2,$eds1").brief)
        assertEquals("Passed · 1 feature off", saved(*plays, "off" to eds1).brief)
        assertEquals("Wrong picture", saved("off" to "", "wrong" to true).brief)
        assertEquals("Couldn't draw", saved("off" to "", "failed" to true).brief)
    }

    private val driverWay = TextureWay(TextureWay.DRIVER, emptyMap(), convertsWhatsMissing = false)
    private val layerWay = TextureWay(TextureWay.LAYER, emptyMap(), convertsWhatsMissing = true)
    private fun atlases(draws: Boolean = true, comesBack: Boolean = true, takes: Int = 66) =
        DriverCheck.Atlases(draws, comesBack, copies = true, takesMb = takes, compressedMb = 64)

    @Test fun `an atlas under three times its compressed size stayed compressed, three times or more didn't`() {
        assertEquals(true, atlases(takes = 66).compressed)
        // The compat layer's ASTC and the original blocks beside it, as on a Mali's own driver.
        assertEquals(true, atlases(takes = 131).compressed)
        assertEquals(true, atlases(takes = 3 * 64 - 1).compressed)
        assertEquals(false, atlases(takes = 3 * 64).compressed)
        assertEquals(false, atlases(takes = 256).compressed)
        assertEquals(null, atlases(takes = -1).compressed)
        assertEquals(null, atlases(takes = 0).compressed)
    }

    @Test fun `a way that draws wrong or unpacks can't be used`() {
        assertEquals(null, DriverCheck.rank(driverWay, atlases(draws = false)))
        assertEquals(null, DriverCheck.rank(layerWay, atlases(takes = 256)))
    }

    @Test fun `known compressed beats unknown, and coming back right beats not`() {
        assertEquals(3, DriverCheck.rank(driverWay, atlases()))
        assertEquals(2, DriverCheck.rank(driverWay, atlases(comesBack = false)))
        assertEquals(1, DriverCheck.rank(driverWay, atlases(takes = -1)))
    }

    @Test fun `Factorio's GPU compressor stays off where the compat layer converts the textures`() {
        assertEquals(true, DriverCheck.gpuCompresses(driverWay, atlases(), gpuHasBc = false))
        assertEquals(false, DriverCheck.gpuCompresses(layerWay, atlases(), gpuHasBc = false))
        // An Adreno reads BC itself: the layer converts nothing there.
        assertEquals(true, DriverCheck.gpuCompresses(layerWay, atlases(), gpuHasBc = true))
    }

    @Test fun `where the driver doesn't say its memory, the converter counts as compressed`() {
        assertEquals(3, DriverCheck.rank(layerWay, atlases(takes = -1)))
        assertEquals(2, DriverCheck.rank(layerWay, atlases(takes = -1, comesBack = false)))
    }

    @Test fun `GPU faults in the check's log fail a driver whose picture came out right`() {
        val log = "drivercheck: right\nMESA: error: kbase: JM atom 27 failed: event=0x58 core_req=0x1\n" +
            "MESA: error: kbase: JM atom 28 failed: event=0x58 core_req=0x1\nspeed: 8.4 ms\n"
        val faults = DriverCheck.faults(log)!!
        assertEquals(2, faults.count)
        assertEquals("JM atom 27 failed: event=0x58 core_req=0x1", faults.first)
        assertEquals(null, DriverCheck.faults("drivercheck: right\nspeed: 8.4 ms\n"))
        val saved = CheckRecord("", textures = "layer", faults = faults)
        assertEquals(false, saved.passed)
        assertEquals("GPU faults", saved.brief)
        assertEquals(true, CheckRecord("", textures = "layer").passed)
    }

    @Test fun `a lost device counts as a fault`() {
        val lost = "MESA: error: zink: DEVICE LOST! (../src/gallium/drivers/zink/zink_screen.c:2709)\n"
        val faults = DriverCheck.faults(lost)!!
        assertEquals(1, faults.count)
        assertEquals("DEVICE LOST! (../src/gallium/drivers/zink/zink_screen.c:2709)", faults.first)
    }

    @Test fun `MobileGlues whose speed test crashed can't play and says so, one that drew can`() {
        // A Galaxy S24's ANGLE (#65): the speed test crashed as the game would have.
        val crashed = saved("version" to "MobileGlues 2.3.0", "speedOnly" to true, "failed" to true,
                            "why" to "the speed test crashed (SIGSEGV)")
        assertEquals(false, crashed.passed)
        assertEquals("Crashed", crashed.brief)
        assertEquals("the speed test crashed (SIGSEGV)", crashed.summary)
        val drew = saved("version" to "MobileGlues 2.3.0", "speedOnly" to true)
        assertEquals(true, drew.passed)
        assertEquals("Speed tested", drew.brief)
        assertEquals("only the speed test: the check's program can't reach it", drew.summary)
        val nothing = saved("speedOnly" to true, "failed" to true, "drewNothing" to true,
                            "why" to "the speed test drew nothing (exit 2)")
        assertEquals(false, nothing.passed)
        assertEquals("Drew nothing", nothing.brief)
        assertEquals("the speed test drew nothing (exit 2)", nothing.summary)
    }

    @Test fun `the log keeps the newest drivers' parts whole, within its size`() {
        val vulkan = "── driver: Phone's Vulkan, check\n" + "drivercheck: crashed with signal 11\n".repeat(3)
        val gles = "── driver: Phone's OpenGL ES, speed test only\n── speed test\nspeedtest: 812x385 60 frames in 900 ms\n"
        assertEquals(vulkan + gles, CheckLog.kept(vulkan + gles, 10_000))
        assertEquals(gles, CheckLog.kept(vulkan + gles, gles.length + 10))
        assertEquals("", CheckLog.kept(vulkan + gles, 20))
    }

    @Test fun `a check kept by an older app reads with the same defaults`() {
        val old = JSONObject("""{"version": "11 · 1", "off": "", "failed": false, "noOpenGL": false,
            "wrong": false, "timelines": false, "openGL33": false, "tried": "driver: read wrong",
            "textures": "layer", "cache": true, "gpuCompression": false, "atlasMb": 66, "atlasOf": 64,
            "swReadback": "1", "speed": [{"width": 1624, "height": 770, "ms": 9.5}], "memory": 5571,
            "available": 5564}""")
        val record = CheckRecord.fromJson(old)
        assertEquals(true, record.passed)
        assertEquals(false, record.gpuCompression)
        assertEquals(listOf(1624 to 770), record.speed!!.map { it.width to it.height })
        assertEquals(5564, record.availableMb)
        assertEquals("1", record.swReadback)
        val unchecked = CheckRecord.fromJson(JSONObject("""{"version": "11 · 1", "speedOnly": true}"""))
        assertEquals(null, unchecked.gpuCompression)
        assertEquals(null, unchecked.speed)
        assertEquals(null, unchecked.swReadback)
        assertEquals(true, unchecked.cache)
    }

    @Test fun `a check is kept and read back alike`() {
        val record = CheckRecord("11 · 1", off = listOf(eds2, eds1), why = "first", textures = "layer",
                                 cache = false, gpuCompression = true, atlasMb = 131, atlasOf = 64, swReadback = "0",
                                 speed = listOf(SpeedTest.Measured(1624, 770, 9.5)), memoryMb = 2322,
                                 availableMb = 1980, faults = CheckRecord.Faults(2, "JM atom 27 failed"))
        assertEquals(record, CheckRecord.fromJson(JSONObject(record.toJson().toString())))
        val speedOnly = CheckRecord("11 · 1", speedOnly = true, failed = true, drewNothing = true,
                                    why = "the speed test drew nothing in 40 s")
        assertEquals(speedOnly, CheckRecord.fromJson(JSONObject(speedOnly.toJson().toString())))
        for (big in listOf(CheckRecord("11 · 1", tiler = "1"), CheckRecord("11 · 1", tilerLost = true)))
            assertEquals(big, CheckRecord.fromJson(JSONObject(big.toJson().toString())))
    }
}
