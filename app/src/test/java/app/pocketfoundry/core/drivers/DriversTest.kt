package app.pocketfoundry.core.drivers

import app.pocketfoundry.core.system.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.json.JSONObject
import java.io.File

class DriversTest {
    @Test fun `the player's driver counts only while it's here and fits this phone, as after a restore onto another`() {
        val turnip = Drivers.Driver("turnip", "Turnip", Drivers.Origin.CATALOG)
        val find = { id: String -> turnip.takeIf { it.id == id } }
        assertEquals("turnip", Drivers.playerChoice("turnip", find) { true })
        assertNull(Drivers.playerChoice("turnip", find) { false })
        assertNull(Drivers.playerChoice("removed", find) { true })
        assertNull(Drivers.playerChoice(null, find) { true })
    }

    @Test fun `options are NAME=value pairs split by any whitespace`() {
        assertEquals(mapOf("TU_DEBUG" to "noconform", "MESA_VK_WSI_PRESENT_MODE" to "fifo", "ZINK_DEBUG" to "x"),
                     Drivers.parseOptions("TU_DEBUG=noconform\nMESA_VK_WSI_PRESENT_MODE=fifo\t  ZINK_DEBUG=x"))
    }

    @Test fun `empty text has no options`() {
        assertEquals(emptyMap<String, String>(), Drivers.parseOptions(""))
        assertEquals(emptyMap<String, String>(), Drivers.parseOptions("  \n\t "))
    }

    @Test fun `an empty value is kept`() {
        assertEquals(mapOf("A" to ""), Drivers.parseOptions("A="))
    }

    @Test fun `the value keeps later equals signs`() {
        assertEquals(mapOf("A" to "b=c"), Drivers.parseOptions("A=b=c"))
    }

    @Test fun `words that aren't NAME=value are dropped`() {
        assertEquals(mapOf("OK" to "1", "_x9" to "y"), Drivers.parseOptions("foo 1A=b =x A-B=c OK=1 _x9=y"))
    }

    @Test fun `the last of a repeated name wins`() {
        assertEquals(mapOf("A" to "2"), Drivers.parseOptions("A=1 A=2"))
    }

    @Test fun `quotes don't join words`() {
        assertEquals(mapOf("A" to "'x"), Drivers.parseOptions("A='x y'"))
    }

    private val gles = listOf("mobileglues")

    @Test fun `the catalog's drivers for the GPU first, then the phone's own, then MobileGlues, then the CPU`() {
        assertEquals("turnip", Recommender.pick(listOf("turnip", "freedreno"), vulkan = true, gles) { false }.id)
        assertEquals("phone", Recommender.pick(emptyList(), vulkan = true, gles) { false }.id)
        assertEquals("mobileglues", Recommender.pick(emptyList(), vulkan = false, gles) { false }.id)
        assertEquals("cpu", Recommender.pick(emptyList(), vulkan = false, emptyList()) { false }.id)
    }

    @Test fun `MobileGlues listed for the GPU comes before the phone's own Vulkan, after a driver made for it`() {
        assertEquals("mobileglues", Recommender.pick(listOf("mobileglues"), vulkan = true, gles) { false }.id)
        assertEquals("phone", Recommender.pick(listOf("mobileglues"), vulkan = true, gles) { it == "mobileglues" }.id)
        assertEquals("panvk", Recommender.pick(listOf("panvk", "mobileglues"), vulkan = true, gles) { false }.id)
        assertEquals("mobileglues",
                     Recommender.pick(listOf("panvk", "mobileglues"), vulkan = true, gles) { it == "panvk" }.id)
    }

    @Test fun `where the speed test drew MobileGlues faster than its rival, it comes first`() {
        assertEquals("mobileglues", Recommender.pick(emptyList(), vulkan = true, gles, glesFaster = true) { false }.id)
        assertEquals("phone",
                     Recommender.pick(emptyList(), vulkan = true, gles, glesFaster = true) { it == "mobileglues" }.id)
        assertEquals("mobileglues",
                     Recommender.pick(listOf("panvk"), vulkan = true, gles, glesFaster = true) { false }.id)
        assertEquals("panvk", Recommender.pick(listOf("panvk"), vulkan = true, gles, glesFaster = true) {
            it == "mobileglues"
        }.id)
    }

    @Test fun `MobileGlues is timed against the phone's own Vulkan, and on a Mali against a PanVK too`() {
        assertEquals("phone", Recommender.rival(emptyList(), vulkan = true, gles, mali = false) { false })
        assertEquals("panvk", Recommender.rival(listOf("panvk"), vulkan = true, gles, mali = true) { false })
        assertEquals("phone", Recommender.rival(listOf("panvk"), vulkan = true, gles, mali = true) { it == "panvk" })
        assertEquals(null, Recommender.rival(listOf("panvk"), vulkan = false, gles, mali = true) { it == "panvk" })
    }

    @Test fun `MobileGlues isn't timed before Turnip, nor where the catalog lists it for the GPU`() {
        assertEquals(null, Recommender.rival(listOf("turnip"), vulkan = true, gles, mali = false) { false })
        assertEquals(null, Recommender.rival(listOf("mobileglues"), vulkan = true, gles, mali = true) { false })
        assertEquals(null,
                     Recommender.rival(listOf("panvk", "mobileglues"), vulkan = true, gles, mali = true) { false })
        assertEquals(null, Recommender.rival(listOf("panvk"), vulkan = true, emptyList(), mali = true) { false })
    }

    private fun speed(vararg ms: Pair<Int, Double>) = ms.map { (width, ms) -> SpeedTest.Measured(width, width / 2, ms) }

    @Test fun `faster is fewer ms a frame at the finest size both measured, and a tie isn't`() {
        assertTrue(Recommender.faster(speed(1600 to 3.5, 800 to 2.0), speed(1600 to 5.0, 800 to 1.0)))
        assertFalse(Recommender.faster(speed(1600 to 5.0, 800 to 1.0), speed(1600 to 3.5, 800 to 2.0)))
        assertFalse(Recommender.faster(speed(1600 to 3.5, 800 to 1.0), speed(1600 to 3.5, 800 to 2.0)))
        assertFalse(Recommender.faster(speed(1600 to 3.5), speed(1200 to 5.0)))
        assertFalse(Recommender.faster(emptyList(), speed(1600 to 5.0)))
        assertFalse(Recommender.faster(speed(1600 to 3.5), emptyList()))
    }

    @Test fun `a driver that didn't start is passed over`() {
        assertEquals("freedreno",
                     Recommender.pick(listOf("turnip", "freedreno"), vulkan = true, gles) { it == "turnip" }.id)
        assertEquals("phone", Recommender.pick(listOf("turnip"), vulkan = true, gles) { it == "turnip" }.id)
        assertEquals("mobileglues", Recommender.pick(emptyList(), vulkan = true, gles) { it == "phone" }.id)
        assertEquals("cpu",
                     Recommender.pick(emptyList(), vulkan = true, gles) { it == "phone" || it == "mobileglues" }.id)
        assertEquals("cpu", Recommender.pick(listOf("turnip"), vulkan = true, gles) { true }.id)
    }

    @Test fun `the pick says which drivers it passed by, in the order they came`() {
        val turnipOut = Recommender.pick(listOf("turnip", "freedreno"), vulkan = true, gles) { it == "turnip" }
        assertEquals("freedreno", turnipOut.id)
        assertEquals(listOf("turnip"), turnipOut.ahead)
        assertEquals(emptyList<String>(), Recommender.pick(emptyList(), vulkan = true, gles) { false }.ahead)
        val faster = Recommender.pick(emptyList(), vulkan = true, gles, glesFaster = true) { false }
        assertEquals("mobileglues", faster.id)
        assertEquals(emptyList<String>(), faster.ahead)
        val none = Recommender.pick(listOf("turnip"), vulkan = true, gles) { true }
        assertEquals("cpu", none.id)
        assertEquals(listOf("turnip", "phone", "mobileglues"), none.ahead)
    }

    @Test fun `a driver that failed in a game sends the app's choice to MobileGlues`() {
        // #76: PanVK lost the GPU; the phone's driver, next in line, drew black textures there.
        assertEquals("mobileglues", Recommender.pick(listOf("panvk"), vulkan = true, gles,
                                                      failedInGame = { it == "panvk" }) { false }.id)
        assertEquals("cpu", Recommender.pick(listOf("panvk"), vulkan = true, gles,
                                              failedInGame = { it == "panvk" || it == "mobileglues" }) { false }.id)
        assertEquals("panvk", Recommender.pick(listOf("panvk"), vulkan = true, gles,
                                                failedInGame = { it == "mobileglues" }) { false }.id)
    }

    private val paths = Paths(File("/files"), File("/lib"))

    private fun entry(id: String, kind: String, env: String = "{}") = Catalog.Entry(JSONObject("""
        {"id": "$id", "name": "$id", "kind": "$kind", "env": $env,
         "file": {"url": "https://example.com/$id.tar.xz", "sha256": "00", "size": 1}}"""))

    @Test fun `a catalog Vulkan driver draws through Zink on it, with its own settings and the fixes for it`() {
        val turnip = entry("turnip", "vulkan", """{"TU_DEBUG": "x"}""")
        val environment = Drivers.environment(paths, "turnip", turnip, mapOf("FD_DEV_FEATURES" to "y")) { "33" }
        assertEquals("zink", environment["MESA_LOADER_DRIVER_OVERRIDE"])
        assertEquals(DriverImport.icd(paths, "turnip").path, environment["VK_DRIVER_FILES"])
        assertEquals("x", environment["TU_DEBUG"])
        assertEquals("y", environment["FD_DEV_FEATURES"])
        assertEquals(null, environment["MESA_VK_WSI_DEBUG"])
    }

    @Test fun `a catalog Vulkan driver can draw into Android hardware buffers, through libhybris`() {
        val environment = Drivers.environment(paths, "turnip", entry("turnip", "vulkan"), emptyMap()) { "33" }
        assertEquals("/files/usr/lib/hybris/libhybris-common.so.1", environment["POCKETFOUNDRY_HYBRIS"])
        assertEquals(paths.androidProperties.path, environment["HYBRIS_PROPERTY_FILE"])
        assertEquals("33", environment["HYBRIS_VNDK_VERSION"])
        val freedreno = Drivers.environment(paths, "freedreno", entry("freedreno", "opengl"), emptyMap()) { "33" }
        assertEquals(null, freedreno["POCKETFOUNDRY_HYBRIS"])
    }

    @Test fun `a catalog OpenGL driver is its own Mesa, without Zink`() {
        val freedreno = entry("freedreno", "opengl", """{"MESA_LOADER_DRIVER_OVERRIDE": "kgsl"}""")
        val environment = Drivers.environment(paths, "freedreno", freedreno, emptyMap())
        assertEquals("kgsl", environment["MESA_LOADER_DRIVER_OVERRIDE"])
        assertEquals(null, environment["VK_DRIVER_FILES"])
    }

    @Test fun `every driver reads Mesa's per-application settings from the runtime, whatever path it was built for`() {
        for ((id, kind) in listOf("turnip" to "vulkan", "freedreno" to "opengl", "cpu" to "cpu")) {
            val environment = Drivers.environment(paths, id, entry(id, kind, "{}"), emptyMap()) { "33" }
            assertEquals(id, paths.drirc.path, environment["DRIRC_CONFIGDIR"])
        }
    }

    @Test fun `the catalog's CPU driver is its own Mesa too, picked by the catalog's settings`() {
        val cpu = entry("cpu", "cpu", """{"MESA_LOADER_DRIVER_OVERRIDE": "llvmpipe", "LIBGL_ALWAYS_SOFTWARE": "1"}""")
        val environment = Drivers.environment(paths, "cpu", cpu, emptyMap())
        assertEquals("llvmpipe", environment["MESA_LOADER_DRIVER_OVERRIDE"])
        assertEquals("1", environment["LIBGL_ALWAYS_SOFTWARE"])
        assertEquals(null, environment["VK_DRIVER_FILES"])
    }

    @Test fun `MobileGlues draws on the phone's OpenGL ES through libhybris, without Zink or Vulkan`() {
        val gles = entry("mobileglues", "gles", """{"MG_X": "1"}""")
        val environment = Drivers.environment(paths, "mobileglues", gles, mapOf("FIX" to "y")) { "33" }
        val folder = DriverImport.folder(paths, "mobileglues")
        assertEquals("1", environment["SDL_VIDEO_FORCE_EGL"])
        assertEquals(File(folder, "libmgx11.so").path, environment["SDL_EGL_LIBRARY"])
        assertEquals(File(folder, "libmobileglues.so").path, environment["SDL_OPENGL_LIBRARY"])
        assertEquals("/files/usr/lib/hybris/libEGL.so.1", environment["MG_EGL_LIBRARY"])
        assertEquals("/files/usr/lib/hybris/libGLESv2.so.2", environment["MG_GLES_LIBRARY"])
        assertEquals("1", environment["MG_X"])
        assertEquals("y", environment["FIX"])
        assertEquals("33", environment["HYBRIS_VNDK_VERSION"])
        assertEquals(null, environment["VK_DRIVER_FILES"])
    }

    @Test fun `LTW draws through the same shim, asking libhybris for an OpenGL ES context, on the GPUs it lists`() {
        val ltw = entry("ltw", "ltw")
        val environment = Drivers.environment(paths, "ltw", ltw, emptyMap()) { "33" }
        val folder = DriverImport.folder(paths, "ltw")
        assertEquals(File(folder, "libmgx11.so").path, environment["SDL_EGL_LIBRARY"])
        assertEquals(File(folder, "libltw.so").path, environment["SDL_OPENGL_LIBRARY"])
        assertEquals(File(folder, "libltw.so").path, environment["MG_LIBRARY"])
        assertEquals("1", environment["MGX11_ES_CONTEXT"])
        assertEquals("/files/usr/lib/hybris/libEGL.so.1", environment["LIBGL_EGL"])
        assertEquals("/files/usr/lib/hybris/libGLESv2.so.2", environment["MG_GLES_LIBRARY"])
        assertEquals("33", environment["HYBRIS_VNDK_VERSION"])
        assertEquals(null, environment["MG_DIR_PATH"])
        val route = Route.of(Drivers.fromCatalog(ltw))
        assertEquals(Route.LTW, route)
        assertTrue(route.gles)
        assertFalse(route.anyGpu)
        assertFalse(route.checked)
        assertEquals(listOf(TextureWay.DRIVER), route.textureWays(paths, environment).map { it.saved })
    }

    @Test fun `the CPU is for any GPU, like the phone's driver`() {
        val cpu = Drivers.Driver("cpu", "CPU", Drivers.Origin.CATALOG, entry = entry("cpu", "cpu"))
        assertTrue(Route.of(cpu).anyGpu)
        assertTrue(Drivers.fits(cpu))
        assertFalse(Route.of(Drivers.fromCatalog(entry("turnip", "vulkan"))).anyGpu)
        assertTrue(Route.of(Drivers.fromCatalog(entry("mobileglues", "gles"))).anyGpu)
    }

    @Test fun `the phone's driver keeps textures through its compat layer only`() {
        val ways = Route.of(paths, Drivers.PHONE).textureWays(paths, mapOf("A" to "1"))
        assertEquals(listOf(TextureWay.LAYER), ways.map { it.saved })
        assertEquals(mapOf("HYBRIS_BC_TEXTURES" to "1"), ways.single().environment)
    }

    @Test fun `a Vulkan driver is tried as it is, then under the compat layer with its own stand-in off`() {
        val environment = mapOf("PANVK_DEBUG" to "sync", "MESA_VK_WSI_DEBUG" to "sw")
        val ways = Route.of(paths, "panvk-kbase-26").textureWays(paths, environment)
        assertEquals(listOf(TextureWay.DRIVER, TextureWay.LAYER, TextureWay.LAYER_VULKAN_13),
                     ways.map { it.saved })
        assertEquals("1.3", ways.last().environment["MESA_VK_VERSION_OVERRIDE"])
        assertEquals(ways[1].environment, ways.last().environment - "MESA_VK_VERSION_OVERRIDE")
        assertEquals(emptyMap<String, String>(), ways.first().environment)
        assertEquals(mapOf("HYBRIS_BC_TEXTURES" to "1", "VK_LAYER_PATH" to "/files/usr/lib/hybris",
                           "VK_INSTANCE_LAYERS" to "VK_LAYER_HYBRIS_compat", "PANVK_DEBUG" to "sync,no_bc_emul",
                           "HYBRIS_MALI_SPEC_CONSTANTS" to "0"),
                     Drivers.textureWay(paths, "panvk-kbase-26", environment, TextureWay.LAYER))
    }

    @Test fun `the test picture draws with the drivers' stand-ins for BC off`() {
        assertEquals(mapOf("HYBRIS_BC_TEXTURES" to "0"), Route.of(paths, Drivers.PHONE).withoutStandIns(emptyMap()))
        assertEquals(mapOf("PANVK_DEBUG" to "sync,no_bc_emul"),
                     Route.of(paths, "panvk-kbase-26").withoutStandIns(mapOf("PANVK_DEBUG" to "sync")))
        assertEquals(emptyMap<String, String>(),
                     Route.of(installed("freedreno", "opengl"), "freedreno").withoutStandIns(emptyMap()))
    }

    @Test fun `a driver with its own OpenGL keeps textures its own way only`() {
        val paths = installed("freedreno", "opengl")
        assertEquals(listOf(TextureWay.DRIVER),
                     Route.of(paths, "freedreno").textureWays(paths, emptyMap()).map { it.saved })
    }

    @Test fun `an imported driver draws through Zink on its own Vulkan driver, presenting in software`() {
        val environment = Drivers.environment(paths, "my-turnip", null, emptyMap())
        assertEquals("zink", environment["MESA_LOADER_DRIVER_OVERRIDE"])
        assertEquals(DriverImport.icd(paths, "my-turnip").path, environment["VK_DRIVER_FILES"])
        assertEquals("sw", environment["MESA_VK_WSI_DEBUG"])
    }

    @get:Rule val folder = TemporaryFolder()

    private fun installed(id: String, kind: String): Paths {
        val paths = Paths(folder.root, File("/lib"))
        val json = JSONObject().put("name", id).put("catalog", entry(id, kind).json)
        DriverImport.folder(paths, id).apply { mkdirs() }.resolve("driver.json").writeText(json.toString())
        return paths
    }

    @Test fun `an OpenGL or CPU driver's own Mesa comes before the runtime's`() {
        val paths = installed("freedreno", "opengl")
        installed("cpu", "cpu")
        assertEquals(listOf(DriverImport.folder(paths, "freedreno"), paths.lib),
                     Route.of(paths, "freedreno").libraryPath(paths, "freedreno"))
        assertEquals(listOf(DriverImport.folder(paths, "cpu"), paths.lib),
                     Route.of(paths, "cpu").libraryPath(paths, "cpu"))
    }

    @Test fun `a Vulkan driver's folder only adds to the runtime`() {
        val paths = installed("turnip", "vulkan")
        assertEquals(listOf(paths.lib, DriverImport.folder(paths, "turnip")),
                     Route.of(paths, "turnip").libraryPath(paths, "turnip"))
        assertEquals(listOf(paths.lib, DriverImport.folder(paths, "imported")),
                     Route.of(paths, "imported").libraryPath(paths, "imported"))
        assertEquals(listOf(paths.lib), Route.of(paths, "phone").libraryPath(paths, "phone"))
    }

    @Test fun `High sprites need room for what the textures really cost`() {
        assertTrue(GraphicsDefaults.highSpritesFit(15247, 1.0))
        assertFalse(GraphicsDefaults.highSpritesFit(2322, 1.0))
        // A Redmi Note 14 Pro 5G's PanVK had 5564 MB free.
        assertTrue(GraphicsDefaults.highSpritesFit(5564, 2.0))
        assertFalse(GraphicsDefaults.highSpritesFit(3500, 2.0))
        assertFalse(GraphicsDefaults.highSpritesFit(null, 1.0))
    }

    @Test fun `every driver through Mesa is checked, not MobileGlues nor the CPU`() {
        val paths = installed("freedreno", "opengl")
        installed("cpu", "cpu")
        installed("mobileglues", "gles")
        assertTrue(Route.of(paths, "freedreno").checked)
        assertFalse(Route.of(paths, "cpu").checked)
        assertFalse(Route.of(paths, "mobileglues").checked)
        assertFalse(Route.of(paths, "listed", entry("listed", "gles")).checked)
        assertFalse(Route.of(paths, "listed", entry("listed", "cpu")).checked)
        assertTrue(Route.of(paths, "phone").checked)
        assertTrue(Route.of(paths, "turnip").checked)
    }

    private val today = java.time.LocalDate.of(2026, 11, 10)

    @Test fun `a driver with its own version shows it and its build day`() {
        assertEquals("1.2.9 · 10 Nov", Drivers.buildVersion("1.2.9", "26.3.0-devel", "2026-11-10", today))
        assertEquals("0.1.0 RC3 · 10 Nov", Drivers.buildVersion("0.1.0 RC3", "26.3.0-devel", "2026-11-10", today))
    }

    @Test fun `one built from Mesa's development code shows Mesa's major version and its build day`() {
        assertEquals("Mesa 27 · 10 Nov", Drivers.buildVersion("27.0.0-devel", "27.0.0-devel", "2026-11-10", today))
        assertEquals("Mesa 27 · Oct 2025", Drivers.buildVersion("27.0.0-devel", "27.0.0-devel", "2025-10-01", today))
    }

    @Test fun `a build without a day shows its version alone`() {
        assertEquals("1.2.9", Drivers.buildVersion("1.2.9", "", "", today))
    }

    @Test fun `the phone's driver shows its maker's version`() {
        assertEquals("Qualcomm 0800.73",
                     Drivers.makersVersion("OpenGL ES 3.2 V@0800.73.1 (GIT@22ea836242, If5f3cc8599, 1780462147)"))
        assertEquals("Arm r38p1", Drivers.makersVersion("OpenGL ES 3.2 v1.r38p1-01eac0.2bad4a3b3b8c45d7"))
        assertEquals("build 1.15@6133109", Drivers.makersVersion("OpenGL ES 3.2 build 1.15@6133109"))
        assertEquals("(4.1 Metal - 91.7)", Drivers.makersVersion("OpenGL ES 3.0 (4.1 Metal - 91.7)"))
    }

    @Test fun `a driver named after the phone's own says what draws through it, before its version`() {
        assertEquals("Zink · Arm r38p1", Drivers.withEngine("Zink", "Arm r38p1"))
        assertEquals("MobileGlues 2.3.0 · 10 Nov", Drivers.withEngine("MobileGlues", "2.3.0 · 10 Nov"))
        assertEquals("llvmpipe · Mesa 26 · 10 Nov", Drivers.withEngine("llvmpipe", "Mesa 26 · 10 Nov"))
        assertEquals("llvmpipe", Drivers.withEngine("llvmpipe", ""))
        assertEquals("Mesa 27 · 10 Nov", Drivers.withEngine(null, "Mesa 27 · 10 Nov"))
    }

    private val withBeta = Catalog.Entry(JSONObject("""
        {"id": "radv-xclipse", "name": "RADV for Xclipse", "kind": "vulkan", "version": "1.9.0 RC1",
         "file": {"url": "https://example.com/rc1.tar.xz", "sha256": "aa", "size": 9},
         "beta": {"version": "1.9.0", "file": {"url": "https://example.com/final.tar.xz", "sha256": "bb", "size": 9}}}"""))

    @Test fun `a driver's beta only with Beta drivers on, and not once it failed a game here`() {
        assertEquals("aa", Drivers.channel(withBeta, betas = false, failedBeta = null).sha256)
        assertEquals("bb", Drivers.channel(withBeta, betas = true, failedBeta = null).sha256)
        assertEquals("aa", Drivers.channel(withBeta, betas = true, failedBeta = "bb").sha256)
    }

    @Test fun `a newer beta is tried again after an older one failed, and a driver without one stays as it is`() {
        assertEquals("bb", Drivers.channel(withBeta, betas = true, failedBeta = "older").sha256)
        val plain = Catalog.Entry(JSONObject(withBeta.json.toString()).apply { remove("beta") })
        assertEquals("aa", Drivers.channel(plain, betas = true, failedBeta = null).sha256)
    }

    @Test fun `a beta's version says so, for the results and the logs`() {
        val today = java.time.LocalDate.of(2026, 12, 3)
        val beta = Catalog.Entry(JSONObject(withBeta.beta!!.json.toString()).put("updated", "2026-12-03"))
        assertEquals("1.9.0 · 3 Dec · beta", Drivers.catalogVersion(beta, today))
        assertEquals("1.9.0 RC1", Drivers.catalogVersion(withBeta, today))
    }
}
