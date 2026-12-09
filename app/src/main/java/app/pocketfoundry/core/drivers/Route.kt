package app.pocketfoundry.core.drivers

import app.pocketfoundry.core.system.Paths
import java.io.File

enum class Route(
    val engine: String?,
    val anyGpu: Boolean,
    val checked: Boolean,
    val ownMesa: Boolean,
) {
    PHONE("Zink", anyGpu = true, checked = true, ownMesa = false),
    MESA_VULKAN(null, anyGpu = false, checked = true, ownMesa = false),
    IMPORTED(null, anyGpu = false, checked = true, ownMesa = false),
    MESA_OPENGL(null, anyGpu = false, checked = true, ownMesa = true),
    CPU("llvmpipe", anyGpu = true, checked = false, ownMesa = true),
    MOBILEGLUES("MobileGlues", anyGpu = true, checked = false, ownMesa = false),
    LTW("LTW", anyGpu = false, checked = false, ownMesa = false);

    val gles get() = this == MOBILEGLUES || this == LTW

    fun environment(paths: Paths, id: String, vndk: () -> String): Map<String, String> = when (this) {
        // The phone's driver may lack what Zink needs, like null descriptors on Mali.
        PHONE -> mapOf("VK_DRIVER_FILES" to paths.hybrisIcd.path, "VK_LAYER_PATH" to paths.hybris.path,
                       "VK_INSTANCE_LAYERS" to COMPAT_LAYER) + hybris(paths, vndk())
        // Unless its swapchain can load libhybris, the screen copies or uploads every frame (pocket-foundry-drivers'
        // mesa-x11-android-hardware-buffers.patch, in Turnip). A driver without the patch doesn't read it.
        MESA_VULKAN -> hybris(paths, vndk()) + mapOf(
            "VK_DRIVER_FILES" to DriverImport.icd(paths, id).path,
            ANDROID_BUFFERS to hybrisCommon(paths).path)
        // Imported drivers lack the app's wait-before-present patch.
        IMPORTED -> mapOf("VK_DRIVER_FILES" to DriverImport.icd(paths, id).path, "MESA_VK_WSI_DEBUG" to "sw")
        MESA_OPENGL, CPU -> emptyMap()
        MOBILEGLUES -> mobileGlues(DriverImport.folder(paths, id), paths) + hybris(paths, vndk())
        LTW -> ltw(DriverImport.folder(paths, id), paths) + hybris(paths, vndk())
    }

    fun libraryPath(paths: Paths, id: String): List<File> = when {
        this == PHONE -> listOf(paths.lib)
        ownMesa -> listOf(DriverImport.folder(paths, id), paths.lib)
        else -> listOf(paths.lib, DriverImport.folder(paths, id))
    }

    /**
     * The phone's driver has the compat layer already. A driver's own stand-in hides from the layer what it lacks
     * (PANVK_DEBUG; the others have none), and only the phone's driver has Arm's own shader compiler.
     */
    fun textureWays(paths: Paths, environment: Map<String, String>): List<TextureWay> {
        val layer = TextureWay(TextureWay.LAYER, mapOf(CONVERTER to "1") + if (this == PHONE) emptyMap() else mapOf(
            "VK_LAYER_PATH" to listOfNotNull(environment["VK_LAYER_PATH"], paths.hybris.path).joinToString(":"),
            "VK_INSTANCE_LAYERS" to listOfNotNull(environment["VK_INSTANCE_LAYERS"], COMPAT_LAYER).joinToString(":"),
            "PANVK_DEBUG" to listOfNotNull(environment["PANVK_DEBUG"], "no_bc_emul").joinToString(","),
            "HYBRIS_MALI_SPEC_CONSTANTS" to "0"), convertsWhatsMissing = true)
        val layerAt13 = TextureWay(TextureWay.LAYER_VULKAN_13, layer.environment +
                                       ("MESA_VK_VERSION_OVERRIDE" to "1.3"), convertsWhatsMissing = true)
        return when (this) {
            PHONE -> listOf(layer)
            MESA_VULKAN, IMPORTED -> listOf(TextureWay.AS_IT_IS, layer, layerAt13)
            MESA_OPENGL, CPU, MOBILEGLUES, LTW -> listOf(TextureWay.AS_IT_IS)
        }
    }

    /**
     * Mesa unpacks the test picture's compressed squares itself, exactly. Drivers other than PanVK have no BC stand-in
     * of their own, and ignore PANVK_DEBUG.
     */
    fun withoutStandIns(environment: Map<String, String>): Map<String, String> = when (this) {
        PHONE -> mapOf(CONVERTER to "0")
        MESA_VULKAN, IMPORTED ->
            mapOf("PANVK_DEBUG" to listOfNotNull(environment["PANVK_DEBUG"], "no_bc_emul").joinToString(","))
        MESA_OPENGL, CPU, MOBILEGLUES, LTW -> emptyMap()
    }

    companion object {
        fun of(id: String, entry: Catalog.Entry?): Route = if (id == Drivers.PHONE) PHONE else when (entry?.kind) {
            null -> IMPORTED
            Catalog.Kind.VULKAN -> MESA_VULKAN
            Catalog.Kind.OPENGL -> MESA_OPENGL
            Catalog.Kind.CPU -> CPU
            Catalog.Kind.GLES -> MOBILEGLUES
            Catalog.Kind.LTW -> LTW
        }

        fun of(paths: Paths, id: String, listed: Catalog.Entry? = null) =
            of(id, DriverImport.downloaded(paths, id) ?: listed)

        fun of(driver: Drivers.Driver) = of(driver.id, driver.entry)

        internal const val HYBRIS_PROPERTIES = "HYBRIS_PROPERTY_FILE"
        internal const val HYBRIS_VNDK = "HYBRIS_VNDK_VERSION"
        internal const val ANDROID_BUFFERS = "POCKETFOUNDRY_HYBRIS"
        internal const val CONVERTER = "HYBRIS_BC_TEXTURES"
        private const val COMPAT_LAYER = "VK_LAYER_HYBRIS_compat"

        /** libhybris's linker can't read Android's properties; Android 10 names its linker config by VNDK. */
        internal fun hybris(paths: Paths, vndk: String) =
            mapOf(HYBRIS_PROPERTIES to paths.androidProperties.path, HYBRIS_VNDK to vndk)

        fun hybrisCommon(paths: Paths) = File(paths.hybris, "libhybris-common.so.1")

        private fun mobileGlues(folder: File, paths: Paths) = throughMgx11(File(folder, "libmobileglues.so"), paths) +
            ("MG_DIR_PATH" to File(folder, "mobileglues").path)

        /** LTW makes the game's OpenGL from OpenGL ES 3, and libhybris's EGL has no desktop OpenGL context to give. */
        private fun ltw(folder: File, paths: Paths) = throughMgx11(File(folder, "libltw.so"), paths) + mapOf(
            "MGX11_ES_CONTEXT" to "1",
            "LIBGL_EGL" to File(paths.hybris, "libEGL.so.1").path)

        private fun throughMgx11(library: File, paths: Paths) = mapOf(
            "SDL_VIDEO_FORCE_EGL" to "1",
            "SDL_EGL_LIBRARY" to File(library.parentFile, "libmgx11.so").path,
            "SDL_OPENGL_LIBRARY" to library.path,
            "MG_LIBRARY" to library.path,
            "MG_EGL_LIBRARY" to File(paths.hybris, "libEGL.so.1").path,
            "MG_GLES_LIBRARY" to File(paths.hybris, "libGLESv2.so.2").path,
            // libhybris's EGL draws offscreen only.
            "EGL_PLATFORM" to "null")
    }
}

class TextureWay(val saved: String, val environment: Map<String, String>, val convertsWhatsMissing: Boolean) {
    companion object {
        const val DRIVER = "driver"
        /**
         * Unpacked, the textures take about five times the room: a Mali-G52 with 3.7 GB ran out of memory loading the
         * base game.
         */
        const val LAYER = "layer"
        /**
         * The layer turns itself off on Vulkan 1.4, whose descriptor commands it doesn't handle yet, and PanVK-kbase
         * on a Mali-G615 is 1.4. The phone's own driver doesn't read MESA_VK_VERSION_OVERRIDE.
         */
        const val LAYER_VULKAN_13 = "layer at Vulkan 1.3"

        val AS_IT_IS = TextureWay(DRIVER, emptyMap(), convertsWhatsMissing = false)
    }
}
