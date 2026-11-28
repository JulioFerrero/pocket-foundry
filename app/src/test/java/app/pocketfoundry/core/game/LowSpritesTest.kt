package app.pocketfoundry.core.game

import app.pocketfoundry.core.drivers.Drivers.Compression
import org.junit.Assert.assertEquals
import org.junit.Test

class LowSpritesTest {
    private val layer = "/usr/lib/libpocketfoundry-low.so"

    @Test fun `in front of Mesa the layer loads the runtime's OpenGL and EGL`() {
        val over = LowSprites.over(mapOf("MESA_LOADER_DRIVER_OVERRIDE" to "zink"), layer)
        assertEquals(layer, over["SDL_OPENGL_LIBRARY"])
        assertEquals(layer, over["SDL_EGL_LIBRARY"])
        assertEquals("libGL.so.1", over[LowSprites.GL])
        assertEquals("libEGL.so.1", over[LowSprites.EGL])
        assertEquals("zink", over["MESA_LOADER_DRIVER_OVERRIDE"])
    }

    @Test fun `in front of MobileGlues the layer loads the libraries SDL was given`() {
        val over = LowSprites.over(mapOf("SDL_OPENGL_LIBRARY" to "/d/libmobileglues.so",
                                         "SDL_EGL_LIBRARY" to "/d/libmgx11.so", "SDL_VIDEO_FORCE_EGL" to "1"), layer)
        assertEquals("/d/libmobileglues.so", over[LowSprites.GL])
        assertEquals("/d/libmgx11.so", over[LowSprites.EGL])
        assertEquals(layer, over["SDL_OPENGL_LIBRARY"])
        assertEquals(layer, over["SDL_EGL_LIBRARY"])
        assertEquals("1", over["SDL_VIDEO_FORCE_EGL"])
    }

    @Test fun `the CPU compresses for Low, and no compression stays none`() {
        assertEquals(Compression.CPU, LowSprites.compression(Compression.GPU))
        assertEquals(Compression.CPU, LowSprites.compression(Compression.CPU))
        assertEquals(Compression.NONE, LowSprites.compression(Compression.NONE))
    }

    @Test fun `a cache made with Low has its own maker`() {
        assertEquals("mobileglues · 2.3.0 · low sprites", LowSprites.cacheMaker("mobileglues · 2.3.0"))
    }
}
