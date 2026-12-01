package app.pocketfoundry.core.runtime

import app.pocketfoundry.core.controller.InputBridge
import app.pocketfoundry.core.drivers.Catalog
import app.pocketfoundry.core.drivers.DriverCheck
import app.pocketfoundry.core.drivers.Route
import app.pocketfoundry.core.controller.PadButton
import app.pocketfoundry.core.game.FrameCounter
import app.pocketfoundry.core.game.AudioBridge
import app.pocketfoundry.core.game.GameEnvironment
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.ResolutionScale
import app.pocketfoundry.core.system.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class ContractTest {
    private val sdl = File("../runtime/sdl/pocketfoundry/SDL_pocketfoundry.c").readText()
    private val environment = Sdl.environment(Paths(File("/files"), File("/lib")))

    private fun assertIn(source: String, text: String, where: String) =
        assertTrue("$text isn't in $where", text in source)

    @Test fun `our SDL reads the sockets and the frame cap the app names`() {
        for (name in environment.keys.filter { it.startsWith("POCKETFOUNDRY_") }) {
            assertIn(sdl, "SDL_getenv(\"$name\")", "SDL_pocketfoundry.c")
        }
    }

    @Test fun `our SDL's audio driver is the one the app picks`() {
        assertIn(sdl, ".name = \"${environment.getValue("SDL_AUDIO_DRIVER")}\"", "SDL_pocketfoundry.c")
    }

    @Test fun `the sound and pad messages are spelled the same`() {
        assertIn(sdl, "#define AUDIO_MAGIC \"${AudioBridge.MAGIC}\"", "SDL_pocketfoundry.c")
        assertIn(sdl, "#define FRAMES_MAGIC \"${FrameCounter.MAGIC}\"", "SDL_pocketfoundry.c")
        assertIn(sdl, "message[0] == '${InputBridge.BUTTON}'", "SDL_pocketfoundry.c")
        assertIn(sdl, "message[0] == '${InputBridge.AXIS}'", "SDL_pocketfoundry.c")
        assertIn(sdl, "message[4] = { '${InputBridge.RUMBLE}',", "SDL_pocketfoundry.c")
        assertIn(sdl, "message[4] = { '${InputBridge.TEXT_INPUT}', on ? 1 : 0", "SDL_pocketfoundry.c")
    }

    @Test fun `the pad SDL makes has the app's buttons`() {
        assertIn(sdl, "SDL_GAMEPAD_BUTTON_${PadButton.entries.last().name} + 1", "SDL_pocketfoundry.c")
    }

    @Test fun `the highest frame rate is the game's own, which SDL leaves uncapped`() {
        assertIn(sdl, "#define GAME_UPS ${Settings.FRAME_RATES.max()}", "SDL_pocketfoundry.c")
    }

    @Test fun `our glibc's loader restarts a program by the names the app sets`() {
        val restart = File("../runtime/glibc/patches/rtld-program-restart.patch").readText()
        assertIn(restart, "\"${Program.RESTART_PROGRAM}=\"", "rtld-program-restart.patch")
        val paths = File("../runtime/glibc/termux-patches/set-ld-variables.patch").readText()
        assertIn(paths, "getenv (\"${Program.RESTART_LIBRARIES}\")", "set-ld-variables.patch")
    }

    @Test fun `the X server's settings in the drivers' checkboxes are names Termux X11 reads`() {
        val x11 = File("../third_party/termux-x11/lorie/src/main/cpp/lorie").walk()
            .filter { it.extension in setOf("c", "cpp", "h") }.joinToString("\n") { it.readText() }
        val names = Catalog.APP_SETTINGS.values.flatten().flatMap { it.env.keys }
        assertTrue(names.isNotEmpty())
        for (name in names) assertIn(x11, "getenv(\"$name\")", "Termux:X11's X server")
    }

    @Test fun `Detailed logs reach the Mesa and Termux X11 patches by one name`() {
        for (patch in listOf("../runtime/mesa/patches/0004-zink-log-presents.patch",
                             "../runtime/mesa/patches/0005-zink-hide-extensions.patch",
                             "../third_party/patches/termux-x11/0011-detailed-logs.patch")) {
            assertIn(File(patch).readText(), "\"${GameEnvironment.DETAILED_LOGS}\"", File(patch).name)
        }
    }

    @Test fun `the driver check hides extensions and adds the layer by the names Mesa and our build use`() {
        assertIn(File("../runtime/mesa/patches/0005-zink-hide-extensions.patch").readText(),
                 "getenv(\"${DriverCheck.HIDE}\")", "mesa 0005")
        assertIn(File("../runtime/hybris/build-hybris.sh").readText(), "\"name\": \"${DriverCheck.TIMELINE_LAYER}\"",
                 "build-hybris.sh")
    }

    private val driverCheck = File("../runtime/programs/pocketfoundry-drivercheck.c").readText()

    /** Its lines start with the name it gives on_crash. */
    private fun driverCheckLine(define: String) =
        Regex("""on_crash\("(.*)"\)""").find(driverCheck)!!.groupValues[1] + ": " +
            Regex("""#define $define "(.*)"""").find(driverCheck)!!.groupValues[1]

    @Test fun `the driver check's program answers right or wrong as the app reads it`() {
        assertIn(driverCheck, "return right ? ${DriverCheck.RIGHT} : ${DriverCheck.WRONG};",
                 "pocketfoundry-drivercheck.c")
    }

    @Test fun `the app reads the formats line as the program writes it`() {
        val format = driverCheckLine("FORMATS").replace("%u", "%d")
        assertEquals("Vulkan 1.4, samples ETC2, ASTC",
                     DriverCheck.formats(format.format(1, 4, "Mali-G615 MC2", "no", "yes", "no", "yes")))
    }

    @Test fun `the app reads the textures run's last line as the program writes it`() {
        val format = driverCheckLine("ATLASES").replace("%ld", "%d")
        assertEquals(DriverCheck.Atlases(draws = true, comesBack = false, copies = true, takesMb = 66,
                                         compressedMb = 64),
                     DriverCheck.Atlases.parse(format.format(1, 0, 1, 66, 64)))
    }

    @Test fun `our SDL takes Android's performance hints by the name the app sets`() {
        assertIn(File("../runtime/sdl/pocketfoundry/SDL_pocketfoundry.c").readText(),
                 "SDL_getenv(\"${GameEnvironment.HINTS}\")", "SDL_pocketfoundry.c")
    }

    @Test fun `Low sprites' layer loads the OpenGL and EGL the app names`() {
        val low = File("../runtime/programs/pocketfoundry-low.c").readText()
        for (name in listOf(GameEnvironment.LOW_GL, GameEnvironment.LOW_EGL)) {
            assertIn(low, "getenv(\"$name\")", "pocketfoundry-low.c")
        }
    }

    @Test fun `libhybris reads Android's properties by the names the app sets`() {
        assertIn(File("../runtime/hybris/patches/0003-properties-android-values-from-the-app.patch").readText(),
                 "getenv(\"${Route.HYBRIS_PROPERTIES}\")", "hybris 0003")
        assertIn(File("../runtime/hybris/patches/0004-linker-android-10-config.patch").readText(),
                 "getenv(\"${Route.HYBRIS_VNDK}\")", "hybris 0004")
    }

    @Test fun `the screen's lines in screen log start as our Termux X11 patches write them`() {
        val patches = listOf("0010-screen-buffers-to-stderr.patch", "0011-detailed-logs.patch")
            .joinToString("") { File("../third_party/patches/termux-x11/$it").readText() }
        for (start in ScreenLog.SCREEN_LINES) assertIn(patches, "fprintf(stderr, \"$start", "termux-x11 0010/0011")
    }

    @Test fun `the smallest UI scale the app asks for is one our SDL takes`() {
        assertIn(File("../runtime/sdl/patches/0003-pocketfoundry-scale-below-one.patch").readText(),
                 "value >= ${ResolutionScale.MIN_UI_SCALE}f", "sdl 0003")
    }

    private val paths = Paths(File("/files"), File("/lib"))

    @Test fun `every file the app reads is in the runtime`() {
        val entries = runtimeEntries()
        for (file in paths.shipped) {
            val path = file.relativeTo(paths.files).path
            assertTrue("$path isn't in the runtime", entries.any { it.removeSuffix("/") == path })
        }
    }

    @Test fun `Mesa's library names its version`() {
        assertTrue(runtimeEntries().any { it.startsWith("usr/lib/libgallium-") && it.endsWith(".so") })
    }

    @Test fun `the runtime says where it was built to be unpacked`() {
        runtimeEntries()
        assertTrue(File(APK, "assets/runtime.prefix").readText().trim().endsWith("/files/usr"))
    }

    private fun runtimeEntries(): List<String> {
        assumeTrue("the runtime isn't built", RUNTIME.exists())
        return entries
    }

    companion object {
        private val APK = File("../runtime/out/apk")
        private val RUNTIME = File(APK, "assets/runtime.tar.xz")
        private val entries: List<String> by lazy {
            val tar = ProcessBuilder("sh", "-c", "xz -dc '${RUNTIME.path}' | tar -t").redirectErrorStream(true).start()
            tar.inputStream.bufferedReader().readLines().also { assertTrue("xz or tar failed", tar.waitFor() == 0) }
        }
    }
}
