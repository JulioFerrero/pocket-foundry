package app.pocketfoundry.core.game

import app.pocketfoundry.core.drivers.Drivers.Compression
import app.pocketfoundry.core.system.Settings.SpriteQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FactorioConfigTest {
    private fun update(ini: String, keyboard: Boolean = false, compression: Compression = Compression.GPU,
                       textures: String? = null, effects: Boolean? = null, atlasCache: Boolean = true,
                       noGpuMemory: Boolean = false, lowVram: Boolean = false, lightLoading: Boolean = false,
                       lightLoadingApplied: Boolean = false, interfaceScale: Int? = null) =
        FactorioConfig.update(ini, "/game/data", "/game/write", keyboard, SpriteQuality.MEDIUM, compression, textures, effects,
                              atlasCache, noGpuMemory, lowVram, lightLoading, lightLoadingApplied, interfaceScale)

    private fun value(ini: String, section: String, key: String) = ini.lines()
        .dropWhile { it != "[$section]" }.drop(1).takeWhile { !it.startsWith("[") }
        .firstOrNull { it.startsWith("$key=") }?.substringAfter('=')

    @Test fun `hiding the GPU's memory means atlases at most 8192 wide and no streaming, else as they were`() {
        val hidden = update("", noGpuMemory = true)
        assertEquals("8192", value(hidden, "graphics", "max-texture-size"))
        assertEquals("false", value(hidden, "graphics", "texture-streaming"))
        assertNull(value(update(""), "graphics", "max-texture-size"))
        assertNull(value(update(""), "graphics", "texture-streaming"))
    }

    @Test fun `light loading keeps atlases at most 4096 wide, on any route`() {
        assertEquals("4096", value(update("", lightLoading = true), "graphics", "max-texture-size"))
        assertEquals("4096", value(update("", noGpuMemory = true, lightLoading = true), "graphics", "max-texture-size"))
    }

    @Test fun `light loading loads sprites on one thread`() {
        assertEquals("1", value(update("", lightLoading = true), "graphics", "max-sprite-loading-threads"))
        assertEquals(null, value(update(""), "graphics", "max-sprite-loading-threads"))
    }

    @Test fun `light loading turned off gives the game its own values back`() {
        val light = update("", lightLoading = true)
        val off = update(light, lightLoadingApplied = true)
        assertEquals("0", value(off, "graphics", "max-texture-size"))
        assertEquals("32", value(off, "graphics", "max-sprite-loading-threads"))
        assertEquals("8192", value(update(light, noGpuMemory = true, lightLoadingApplied = true), "graphics",
                                   "max-texture-size"))
    }

    @Test fun `light loading makes fast start's cache again`() {
        assertEquals("mobileglues · 2.3.0 · light loading",
                     FactorioConfig.cacheMaker("mobileglues · 2.3.0", low = false, lightLoading = true))
    }

    @Test fun `setIni adds a missing section at the end`() {
        assertEquals("; version=13\n[general]\nlocale=\n\n[graphics]\na=1\n",
                     FactorioConfig.setIni("; version=13\n[general]\nlocale=\n", "graphics", "a", "1"))
    }

    @Test fun `setIni adds a missing key right under its section's header`() {
        assertEquals("[graphics]\na=1\nb=2\n\n[sound]\nc=3\n",
                     FactorioConfig.setIni("[graphics]\nb=2\n\n[sound]\nc=3\n", "graphics", "a", "1"))
    }

    @Test fun `setIni replaces the key's value in its section`() {
        assertEquals("[graphics]\na=1\nb=2\n", FactorioConfig.setIni("[graphics]\na=0\nb=2\n", "graphics", "a", "1"))
    }

    @Test fun `setIni leaves the same key in a later section alone`() {
        assertEquals("[graphics]\na=1\nb=2\n\n[sound]\na=0\n",
                     FactorioConfig.setIni("[graphics]\nb=2\n\n[sound]\na=0\n", "graphics", "a", "1"))
    }

    @Test fun `setIni leaves the same key in an earlier section alone`() {
        assertEquals("[sound]\na=0\n\n[graphics]\na=1\nb=2\n",
                     FactorioConfig.setIni("[sound]\na=0\n\n[graphics]\nb=2\n", "graphics", "a", "1"))
    }

    @Test fun `setIni doesn't count a commented-out default as the key`() {
        assertEquals("[graphics]\na=1\n; a=0\n", FactorioConfig.setIni("[graphics]\n; a=0\n", "graphics", "a", "1"))
    }

    @Test fun `setIni replaces every copy of the key in the section`() {
        assertEquals("[graphics]\na=1\na=1\n", FactorioConfig.setIni("[graphics]\na=0\na=5\n", "graphics", "a", "1"))
    }

    @Test fun `setIni takes regex characters in keys and values literally`() {
        assertEquals("[s]\na.b=\$1\\\naxb=0\n", FactorioConfig.setIni("[s]\naxb=0\n", "s", "a.b", "\$1\\"))
        assertEquals("[s]\na.b=\$1\\\n", FactorioConfig.setIni("[s]\na.b=0\n", "s", "a.b", "\$1\\"))
    }

    @Test fun `a new config gets the version header and all our settings`() {
        val config = update("")
        assertTrue(config.startsWith("; version=13\n"))
        assertEquals("/game/write", value(config, "path", "write-data"))
        assertEquals("/game/data", value(config, "path", "read-data"))
        assertEquals("game-controller", value(config, "input", "input-method"))
        assertEquals("1.25", value(config, "interface", "custom-proportional-ui-scale"))
        assertEquals("manual-display-points", value(config, "interface", "ui-scale-mode"))
        assertEquals("true", value(config, "graphics", "gpu-accelerated-compression"))
        assertEquals("true", value(config, "graphics", "gpu-accelerated-mipmap-compression"))
        assertEquals("medium", value(config, "graphics", "graphics-quality"))
    }

    @Test fun `Low sprites tell Factorio Medium, its own sprites the layer makes smaller`() {
        val low = FactorioConfig.update("", "/game/data", "/game/write", false, SpriteQuality.LOW, Compression.CPU, null, null,
                                        true)
        assertEquals("medium", value(low, "graphics", "graphics-quality"))
        val high = FactorioConfig.update("", "/game/data", "/game/write", false, SpriteQuality.HIGH, Compression.CPU, null,
                                         null, true)
        assertEquals("high", value(high, "graphics", "graphics-quality"))
    }

    @Test fun `the CPU compresses for Low, and no compression stays none`() {
        assertEquals(Compression.CPU, FactorioConfig.compression(Compression.GPU, low = true))
        assertEquals(Compression.CPU, FactorioConfig.compression(Compression.CPU, low = true))
        assertEquals(Compression.NONE, FactorioConfig.compression(Compression.NONE, low = true))
        assertEquals(Compression.GPU, FactorioConfig.compression(Compression.GPU, low = false))
    }

    @Test fun `the layer's ASTC is for sprites at the game's size, so Low has the CPU compress`() {
        assertEquals(Compression.CPU, FactorioConfig.compression(Compression.ASTC, low = true))
        assertEquals(Compression.ASTC, FactorioConfig.compression(Compression.ASTC, low = false))
    }

    @Test fun `a cache made with Low has its own maker`() {
        assertEquals("mobileglues · 2.3.0 · low sprites", FactorioConfig.cacheMaker("mobileglues · 2.3.0", low = true))
        assertEquals("mobileglues · 2.3.0", FactorioConfig.cacheMaker("mobileglues · 2.3.0", low = false))
    }

    @Test fun `a cache made with the layer's ASTC has its own maker`() {
        assertEquals("mobileglues · 2.3.0 · ASTC", FactorioConfig.cacheMaker("mobileglues · 2.3.0", low = false, astc = true))
    }

    @Test fun `fast start's cache goes when a block it names is gone`() {
        val folder = kotlin.io.path.createTempDirectory().toFile()
        try {
            val names = File(folder, "atlas-cache.dat.astc")
            val blocks = File(folder, "astc").apply { mkdirs() }
            assertFalse(FactorioConfig.blocksGone(names, blocks))
            File(blocks, "a-8192x8192-fastest.astc").writeText("")
            names.writeText("a-8192x8192-fastest.astc\n")
            assertFalse(FactorioConfig.blocksGone(names, blocks))
            names.writeText("a-8192x8192-fastest.astc\nb-4096x2048-fastest.astc\n")
            assertTrue(FactorioConfig.blocksGone(names, blocks))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun `the player's other settings and the version header stay`() {
        val config = update("; version=11\n[general]\nlocale=es\n\n" +
                            "[graphics]\ngraphics-quality=high\nmax-texture-size=4096\n")
        assertTrue(config.startsWith("; version=11\n"))
        assertEquals("es", value(config, "general", "locale"))
        assertEquals("medium", value(config, "graphics", "graphics-quality"))
        assertEquals("4096", value(config, "graphics", "max-texture-size"))
    }

    @Test fun `a file without a version header starts over`() {
        val config = update("[general]\nlocale=es\n")
        assertTrue(config.startsWith("; version=13\n"))
        assertFalse(config.contains("locale"))
    }

    @Test fun `updating twice gives the same file`() {
        val once = update("; version=13\n[general]\nlocale=es\n", effects = false)
        assertEquals(once, update(once, effects = false))
    }

    @Test fun `low VRAM is turned on when asked, and the player's choice stays otherwise`() {
        assertEquals("true", value(update("", lowVram = true), "graphics", "optimize-for-low-vram"))
        val turnedOff = update("", lowVram = true).replace("optimize-for-low-vram=true", "optimize-for-low-vram=false")
        assertEquals("false", value(update(turnedOff), "graphics", "optimize-for-low-vram"))
        assertNull(value(update(""), "graphics", "optimize-for-low-vram"))
    }

    @Test fun `fast start keeps the atlases on storage, compressed`() {
        val config = update("")
        assertEquals("true", value(config, "graphics", "cache-sprite-atlas"))
        assertEquals("true", value(config, "graphics", "compress-sprite-atlas-cache"))
        assertEquals("false", value(update(config, atlasCache = false), "graphics", "cache-sprite-atlas"))
    }

    @Test fun `keyboard picks keyboard and mouse`() {
        assertEquals("keyboard-and-mouse", value(update("", keyboard = true), "input", "input-method"))
    }

    @Test fun `a driver without GPU compression turns it off`() {
        val config = update("", compression = Compression.CPU)
        assertEquals("false", value(config, "graphics", "gpu-accelerated-compression"))
        assertEquals("false", value(config, "graphics", "gpu-accelerated-mipmap-compression"))
    }

    private val playerCompression = "; version=13\n[graphics]\ntexture-compression-level=high-quality\n"

    @Test fun `a textures choice sets the texture compression`() {
        val config = update(playerCompression, compression = Compression.NONE, textures = "none")
        assertEquals("none", value(config, "graphics", "texture-compression-level"))
        assertEquals("false", value(config, "graphics", "gpu-accelerated-compression"))
    }

    @Test fun `no textures choice keeps the player's texture compression`() {
        val config = update(playerCompression)
        assertEquals("high-quality", value(config, "graphics", "texture-compression-level"))
    }

    @Test fun `a driver that needs them gets uncompressed textures`() {
        assertEquals("none", FactorioConfig.textures(uncompressed = true, uncompressedApplied = false))
        assertEquals("none", FactorioConfig.textures(uncompressed = true, uncompressedApplied = true))
    }

    @Test fun `the next driver puts the default compression back once`() {
        assertEquals("low-quality", FactorioConfig.textures(uncompressed = false, uncompressedApplied = true))
    }

    @Test fun `otherwise the game's menu decides the texture compression`() {
        assertNull(FactorioConfig.textures(uncompressed = false, uncompressedApplied = false))
    }

    @Test fun `a config Factorio wrote itself, its defaults commented out, gets the app's UI scale`() {
        val written = """
            ; version=13
            ; This is INI file : https://en.wikipedia.org/wiki/INI_file#Format
            ; Semicolons (;) at the beginning of the line indicate a comment. Comment lines are ignored.
            [path]
            read-data=__PATH__executable__/../../data
            write-data=__PATH__system-write-data__

            [interface]
            ; show-tips-and-tricks=true
            ; ui-scale-mode=auto
            ; custom-proportional-ui-scale=1

        """.trimIndent()
        val config = update(written)
        assertEquals("manual-display-points", value(config, "interface", "ui-scale-mode"))
        assertEquals("1.25", value(config, "interface", "custom-proportional-ui-scale"))
        assertEquals(config, update(config))
    }

    @Test fun `a UI scale mode the player chose stays`() {
        val config = update("; version=13\n[interface]\nui-scale-mode=auto\n")
        assertEquals("auto", value(config, "interface", "ui-scale-mode"))
        assertNull(value(config, "interface", "custom-proportional-ui-scale"))
    }

    @Test fun `the interface size picked in the app replaces whatever Factorio had`() {
        for (before in listOf("", "; version=13\n[interface]\nui-scale-mode=auto\n", update(""))) {
            val config = update(before, interfaceScale = 170)
            assertEquals("manual-display-points", value(config, "interface", "ui-scale-mode"))
            assertEquals("1.7", value(config, "interface", "custom-proportional-ui-scale"))
            assertEquals(170, FactorioConfig.interfaceScale(config))
            assertEquals(config, update(config))
        }
    }

    @Test fun `the interface size shown is the one Factorio has`() {
        assertEquals(125, FactorioConfig.interfaceScale(""))
        assertEquals(125, FactorioConfig.interfaceScale(update("")))
        assertEquals(100, FactorioConfig.interfaceScale("[interface]\nui-scale-mode=manual-display-points\n; custom-proportional-ui-scale=1\n"))
        assertEquals(135, FactorioConfig.interfaceScale("[interface]\ncustom-proportional-ui-scale=1.350000\nui-scale-mode=manual-display-points\n"))
        assertNull(FactorioConfig.interfaceScale("[interface]\nui-scale-mode=auto\n"))
    }

    @Test fun `no effects choice leaves the effect settings alone`() {
        val config = update("; version=13\n[graphics]\nshow-smoke=false\n")
        assertEquals("false", value(config, "graphics", "show-smoke"))
        assertNull(value(config, "graphics", "show-clouds"))
    }

    @Test fun `an effects choice sets every effect setting`() {
        val effects = listOf("show-smoke", "show-clouds", "show-decoratives", "high-quality-terrain")
        val off = update("; version=13\n[graphics]\nshow-smoke=true\n", effects = false)
        for (key in effects) assertEquals(key, "false", value(off, "graphics", key))
        val on = update(off, effects = true)
        for (key in effects) assertEquals(key, "true", value(on, "graphics", key))
        assertFalse(on, on.lines().any { it.endsWith("=false") })
    }

    @Test fun `Light forces the effects off`() {
        assertEquals(false, FactorioConfig.effects(light = true, lightApplied = false))
        assertEquals(false, FactorioConfig.effects(light = true, lightApplied = true))
    }

    @Test fun `turning Light off turns the effects on once`() {
        assertEquals(true, FactorioConfig.effects(light = false, lightApplied = true))
    }

    @Test fun `without Light the game's menu decides`() {
        assertNull(FactorioConfig.effects(light = false, lightApplied = false))
    }
}
