package app.pocketfoundry.core.game

import org.junit.Assert.assertEquals
import org.junit.Test

class GameEnvironmentTest {
    private val layer = "/usr/lib/libpocketfoundry-low.so"

    @Test fun `in front of Mesa Low sprites' layer loads the runtime's OpenGL and EGL`() {
        val over = GameEnvironment.lowSprites(mapOf("MESA_LOADER_DRIVER_OVERRIDE" to "zink"), layer)
        assertEquals(layer, over["SDL_OPENGL_LIBRARY"])
        assertEquals(layer, over["SDL_EGL_LIBRARY"])
        assertEquals("libGL.so.1", over[GameEnvironment.LOW_GL])
        assertEquals("libEGL.so.1", over[GameEnvironment.LOW_EGL])
        assertEquals("zink", over["MESA_LOADER_DRIVER_OVERRIDE"])
    }

    @Test fun `in front of MobileGlues Low sprites' layer loads the libraries SDL was given`() {
        val over = GameEnvironment.lowSprites(mapOf("SDL_OPENGL_LIBRARY" to "/d/libmobileglues.so",
                                         "SDL_EGL_LIBRARY" to "/d/libmgx11.so", "SDL_VIDEO_FORCE_EGL" to "1"), layer)
        assertEquals("/d/libmobileglues.so", over[GameEnvironment.LOW_GL])
        assertEquals("/d/libmgx11.so", over[GameEnvironment.LOW_EGL])
        assertEquals(layer, over["SDL_OPENGL_LIBRARY"])
        assertEquals(layer, over["SDL_EGL_LIBRARY"])
        assertEquals("1", over["SDL_VIDEO_FORCE_EGL"])
    }
}
