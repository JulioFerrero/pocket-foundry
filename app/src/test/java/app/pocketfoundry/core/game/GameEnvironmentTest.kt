package app.pocketfoundry.core.game

import app.pocketfoundry.core.drivers.Route
import app.pocketfoundry.core.system.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class GameEnvironmentTest {
    private val paths = Paths(File("/files"), File("/lib"))
    private val layer = paths.glLayer.path
    private val mobileGlues = mapOf(
        "SDL_OPENGL_LIBRARY" to "/d/libmobileglues.so", "SDL_EGL_LIBRARY" to "/d/libmgx11.so",
        "SDL_VIDEO_FORCE_EGL" to "1")

    @Test fun `in front of Mesa the layer loads the runtime's OpenGL and EGL and counts the GPU memory`() {
        val over = GameEnvironment.layer(mapOf("MESA_LOADER_DRIVER_OVERRIDE" to "zink"), paths, Route.PHONE,
                                         low = false)
        assertEquals(layer, over["SDL_OPENGL_LIBRARY"])
        assertEquals(layer, over["SDL_EGL_LIBRARY"])
        assertEquals("libGL.so.1", over[GameEnvironment.LOW_GL])
        assertEquals("libEGL.so.1", over[GameEnvironment.LOW_EGL])
        assertEquals(paths.gpuMemory.path, over[GameEnvironment.GPU_MEMORY])
        assertNull(over[GameEnvironment.LOW_HALF])
        assertEquals("zink", over["MESA_LOADER_DRIVER_OVERRIDE"])
    }

    @Test fun `in front of MobileGlues the layer loads the libraries SDL was given`() {
        val over = GameEnvironment.layer(mobileGlues, paths, Route.MOBILEGLUES, low = false)
        assertEquals("/d/libmobileglues.so", over[GameEnvironment.LOW_GL])
        assertEquals("/d/libmgx11.so", over[GameEnvironment.LOW_EGL])
        assertEquals(layer, over["SDL_OPENGL_LIBRARY"])
        assertEquals(layer, over["SDL_EGL_LIBRARY"])
        assertEquals("1", over["SDL_VIDEO_FORCE_EGL"])
        assertEquals(paths.gpuMemory.path, over[GameEnvironment.GPU_MEMORY])
    }

    @Test fun `ASTC gives the layer a folder for its blocks`() {
        val over = GameEnvironment.layer(mobileGlues, paths, Route.MOBILEGLUES, low = false, astc = true)
        assertEquals("/cache/astc", over[GameEnvironment.LOW_ASTC])
        assertEquals("/files/factorio/atlas-cache.dat.astc", over[GameEnvironment.LOW_ASTC_PINS])
        assertEquals(layer, over["SDL_OPENGL_LIBRARY"])
        assertNull(GameEnvironment.layer(mobileGlues, paths, Route.MOBILEGLUES, low = false)[GameEnvironment.LOW_ASTC])
    }

    @Test fun `Low sprites turn the layer's halving on`() {
        for (route in listOf(Route.MESA_VULKAN, Route.MOBILEGLUES)) {
            val over = GameEnvironment.layer(mobileGlues, paths, route, low = true)
            assertEquals("1", over[GameEnvironment.LOW_HALF])
            assertEquals(paths.gpuMemory.path, over[GameEnvironment.GPU_MEMORY])
        }
    }

    @Test fun `on the CPU the layer stays out unless Low sprites need it, and counts nothing`() {
        val environment = mapOf("GALLIUM_DRIVER" to "llvmpipe")
        assertEquals(environment, GameEnvironment.layer(environment, paths, Route.CPU, low = false))
        val low = GameEnvironment.layer(environment, paths, Route.CPU, low = true)
        assertEquals(layer, low["SDL_OPENGL_LIBRARY"])
        assertEquals("1", low[GameEnvironment.LOW_HALF])
        assertNull(low[GameEnvironment.GPU_MEMORY])
    }

    @Test fun `mergeEnvironment combines maps and LD_PRELOAD entries without overwriting or duplicating them`() {
        val base = mapOf("FOO" to "bar", "LD_PRELOAD" to "/a.so:/b.so /c.so")
        val merged = GameEnvironment.mergeEnvironment(
            base,
            mapOf("COLD" to "1", "LD_PRELOAD" to "/b.so:/d.so"),
            mapOf("STEAM" to paths.steamSocket.path, "LD_PRELOAD" to paths.steamAchievements.path),
            emptyMap(),
        )
        assertEquals("/a.so:/b.so:/c.so:/d.so:${paths.steamAchievements.path}", merged["LD_PRELOAD"])
        assertEquals("bar", merged["FOO"])
        assertEquals("1", merged["COLD"])
        assertEquals(paths.steamSocket.path, merged["STEAM"])
        assertNull(
            GameEnvironment.mergeEnvironment(
                mapOf("FOO" to "bar"),
                mapOf("LD_PRELOAD" to " :\t "),
            )["LD_PRELOAD"]
        )
    }

    @Test fun `mergeEnvironment overrides later scalar variables`() {
        val merged = GameEnvironment.mergeEnvironment(
            mapOf("FOO" to "one", "KEEP" to "yes"),
            mapOf("FOO" to "two"),
        )
        assertEquals("two", merged["FOO"])
        assertEquals("yes", merged["KEEP"])
    }
}
