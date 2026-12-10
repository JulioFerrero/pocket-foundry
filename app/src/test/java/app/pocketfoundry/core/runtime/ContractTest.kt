package app.pocketfoundry.core.runtime

import app.pocketfoundry.core.controller.InputBridge
import app.pocketfoundry.core.controller.PadAxis
import app.pocketfoundry.core.controller.PadButton
import app.pocketfoundry.core.drivers.Catalog
import app.pocketfoundry.core.drivers.DriverCheck
import app.pocketfoundry.core.drivers.Route
import app.pocketfoundry.core.game.AudioBridge
import app.pocketfoundry.core.game.FrameCounter
import app.pocketfoundry.core.game.GameEnvironment
import app.pocketfoundry.core.game.GameHints
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.ResolutionScale
import app.pocketfoundry.core.system.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** C's spacing, line breaks and expressions can change without changing what it does; the names and values can't. */
class ContractTest {
    private val sdl = read("runtime/sdl/pocketfoundry/SDL_pocketfoundry.c")
    private val environment = Sdl.environment(Paths(File("/files"), File("/lib")))

    private fun read(path: String) = File("../$path").readText()

    private fun assertCalls(source: String, function: String, name: String, where: String) =
        assertTrue("$where doesn't call $function(\"$name\")",
                   Regex("""\b${Regex.escape(function)}\s*\(\s*"${Regex.escape(name)}"\s*\)""").containsMatchIn(source))

    private fun define(source: String, name: String): String =
        Regex("""(?m)^\s*#\s*define\s+$name\s+(.*?)\s*$""").find(source)?.groupValues?.get(1)
            ?: throw AssertionError("no #define $name")

    private fun string(literal: String) = literal.removeSurrounding("\"")

    @Test fun `our SDL reads the sockets and the frame cap the app names`() {
        for (name in environment.keys.filter { it.startsWith("POCKETFOUNDRY_") }) {
            assertCalls(sdl, "SDL_getenv", name, "SDL_pocketfoundry.c")
        }
    }

    @Test fun `our SDL's audio driver is the one the app picks`() {
        val name = environment.getValue("SDL_AUDIO_DRIVER")
        assertTrue(Regex("""\.name\s*=\s*"${Regex.escape(name)}"""").containsMatchIn(sdl))
    }

    @Test fun `the sound stream and the frames file start with the magic the app reads`() {
        assertEquals(AudioBridge.MAGIC, string(define(sdl, "AUDIO_MAGIC")))
        assertEquals(FrameCounter.MAGIC, string(define(sdl, "FRAMES_MAGIC")))
    }

    @Test fun `the input socket's messages are the same bytes to our SDL and the app`() {
        val header = File("../runtime/sdl/pocketfoundry/SDL_pocketfoundry_input.h").absoluteFile
        class Sent(val kind: Char, val index: Int, val value: Int)
        fun axis(axis: PadAxis, value: Int) = Sent(InputBridge.AXIS, axis.ordinal, InputBridge.wireValue(axis, value))
        val sent = listOf(Sent(InputBridge.BUTTON, PadButton.DPAD_RIGHT.ordinal, 1), axis(PadAxis.LEFT_Y, -258),
                          axis(PadAxis.RIGHT_X, 32767), axis(PadAxis.RIGHT_TRIGGER, 0))
        val bytes = sent.map { InputBridge.encode(it.kind, it.index, it.value) }
            .joinToString { m -> m.joinToString(prefix = "{", postfix = "}") { "${it.toInt() and 0xFF}" } }
        // SDL halves its 16-bit strength.
        val strengths = listOf(0, 1, 0x1234, 0xFFFF shr 1)
        val output = HostCc.output("""
            #include <stdio.h>
            #include "${header.path}"
            static const uint8_t sent[][POCKETFOUNDRY_MESSAGE_SIZE] = { $bytes };
            static const uint16_t strengths[] = { ${strengths.joinToString()} };
            static void print(const uint8_t *m) { printf("%d %d %d %d\n", m[0], m[1], m[2], m[3]); }
            int main(void) {
                printf("%d %c %c %c %c\n", POCKETFOUNDRY_MESSAGE_SIZE, POCKETFOUNDRY_BUTTON, POCKETFOUNDRY_AXIS,
                       POCKETFOUNDRY_RUMBLE, POCKETFOUNDRY_TEXT_INPUT);
                for (unsigned i = 0; i < sizeof(sent) / sizeof(sent[0]); i++)
                    printf("%c %d %d\n", sent[i][0], sent[i][1], POCKETFOUNDRY_MessageValue(sent[i]));
                uint8_t message[POCKETFOUNDRY_MESSAGE_SIZE];
                for (unsigned i = 0; i < sizeof(strengths) / sizeof(strengths[0]); i++) {
                    POCKETFOUNDRY_Message(message, POCKETFOUNDRY_RUMBLE, 0, strengths[i]);
                    print(message);
                }
                POCKETFOUNDRY_Message(message, POCKETFOUNDRY_TEXT_INPUT, 1, 0);
                print(message);
                POCKETFOUNDRY_Message(message, POCKETFOUNDRY_TEXT_INPUT, 0, 0);
                print(message);
                return 0;
            }
        """.trimIndent(), flags = listOf("-Wall", "-Wextra")).lines()
        with(InputBridge) { assertEquals("$MESSAGE_SIZE $BUTTON $AXIS $RUMBLE $TEXT_INPUT", output[0]) }
        assertEquals(sent.map { "${it.kind} ${it.index} ${it.value}" }, output.subList(1, 1 + sent.size))
        val received = output.drop(1 + sent.size).filter { it.isNotEmpty() }
            .map { line -> line.split(' ').map { it.toInt().toByte() }.toByteArray() }
        for ((strength, message) in strengths.zip(received)) {
            assertEquals(InputBridge.RUMBLE.code.toByte(), message[0])
            assertEquals(strength, InputBridge.rumbleStrength(message))
        }
        val (on, off) = received.drop(strengths.size)
        assertEquals(InputBridge.TEXT_INPUT.code.toByte(), on[0])
        assertEquals(InputBridge.TEXT_INPUT.code.toByte(), off[0])
        assertNotEquals(0.toByte(), on[1])
        assertEquals(0.toByte(), off[1])
        for (name in listOf("POCKETFOUNDRY_Message", "POCKETFOUNDRY_MessageValue", "POCKETFOUNDRY_BUTTON",
                            "POCKETFOUNDRY_AXIS", "POCKETFOUNDRY_RUMBLE", "POCKETFOUNDRY_TEXT_INPUT")) {
            assertTrue("SDL_pocketfoundry.c doesn't use $name", Regex("""\b$name\b""").containsMatchIn(sdl))
        }
    }

    @Test fun `the pad SDL makes has the app's buttons`() {
        val last = Regex("""nbuttons\s*=\s*SDL_GAMEPAD_BUTTON_(\w+)\s*\+\s*1\b""").find(sdl)?.groupValues?.get(1)
        assertEquals(PadButton.entries.last().name, last)
    }

    @Test fun `the highest frame rate is the game's own, which SDL leaves uncapped`() {
        assertEquals(Settings.FRAME_RATES.max(), define(sdl, "GAME_UPS").toInt())
    }

    @Test fun `our glibc's loader finds a restarted program's libraries by the name the app sets`() {
        assertCalls(read("runtime/glibc/termux-patches/set-ld-variables.patch"), "getenv", Program.RESTART_LIBRARIES,
                    "set-ld-variables.patch")
    }

    @Test fun `libhybris finds its linker by the name the app sets`() {
        val bridge = File("../runtime/hybris/libhybris/hybris/common/linker_bridge.c")
        // CI's test job checks out Termux:X11 and no other submodule.
        assumeTrue("libhybris isn't checked out", bridge.exists())
        assertCalls(bridge.readText(), "getenv", Program.HYBRIS_LINKER_DIR, "linker_bridge.c")
    }

    @Test fun `the X server's settings in the drivers' checkboxes are names Termux X11 reads`() {
        val x11 = File("../third_party/termux-x11/lorie/src/main/cpp/lorie").walk()
            .filter { it.extension in setOf("c", "cpp", "h") }.joinToString("\n") { it.readText() }
        val names = Catalog.APP_SETTINGS.values.flatten().flatMap { it.env.keys }
        assertTrue(names.isNotEmpty())
        for (name in names) assertCalls(x11, "getenv", name, "Termux:X11's X server")
    }

    @Test fun `Detailed logs reach the Mesa and Termux X11 patches by one name`() {
        for (patch in listOf("runtime/mesa/patches/0003-zink-detailed-logs-and-hidden-extensions.patch",
                             "third_party/patches/termux-x11/0005-logs-for-the-app.patch")) {
            assertCalls(read(patch), "getenv", GameEnvironment.DETAILED_LOGS, patch)
        }
    }

    @Test fun `the driver check hides extensions and adds the layer by the names Mesa and our build use`() {
        assertCalls(read("runtime/mesa/patches/0003-zink-detailed-logs-and-hidden-extensions.patch"), "getenv",
                    DriverCheck.HIDE, "mesa 0003")
        assertTrue(Regex(""""name"\s*:\s*"${DriverCheck.TIMELINE_LAYER}"""")
                       .containsMatchIn(read("runtime/hybris/build-hybris.sh")))
    }

    private val driverCheck = read("runtime/programs/pocketfoundry-drivercheck.c")

    /** Its lines start with the name it gives on_crash. */
    private fun driverCheckLine(name: String) =
        Regex("""on_crash\s*\(\s*"(.*?)"\s*\)""").find(driverCheck)!!.groupValues[1] + ": " +
            string(define(driverCheck, name))

    private fun exitCode(c: String) = when (c) {
        "EXIT_SUCCESS" -> 0
        "EXIT_FAILURE" -> 1
        else -> c.toInt()
    }

    @Test fun `the driver check's program answers right or wrong as the app reads it`() {
        val (right, wrong) = Regex("""return\s+\(?\s*right\s*\)?\s*\?\s*(\w+)\s*:\s*(\w+)\s*;""")
            .findAll(driverCheck).last().destructured
        assertEquals(DriverCheck.RIGHT, exitCode(right))
        assertEquals(DriverCheck.WRONG, exitCode(wrong))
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

    @Test fun `our SDL writes each frame's work where the app's performance hints read it`() {
        assertEquals(GameHints.KEPT.toString(), define(sdl, "WORK_KEPT"))
        val stamp = Regex("""(?s)struct FrameStamp\s*\{(.*?)\};""").find(sdl)?.groupValues?.get(1)
            ?: throw AssertionError("no struct FrameStamp")
        val sizes = mapOf("char" to 1, "Uint32" to 4, "Sint64" to 8)
        var offset = 0
        val offsets = mutableMapOf<String, Int>()
        for (field in Regex("""(\w+)\s+(\w+)(?:\[(\w+)])?;""").findAll(stamp)) {
            val (type, name, count) = field.destructured
            val size = sizes.getValue(type)
            offset = (offset + size - 1) / size * size
            offsets[name] = offset
            offset += size * when (count) {
                "" -> 1
                "WORK_KEPT" -> GameHints.KEPT
                else -> count.toInt()
            }
        }
        assertEquals(GameHints.TARGET, offsets["target_ns"])
        assertEquals(GameHints.WORKED, offsets["worked"])
        assertEquals(GameHints.WORK, offsets["work_ns"])
    }

    @Test fun `the GL layer loads the OpenGL and EGL, halves and writes the GPU memory by the names the app sets`() {
        val layer = read("runtime/programs/pocketfoundry-low.c")
        for (name in listOf(GameEnvironment.LOW_GL, GameEnvironment.LOW_EGL, GameEnvironment.LOW_HALF,
                            GameEnvironment.GPU_MEMORY)) {
            assertCalls(layer, "getenv", name, "pocketfoundry-low.c")
        }
        val on = GameEnvironment.layer(emptyMap(), paths, Route.PHONE, low = true).getValue(GameEnvironment.LOW_HALF)
        assertTrue("pocketfoundry-low.c doesn't take $on for halving",
                   Regex("""strcmp\(\s*\w+\s*,\s*"${Regex.escape(on)}"\s*\)""").containsMatchIn(layer))
    }

    @Test fun `libhybris reads Android's properties by the names the app sets`() {
        assertCalls(read("runtime/hybris/patches/0003-properties-android-values-from-the-app.patch"), "getenv",
                    Route.HYBRIS_PROPERTIES, "hybris 0003")
        assertCalls(read("runtime/hybris/patches/0004-linker-android-10-dlopen-null-and-environ.patch"), "getenv",
                    Route.HYBRIS_VNDK, "hybris 0004")
    }

    @Test fun `the screen's lines in screen log start as our Termux X11 patches write them`() {
        val patch = read("third_party/patches/termux-x11/0005-logs-for-the-app.patch")
        for (start in ScreenLog.SCREEN_LINES) {
            val line = Regex("""fprintf\s*\(\s*stderr\s*,\s*"${Regex.escape(start)}""")
            assertTrue(start, line.containsMatchIn(patch))
        }
    }

    @Test fun `the smallest UI scale the app asks for is one our SDL takes`() {
        val added = read("runtime/sdl/patches/0002-pocketfoundry-scale-below-one.patch").lines()
            .filter { it.startsWith("+") }.joinToString("\n")
        val lowest = Regex("""value\s*>=\s*([0-9.]+)f?""").find(added)!!.groupValues[1].toFloat()
        assertTrue("SDL takes no UI scale under $lowest", lowest <= ResolutionScale.MIN_UI_SCALE)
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

    /** CI's test job runs before the runtime is built, on a checkout without it. */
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
