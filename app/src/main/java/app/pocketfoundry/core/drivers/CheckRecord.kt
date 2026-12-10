package app.pocketfoundry.core.drivers

import org.json.JSONObject

data class CheckRecord(
    val version: String,
    val speedOnly: Boolean = false,
    val off: List<String> = emptyList(),
    val failed: Boolean = false,
    val noOpenGL: Boolean = false,
    val wrong: Boolean = false,
    val drewNothing: Boolean = false,
    val why: String = "",
    val timelines: Boolean = false,
    val openGL33: Boolean = false,
    val formats: String = "",
    val tried: String = "",
    val textures: String = "",
    val cache: Boolean = true,
    val gpuCompression: Boolean? = null,
    val atlasMb: Int = 0,
    val atlasOf: Int = 0,
    val swReadback: String? = null,
    val tiler: String? = null,
    val tilerLost: Boolean = false,
    val speed: List<SpeedTest.Measured>? = null,
    val memoryMb: Int = 0,
    val availableMb: Int = 0,
    val faults: Faults? = null,
) {
    data class Faults(val count: Int, val first: String)

    val passed get() = !failed && !wrong && textures != NO_WAY && faults == null

    val gpuCompresses get() = gpuCompression == true

    val textureCost get() = if (atlasMb > 0 && atlasOf > 0) atlasMb.toDouble() / atlasOf else 1.0

    val freeMb get() = availableMb.takeIf { it > 0 }

    val brief: String get() = when {
        faults != null -> "GPU faults"
        speedOnly && drewNothing -> "Drew nothing"
        speedOnly && failed -> "Crashed"
        speedOnly -> "Speed tested"
        noOpenGL -> "No OpenGL"
        failed -> "Couldn't draw"
        wrong -> "Wrong picture"
        textures == NO_WAY -> "Textures don't stay compressed"
        else -> listOfNotNull(
            "Passed",
            off.size.takeIf { it > 0 }?.let { if (it == 1) "1 feature off" else "$it features off" },
            "fast start off".takeIf { !cache },
        ).joinToString(" · ")
    }

    val summary: String get() {
        faults?.let { return "the GPU faulted while it drew, ${it.count} times: ${it.first}" }
        if (speedOnly) return why.takeIf { failed } ?: "only the speed test: the check's program can't reach it"
        val drew = passed || textures == NO_WAY
        val found = listOfNotNull(
            "Zink got no OpenGL from the driver".takeIf { noOpenGL },
            "the test couldn't draw".takeIf { failed && !noOpenGL },
            "the test picture is wrong whatever is off".takeIf { wrong },
            why.takeIf { it.isNotEmpty() }?.let { "first try: $it" },
            "OpenGL 3.3 asked for".takeIf { openGL33 },
            "timeline semaphores from Khronos's layer".takeIf { timelines },
            off.takeIf { it.isNotEmpty() }?.let { it.joinToString(", ") + " off" },
            "the game's textures don't stay compressed any way ($tried)".takeIf { textures == NO_WAY },
            "textures through the compat layer".takeIf { textures == TextureWay.LAYER },
            "textures through the compat layer, Vulkan 1.3 asked for"
                .takeIf { textures == TextureWay.LAYER_VULKAN_13 },
            "fast start off: the atlases come back wrong".takeIf { drew && !cache },
            swReadback?.let { "frames read back through ${if (it == "1") "cached" else "uncached"} memory" },
            "the CPU compresses: copied blocks read wrong".takeIf { passed && gpuCompression == false },
            tiler?.let {
                "a frame of icon uploads keeps the GPU with incremental rendering ${if (it == "0") "off" else "on"}"
            },
            "a frame of icon uploads loses the GPU with incremental rendering on and off".takeIf { tilerLost },
        )
        val measured = listOfNotNull(
            formats.takeIf { it.isNotEmpty() },
            memoryMb.takeIf { it > 0 }?.let { "GPU memory $it MB, $availableMb free" },
        )
        return (found.ifEmpty { listOf("the test picture is right") } + measured).joinToString(" · ")
    }

    fun toJson(): JSONObject = JSONObject()
        .put("version", version)
        .put("speedOnly", speedOnly)
        .put("off", off.joinToString(","))
        .put("failed", failed)
        .put("noOpenGL", noOpenGL)
        .put("wrong", wrong)
        .put("drewNothing", drewNothing)
        .put("why", why)
        .put("timelines", timelines)
        .put("openGL33", openGL33)
        .put("formats", formats)
        .put("tried", tried)
        .put("textures", textures)
        .put("cache", cache)
        .putOpt("gpuCompression", gpuCompression)
        .put("atlasMb", atlasMb)
        .put("atlasOf", atlasOf)
        .putOpt("swReadback", swReadback)
        .putOpt("tiler", tiler)
        .put("tilerLost", tilerLost)
        .putOpt("speed", speed?.let(SpeedTest::toJson))
        .put("memory", memoryMb)
        .put("available", availableMb)
        .putOpt("faults", faults?.let { JSONObject().put("count", it.count).put("first", it.first) })

    companion object {
        const val NO_WAY = "none"

        fun fromJson(json: JSONObject) = CheckRecord(
            version = json.optString("version"),
            speedOnly = json.optBoolean("speedOnly"),
            off = json.optString("off").split(',').filter { it.isNotEmpty() },
            failed = json.optBoolean("failed"),
            noOpenGL = json.optBoolean("noOpenGL"),
            wrong = json.optBoolean("wrong"),
            drewNothing = json.optBoolean("drewNothing"),
            why = json.optString("why"),
            timelines = json.optBoolean("timelines"),
            openGL33 = json.optBoolean("openGL33"),
            formats = json.optString("formats"),
            tried = json.optString("tried"),
            textures = json.optString("textures"),
            cache = json.optBoolean("cache", true),
            gpuCompression = if (json.has("gpuCompression")) json.optBoolean("gpuCompression") else null,
            atlasMb = json.optInt("atlasMb"),
            atlasOf = json.optInt("atlasOf"),
            swReadback = json.optString("swReadback").ifEmpty { null },
            tiler = json.optString("tiler").ifEmpty { null },
            tilerLost = json.optBoolean("tilerLost"),
            speed = json.optJSONArray("speed")?.let(SpeedTest::fromJson),
            memoryMb = json.optInt("memory"),
            availableMb = json.optInt("available"),
            faults = json.optJSONObject("faults")?.let { Faults(it.optInt("count"), it.optString("first")) },
        )
    }
}
