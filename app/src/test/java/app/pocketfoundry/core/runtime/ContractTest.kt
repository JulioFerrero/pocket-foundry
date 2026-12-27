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
import app.pocketfoundry.core.steam.SteamAchievementBridge
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.ResolutionScale
import app.pocketfoundry.core.system.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.ProtocolFamily
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ClosedChannelException
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory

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

    @Test fun `the Steam achievements hook reads the socket the app names and is built with the runtime`() {
        val header = read("runtime/programs/pocketfoundry-steam-protocol.h")
        val hook = read("runtime/programs/pocketfoundry-steam.c")
        val build = read("runtime/programs/build-programs.sh")
        assertEquals(SteamAchievementBridge.SOCKET_ENV, string(define(header, "PF_STEAM_SOCKET_ENV")))
        assertEquals(SteamAchievementBridge.MAX_ID_LEN, define(header, "PF_STEAM_MAX_ID_LEN").toInt())
        assertEquals(SteamAchievementBridge.UNLOCK_PREFIX_SIZE, define(header, "PF_STEAM_UNLOCK_PREFIX_SIZE").toInt())
        assertEquals(SteamAchievementBridge.HEADER_SIZE, define(header, "PF_STEAM_HEADER_SIZE").toInt())
        assertEquals(SteamAchievementBridge.MAX_BODY_LEN, define(header, "PF_STEAM_MAX_BODY_LEN").toInt())
        assertEquals(SteamAchievementBridge.EVENT_UNLOCK, define(header, "PF_STEAM_EVENT_UNLOCK").toInt())
        assertTrue("pocketfoundry-steam.c doesn't include pocketfoundry-steam-protocol.h",
                   hook.contains("#include \"pocketfoundry-steam-protocol.h\""))
        assertTrue("pocketfoundry-steam.c doesn't call getenv(PF_STEAM_SOCKET_ENV)",
                   Regex("""\bgetenv\s*\(\s*PF_STEAM_SOCKET_ENV\s*\)""").containsMatchIn(hook))
        val steamBuildLine = build.replace("\\\n", " ").lineSequence().firstOrNull { it.contains("libpocketfoundry-steam.so") }
        assertTrue("build-programs.sh doesn't build libpocketfoundry-steam.so", steamBuildLine != null)
        assertTrue("build-programs.sh doesn't enable branch protection for libpocketfoundry-steam.so",
                   steamBuildLine!!.contains("-mbranch-protection=standard"))
        assertTrue("build-programs.sh doesn't link -ldl for libpocketfoundry-steam.so",
                   steamBuildLine.contains("-ldl"))
    }

    @Test fun `the Steam achievements binary wire protocol matches between C and Kotlin`() {
        val header = File("../runtime/programs/pocketfoundry-steam-protocol.h").absoluteFile
        val dir = createTempDirectory("pf-sw").toFile()
        try {
            val bin = File(dir, "wire")
            val src = File(dir, "wire.c").apply {
                writeText("""
                    #include <stdio.h>
                    #include <stdint.h>
                    #include <stdlib.h>
                    #include <string.h>
                    #include "${header.path}"

                    static void emit(const uint8_t* buf, size_t n) {
                        if (n == 0) { fprintf(stderr, "encode failed\n"); exit(1); }
                        fwrite(buf, 1, n, stdout);
                    }

                    int main(void) {
                        uint8_t buf[PF_STEAM_MAX_FRAME_SIZE];
                        const char* a = "getting-on-track";
                        const char* one = "a";
                        char max_id[PF_STEAM_MAX_ID_LEN + 1];
                        memset(max_id, 'z', PF_STEAM_MAX_ID_LEN);
                        max_id[PF_STEAM_MAX_ID_LEN] = '\0';
                        char too_long[PF_STEAM_MAX_ID_LEN + 2];
                        memset(too_long, 'x', PF_STEAM_MAX_ID_LEN + 1);
                        too_long[PF_STEAM_MAX_ID_LEN + 1] = '\0';
                        if (pf_steam_encode_unlock(buf, sizeof buf, "", 0) != 0) return 2;
                        if (pf_steam_encode_unlock(buf, sizeof buf, too_long, PF_STEAM_MAX_ID_LEN + 1) != 0) return 3;
                        if (pf_steam_encode_unlock(NULL, sizeof buf, a, strlen(a)) != 0) return 4;
                        if (pf_steam_encode_unlock(buf, sizeof buf, NULL, 1) != 0) return 5;
                        if (pf_steam_encode_unlock(buf, 3, a, strlen(a)) != 0) return 6;
                        emit(buf, pf_steam_encode_unlock(buf, sizeof buf, a, strlen(a)));
                        emit(buf, pf_steam_encode_unlock(buf, sizeof buf, one, strlen(one)));
                        emit(buf, pf_steam_encode_unlock(buf, sizeof buf, max_id, PF_STEAM_MAX_ID_LEN));
                        return 0;
                    }
                """.trimIndent())
            }
            val compile = ProcessBuilder("cc", "-O2", "-Wall", "-Wextra", "-Wshadow", "-Wstrict-aliasing=2", "-Werror", "-o", bin.path, src.path)
                .redirectErrorStream(true).start()
            val compileOut = compile.inputStream.bufferedReader().readText()
            assertEquals("Compile failed:\n$compileOut", 0, compile.waitFor())
            val raw = ProcessBuilder(bin.path).start().let { p ->
                val bytes = p.inputStream.readBytes()
                val err = p.errorStream.bufferedReader().readText()
                assertEquals("wire binary failed:\n$err", 0, p.waitFor())
                assertEquals("", err)
                bytes
            }
            val input = raw.inputStream()
            val ids = ArrayList<String?>()
            while (true) {
                val frame = SteamAchievementBridge.readFrame(input) ?: break
                ids += SteamAchievementBridge.parseFrame(frame)
            }
            assertEquals(listOf("getting-on-track", "a", "z".repeat(128)), ids)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `the Steam achievements LD_PRELOAD library hooks RELRO and rodata vtables safely`() {
        assumeTrue("Linux only", System.getProperty("os.name").orEmpty().lowercase().contains("linux"))
        val dir = createTempDirectory("pf-s").toFile()
        try {
            val so = File(dir, "libpocketfoundry-steam.so")
            val hookSrc = File("../runtime/programs/pocketfoundry-steam.c").absoluteFile
            val coldSo = File(dir, "libpocketfoundry-cold.so")
            val coldSrc = File("../runtime/programs/pocketfoundry-cold.c").absoluteFile
            val coldDir = File(dir, "cold").apply { mkdirs() }

            fun runChecked(
                cmd: List<String>,
                env: Map<String, String> = emptyMap(),
                removeEnv: List<String> = emptyList(),
            ): String {
                val pb = ProcessBuilder(cmd).redirectErrorStream(true)
                removeEnv.forEach(pb.environment()::remove)
                pb.environment().putAll(env)
                val process = pb.start()
                val out = process.inputStream.bufferedReader().readText()
                assertEquals("Command failed: $cmd\n$out", 0, process.waitFor())
                return out
            }
            runChecked(listOf("cc", "-O2", "-Wall", "-Wextra", "-Wshadow", "-Wstrict-aliasing=2", "-Werror", "-fPIC", "-shared",
                              "-o", so.path, hookSrc.path, "-ldl"))
            runChecked(listOf("cc", "-O2", "-fPIC", "-shared", "-fno-omit-frame-pointer", "-ftls-model=initial-exec",
                              "-o", coldSo.path, coldSrc.path, "-ldl", "-lpthread"))

            val mockSrc = File(dir, "mock.c").apply {
                writeText("""
                    #define _GNU_SOURCE
                    #include <errno.h>
                    #include <stdint.h>
                    #include <stdio.h>
                    #include <stdlib.h>
                    #include <string.h>
                    #include <sys/stat.h>
                    #include <unistd.h>

                    void unlock_stub(void* self, const char* name) __asm__("_ZN21SteamContextInterface17unlockAchievementEPKc");

                    #ifdef RW_VTABLE
                    struct same_page {
                        void* vtable[31];
                        int counter;
                    };
                    struct same_page steam_box __asm__("_ZTV21SteamContextInterface") = {
                        .vtable = { [22] = (void*)unlock_stub },
                        .counter = 1,
                    };
                    #define steam_vtable (steam_box.vtable)
                    #define writable_data_counter (steam_box.counter)
                    #else
                    static int writable_data_counter = 1;
                    extern void* const steam_vtable[31] __asm__("_ZTV21SteamContextInterface");
                    void* const steam_vtable[31] = {
                        #ifdef DUP_UNLOCK_SLOT
                        [20] = (void*)unlock_stub,
                        #endif
                        [22] = (void*)unlock_stub,
                    };
                    #endif

                    void unlock_stub(void* self, const char* name) {
                        (void)self;
                        writable_data_counter += 1;
                        printf("STUB:%s:data=%d\n", name ? name : "(null)", writable_data_counter);
                    }

                    typedef void (*unlock_fn)(void*, const char*);

                    static int probe_stat_list(const char* list) {
                        if (!list || !*list) return 0;
                        char copy[1024];
                        if (strlen(list) >= sizeof copy) return 14;
                        strcpy(copy, list);
                        char* save = NULL;
                        for (char* tok = strtok_r(copy, "|", &save); tok; tok = strtok_r(NULL, "|", &save)) {
                            struct stat st;
                            errno = EAGAIN;
                            const int rc = stat(tok, &st);
                            if (rc == 0) {
                                if (errno != EAGAIN) {
                                    fprintf(stderr, "stat(%s) clobbered errno on success: %d\n", tok, errno);
                                    return 16;
                                }
                            } else if (rc != -1 || errno != ENOENT) {
                                fprintf(stderr, "unexpected stat(%s): rc=%d errno=%d\n", tok, rc, errno);
                                return 15;
                            }
                        }
                        return 0;
                    }

                    int main(void) {
                        #ifdef RW_VTABLE
                        const uintptr_t page = (uintptr_t)sysconf(_SC_PAGESIZE);
                        if (((uintptr_t)&steam_vtable[22] & ~(page - 1)) != ((uintptr_t)&writable_data_counter & ~(page - 1))) {
                            fprintf(stderr, "RW_VTABLE not on same page\n");
                            return 8;
                        }
                        #endif
                        void* mem = malloc(128);
                        if (!mem) return 9;
                        memset(mem, 0x5a, 128);
                        free(mem);

                        // Verify stat() handles NULL without crashing and preserves errno on existing paths.
                        struct stat st_check;
                        const char* volatile null_path = NULL;
                        errno = 0;
                        if (stat(null_path, &st_check) != -1 || errno != EFAULT) {
                            fprintf(stderr, "stat(NULL) unexpected result: errno=%d\n", errno);
                            return 17;
                        }
                        errno = EAGAIN;
                        if (stat(".", &st_check) != 0 || errno != EAGAIN) {
                            fprintf(stderr, "stat('.') failed or clobbered errno: %d\n", errno);
                            return 10;
                        }

                        const char* stat_paths = getenv("MOCK_STAT_PATHS");
                        const int stat_rc = probe_stat_list(stat_paths ? stat_paths : "/nonexistent/factorio/achievements.dat");
                        if (stat_rc != 0) return stat_rc;

                        void* const* volatile vt = &steam_vtable[2];
                        unlock_fn ufn = (unlock_fn)vt[20];
                        errno = EAGAIN;
                        ufn((void*)&vt, "getting-on-track");
                        if (errno != EAGAIN) {
                            fprintf(stderr, "unlockAchievement clobbered errno: %d\n", errno);
                            return 11;
                        }
                        // Invalid IDs are filtered out without clobbering errno (NULL/empty/overlong in C, bad chars in Kotlin).
                        #ifndef DUP_UNLOCK_SLOT
                        char too_long[130];
                        memset(too_long, 'a', 129);
                        too_long[129] = '\0';
                        ufn((void*)&vt, NULL);
                        ufn((void*)&vt, "");
                        ufn((void*)&vt, "bad/id");
                        ufn((void*)&vt, too_long);
                        #endif
                        ufn((void*)&vt, "lazy-bastard");
                        writable_data_counter += 10;
                        printf("FINAL_DATA:%d\n", writable_data_counter);
                        return 0;
                    }
                """.trimIndent())
            }
            val mockPie = File(dir, "mock-pie")
            runChecked(listOf("cc", "-O2", "-fPIE", "-pie", "-Wl,-z,relro,-z,now", "-o", mockPie.path, mockSrc.path))
            val mockNoPie = File(dir, "mock-nopie")
            runChecked(listOf("cc", "-O2", "-fno-pie", "-no-pie", "-o", mockNoPie.path, mockSrc.path))
            val mockRw = File(dir, "mock-rw")
            runChecked(listOf("cc", "-O2", "-DRW_VTABLE", "-fPIE", "-pie", "-Wl,-z,relro,-z,now", "-o", mockRw.path, mockSrc.path))
            val mockDupSlot = File(dir, "mock-dup-slot")
            runChecked(listOf("cc", "-O2", "-DDUP_UNLOCK_SLOT", "-fPIE", "-pie", "-Wl,-z,relro,-z,now", "-o", mockDupSlot.path, mockSrc.path))

            val unrelatedSrc = File(dir, "unrelated.c").apply {
                writeText(
                    """
                    #include <sys/stat.h>
                    int main(void) {
                        struct stat st;
                        (void)stat("/nonexistent/achievements.dat", &st);
                        return 0;
                    }
                    """.trimIndent()
                )
            }
            val unrelatedBin = File(dir, "unrelated")
            runChecked(listOf("cc", "-O2", "-fPIE", "-pie", "-o", unrelatedBin.path, unrelatedSrc.path))

            fun runScenario(
                bin: File,
                preload: String,
                socketOverride: String? = null,
                useSocket: Boolean = true,
                extraEnv: Map<String, String> = emptyMap(),
                expectedCount: Int = 0,
            ): Pair<String, List<String>> {
                val sockFile = File(dir, "s-${System.nanoTime()}")
                val received = Collections.synchronizedList(ArrayList<String>())
                val acceptorError = AtomicReference<Throwable?>()
                val latch = CountDownLatch(expectedCount)
                val server = if (useSocket && socketOverride == null) {
                    (ServerSocketChannel::class.java
                        .getMethod("open", ProtocolFamily::class.java)
                        .invoke(null, StandardProtocolFamily.UNIX) as ServerSocketChannel).also {
                        it.bind(UnixDomainSocketAddress.of(sockFile.toPath()))
                    }
                } else null
                val acceptor = server?.let { srv ->
                    thread(isDaemon = true) {
                        try {
                            while (true) {
                                srv.accept().use { ch ->
                                    val input = Channels.newInputStream(ch)
                                    while (true) {
                                        val frame = SteamAchievementBridge.readFrame(input) ?: break
                                        SteamAchievementBridge.parseFrame(frame)?.let { id ->
                                            received += id
                                            latch.countDown()
                                        }
                                    }
                                }
                            }
                        } catch (_: ClosedChannelException) {
                        } catch (t: Throwable) {
                            acceptorError.compareAndSet(null, t)
                        }
                    }
                }
                val env = HashMap<String, String>(extraEnv).apply {
                    put("LD_PRELOAD", preload)
                    if (socketOverride != null) put(SteamAchievementBridge.SOCKET_ENV, socketOverride)
                    else if (useSocket) put(SteamAchievementBridge.SOCKET_ENV, sockFile.path)
                }
                val removeEnv = if (!useSocket && socketOverride == null) listOf(SteamAchievementBridge.SOCKET_ENV) else emptyList()
                val output = try {
                    runChecked(listOf(bin.path), env, removeEnv).also {
                        if (expectedCount > 0) assertTrue("Timed out waiting for events: $received", latch.await(5, TimeUnit.SECONDS))
                        // Drain any unexpected extra connection queued before child exit.
                        if (server != null) Thread.sleep(20)
                    }
                } finally {
                    server?.close()
                    acceptor?.join(2000)
                    Files.deleteIfExists(sockFile.toPath())
                }
                assertNull("Unexpected acceptor error", acceptorError.get())
                return output to received.toList()
            }

            val expectedIds = listOf("getting-on-track", "lazy-bastard")

            // PIE RELRO, non-PIE .rodata, and writable same-page vtable binaries all hook cleanly and filter invalid IDs.
            for (bin in listOf(mockPie, mockNoPie, mockRw)) {
                val (out, ids) = runScenario(bin, so.path, expectedCount = 2)
                assertTrue(out, !out.contains("STUB:") && out.contains("FINAL_DATA:11"))
                assertTrue(out, out.contains("Steam achievements: detected vanilla session (achievements.dat)"))
                assertTrue(out, out.contains("Steam achievements: unlock getting-on-track"))
                assertEquals(bin.name, expectedIds, ids)
            }

            // Existing achievements.dat file preserves errno across stat() logging, and relative path also matches.
            val existingVanilla = File(dir, "achievements.dat").apply { writeBytes(byteArrayOf(1)) }
            for (vanillaPath in listOf(existingVanilla.path, "achievements.dat")) {
                val (vOut, vIds) = runScenario(
                    mockPie,
                    so.path,
                    extraEnv = mapOf("MOCK_STAT_PATHS" to vanillaPath),
                    expectedCount = 2,
                )
                assertTrue(vOut, vOut.contains("Steam achievements: detected vanilla session (achievements.dat)"))
                assertEquals(expectedIds, vIds)
            }

            // Repeated stat() on achievements.dat only logs vanilla detection once.
            val (repeatOut, repeatIds) = runScenario(
                mockPie,
                so.path,
                extraEnv = mapOf("MOCK_STAT_PATHS" to "/nonexistent/achievements.dat|/nonexistent/achievements.dat"),
                expectedCount = 2,
            )
            assertEquals(1, Regex("detected vanilla session").findAll(repeatOut).count())
            assertEquals(expectedIds, repeatIds)

            // Modded session (achievements-modded.dat) skips unlocks without sending any frames.
            val (moddedOut, moddedIds) = runScenario(
                mockPie,
                so.path,
                extraEnv = mapOf("MOCK_STAT_PATHS" to "/nonexistent/factorio/achievements-modded.dat"),
            )
            assertTrue(moddedOut, !moddedOut.contains("STUB:") && moddedOut.contains("FINAL_DATA:11"))
            assertTrue(moddedOut, moddedOut.contains("Steam achievements: detected modded session (achievements-modded.dat)"))
            assertTrue(moddedOut, moddedOut.contains("Steam achievements: skipped getting-on-track (modded session)"))
            assertTrue(moddedIds.isEmpty())

            // Modded session state is sticky (cannot downgrade MODDED -> VANILLA) and VANILLA -> MODDED upgrades cleanly.
            val (stickyOut, stickyIds) = runScenario(
                mockPie,
                so.path,
                extraEnv = mapOf("MOCK_STAT_PATHS" to "/nonexistent/achievements-modded.dat|/nonexistent/achievements.dat"),
            )
            assertTrue(stickyOut, stickyOut.contains("detected modded session") && !stickyOut.contains("detected vanilla session"))
            assertTrue(stickyIds.isEmpty())

            val (upgradeOut, upgradeIds) = runScenario(
                mockPie,
                so.path,
                extraEnv = mapOf("MOCK_STAT_PATHS" to "/nonexistent/achievements.dat|/nonexistent/achievements-modded.dat"),
            )
            assertTrue(upgradeOut, upgradeOut.contains("detected vanilla session") && upgradeOut.contains("detected modded session"))
            assertTrue(upgradeOut, upgradeOut.contains("Steam achievements: skipped getting-on-track (modded session)"))
            assertTrue(upgradeIds.isEmpty())

            // Fail-closed: no achievements*.dat stat() (or only near-miss / trailing-slash paths) skips all events.
            for (pathsEnv in listOf("", "/nonexistent/my-achievements.dat|/nonexistent/achievements.dat.bak|/nonexistent/achievements.dat/")) {
                val (unknownOut, unknownIds) = runScenario(
                    mockPie,
                    so.path,
                    extraEnv = mapOf("MOCK_STAT_PATHS" to pathsEnv),
                )
                assertTrue(unknownOut, unknownOut.contains("Steam achievements: skipped getting-on-track (session mode unknown)"))
                assertTrue(unknownIds.isEmpty())
            }

            // ICF duplicate vtable slot (matches > 1) refuses to patch ambiguous slots, leaving stubs intact.
            val (dupOut, dupIds) = runScenario(mockDupSlot, so.path)
            assertTrue(dupOut, dupOut.contains("STUB:getting-on-track") && dupOut.contains("FINAL_DATA:13"))
            assertTrue(dupIds.isEmpty())

            // Co-preload with ACTIVE libpocketfoundry-cold.so in BOTH orders.
            val coldEnv = mapOf(
                "POCKETFOUNDRY_COLD" to coldDir.path,
                "POCKETFOUNDRY_COLD_SITES" to "unlockAchievement",
            )
            for (preloadOrder in listOf("${coldSo.path}:${so.path}", "${so.path}:${coldSo.path}")) {
                val (coOut, coIds) = runScenario(mockPie, preloadOrder, extraEnv = coldEnv, expectedCount = 2)
                assertTrue(coOut, coOut.contains("Cold memory: 1 of the game's functions"))
                assertTrue(coOut, coOut.contains("FINAL_DATA:11"))
                assertEquals(expectedIds, coIds)
            }

            // Missing socket does not block or crash and logs send failure.
            val missingSock = File(dir, "missing-socket").path
            val (missOut, _) = runScenario(mockPie, so.path, socketOverride = missingSock)
            assertTrue(missOut, !missOut.contains("STUB:") && missOut.contains("FINAL_DATA:11"))
            assertTrue(missOut, missOut.contains("Steam achievements: unlock getting-on-track failed to send:"))

            // Unset, empty, or overlong socket env disables hook, leaving original stubs intact.
            for (badOverride in listOf(null, "", "/" + "a".repeat(120))) {
                val (disabledOut, disabledIds) = runScenario(mockPie, so.path, socketOverride = badOverride, useSocket = false)
                assertTrue(disabledOut, disabledOut.contains("STUB:getting-on-track") && disabledOut.contains("FINAL_DATA:17"))
                assertTrue(disabledIds.isEmpty())
            }

            // Unrelated binary with no SteamContextInterface stays untouched and does not log stat observations.
            val (unrelatedOut, unrelatedIds) = runScenario(unrelatedBin, so.path)
            assertTrue(unrelatedOut, !unrelatedOut.contains("detected vanilla session"))
            assertTrue(unrelatedIds.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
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
