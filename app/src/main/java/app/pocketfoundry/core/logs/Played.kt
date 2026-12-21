package app.pocketfoundry.core.logs

import app.pocketfoundry.core.controller.Input
import app.pocketfoundry.core.controller.InputUse
import app.pocketfoundry.core.controller.SavedLayout.Snapshot
import app.pocketfoundry.core.controller.SavedLayout.SnapshotControl
import app.pocketfoundry.core.drivers.SpeedTest
import app.pocketfoundry.core.logs.GameResults.Outcome
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.Settings.SpriteQuality
import app.pocketfoundry.core.system.Settings.Touch
import app.pocketfoundry.core.system.jsonOrNull
import app.pocketfoundry.core.system.objects
import app.pocketfoundry.core.system.strings
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal class Played(
    val outcome: Outcome,
    val ending: String?,
    val driver: String,
    val driverVersion: String,
    val choice: DriverChoice?,
    val drivers: List<TriedDriver>,
    val gpu: String,
    val factorio: String,
    val setup: Setup,
    drawn: List<Float>,
    val android: String,
    val controls: Controls,
    val layout: JSONObject?,
    val used: JSONObject?,
    val beta: Boolean = false,
    val more: JSONObject? = null,
) {
    private val sorted = drawn.sorted()
    val fps = percentile(sorted, 0.5)
    val fpsLow = percentile(sorted, 0.1)
    val minutesDrawn = (sorted.size * FrameRateSampler.EVERY_MS / 60_000.0 * 10).roundToInt() / 10.0

    val group get() = "$driver (${outcome.words}): $gpu"

    /** Grafana reads these keys. */
    fun toJson(): JSONObject = JSONObject()
        .put("outcome", outcome.words)
        .put("ending", ending.orEmpty())
        .put("driver", driver)
        .put("driverVersion", driverVersion)
        .put("beta", beta)
        .put("chosenBy", choice?.chosenBy.orEmpty())
        .put("chosenWhy", choice?.words.orEmpty())
        .put("drivers", JSONArray(drivers.map { it.toJson() }))
        .put("gpu", gpu)
        .put("factorio", factorio)
        .put("resolution", setup.resolution)
        .put("frameRate", setup.frameRate)
        .put("sprites", setup.sprites.id)
        .put("graphics", if (setup.lightGraphics) "light" else "full")
        .put("fastCpu", setup.keepCoresAwake)
        .put("fps", fps)
        .put("fpsLow", fpsLow)
        .put("minutesDrawn", minutesDrawn)
        .put("android", android)
        .put("controls", controls.mode)
        .put("touch", controls.touch)
        .put("layout", layout ?: JSONObject.NULL)
        .put("connected", controls.connected)
        .put("used", used ?: JSONObject.NULL)
        .putOpt("more", more)

    fun details(): String {
        val lines = listOfNotNull(
            ending,
            "FPS $fps (lowest tenth $fpsLow) over $minutesDrawn minutes drawn".takeIf { sorted.isNotEmpty() },
            choice?.line(),
            controls.line(),
            controls.connected.takeIf { it.length() > 0 }?.let(::connectedWords),
            used?.let { "Played with: " + InputUse.words(it) },
        ) + drivers.map { it.line() } + layout?.let(::layoutLines).orEmpty()
        return lines.joinToString("\n")
    }

    companion object {
        internal fun percentile(sorted: List<Float>, share: Double): Int =
            if (sorted.isEmpty()) 0 else sorted[((sorted.size - 1) * share).roundToInt()].roundToInt()

        internal fun connectedWords(connected: JSONArray) = "Connected: " +
            connected.objects().joinToString(" · ") { d ->
                d.optString("name") + ", " + d.optString("kinds") + if (d.optBoolean("external", true)) "" else ", built in"
            }

        internal fun layoutLines(layout: JSONObject): List<String> {
            val sets = layout.optJSONObject(Snapshot.SETS)
            val each = if (sets == null) listOf(null to layout)
                       else sets.keys().asSequence().map { it to sets.getJSONObject(it) }.toList()
            val gestures = layout.optJSONObject(Snapshot.GESTURES)?.let(::gesturesLine)
            return listOf(layoutHead(layout)) + each.flatMap { (key, set) -> setLines(key, set) } + listOfNotNull(gestures)
        }

        private fun layoutHead(layout: JSONObject): String {
            val screen = layout.optJSONArray(Snapshot.SCREEN)
            val opacity = (layout.optDouble(Snapshot.OPACITY, 1.0) * 100).roundToInt()
            val hidden = if (layout.optBoolean(Snapshot.HIDDEN)) ", hidden" else ""
            return "Layout on ${screen?.optInt(0)}x${screen?.optInt(1)} px, opacity $opacity%$hidden" +
                " (x, y of the frame, size of its height; middle and size in px):"
        }

        private fun setLines(key: String?, set: JSONObject): List<String> {
            val controls = set.optJSONArray(Snapshot.CONTROLS) ?: JSONArray()
            val removed = set.optJSONArray(Snapshot.REMOVED)?.strings().orEmpty()
            return listOfNotNull(key?.let { "Set ${set.optString(Snapshot.TITLE, it)}:" }) +
                controls.objects().map(::buttonLine) +
                listOfNotNull(removed.takeIf { it.isNotEmpty() }?.let { "  removed: " + it.joinToString(", ") })
        }

        private fun gesturesLine(gestures: JSONObject) = "Gestures: " +
            gestures.keys().asSequence().joinToString(" · ") { "$it ${gestures.optString(it).ifEmpty { "nothing" }}" }

        private fun buttonLine(c: JSONObject): String {
            val px = c.optJSONArray(SnapshotControl.PX)
            val place = if (px != null) " · ${px.optInt(0)},${px.optInt(1)} ${px.optInt(2)}x${px.optInt(3)} px"
                        else " · in ${c.optString(SnapshotControl.DRAWER)}"
            val extra = listOfNotNull(
                c.optString(SnapshotControl.SENDS).takeIf { it.isNotEmpty() }?.let { "sends $it" },
                c.optString(SnapshotControl.SHOWS).takeIf { it.isNotEmpty() }?.let { "brings $it" },
                "latched".takeIf { c.optBoolean(SnapshotControl.LATCH) },
                c.optInt(SnapshotControl.LONG_PRESS_MS).takeIf { it > 0 }?.let { "long press $it ms" },
            )
            val units = c.optDouble(SnapshotControl.UNITS, 1.0).takeIf { it != 1.0 }?.let { ", $it keys wide" }.orEmpty()
            return "  ${c.optString(SnapshotControl.ID)}: ${c.optDouble(SnapshotControl.X)}, " +
                "${c.optDouble(SnapshotControl.Y)}, size ${c.optDouble(SnapshotControl.SIZE)}$units$place" +
                extra.joinToString("") { " · $it" }
        }
    }
}

internal class TriedDriver(val name: String, val version: String, val check: String?,
                           val speed: List<SpeedTest.Measured>, val lastGame: String?) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("version", version).put("check", check.orEmpty())
        .put("speed", SpeedTest.toJson(speed))
        .put("speedMs", speed.maxByOrNull { it.pixels }?.ms ?: JSONObject.NULL)
        .put("lastGame", lastGame.orEmpty())

    fun line() = "$name: " + listOfNotNull(
        check ?: "not checked",
        speed.takeIf { it.isNotEmpty() }?.let { "speed test " + SpeedTest.summary(it) },
        lastGame?.let { "last game $it" },
    ).joinToString(" · ")
}

internal class DriverChoice(val driver: String, val byPlayer: Boolean, val words: String) {
    val chosenBy get() = if (byPlayer) "player" else "app"

    fun line() = if (byPlayer) "Driver: the player's pick" else "Driver: the app's pick, $words"

    fun toJson(): JSONObject = JSONObject().put("driver", driver).put("byPlayer", byPlayer).put("words", words)

    companion object {
        fun fromJson(text: String): DriverChoice? = jsonOrNull(text)?.let {
            DriverChoice(it.optString("driver"), it.optBoolean("byPlayer"), it.optString("words"))
        }
    }
}

/** A game's end can lower the sprites, or move the driver and its graphics, before its results are sent. */
internal class Setup(val resolution: String, val frameRate: Int, val sprites: SpriteQuality, val lightGraphics: Boolean,
                     val keepCoresAwake: Boolean) {
    fun toJson(): JSONObject = JSONObject().put("resolution", resolution).put("frameRate", frameRate)
        .put("sprites", sprites.id).put("lightGraphics", lightGraphics).put("keepCoresAwake", keepCoresAwake)

    companion object {
        fun fromJson(text: String?): Setup? = jsonOrNull(text)?.let {
            Setup(it.optString("resolution"), it.optInt("frameRate"),
                  Settings.choiceOf(it.optString("sprites"), SpriteQuality.HIGH), it.optBoolean("lightGraphics"),
                  it.optBoolean("keepCoresAwake"))
        }
    }
}

internal class Controls(val input: Input?, val mode: String, val touch: String, val connected: JSONArray) {
    fun line() = mode.takeIf { it.isNotEmpty() }?.let { "Controls: $it, touch $touch" }

    fun toJson(): JSONObject =
        JSONObject().put("input", input?.name).put("mode", mode).put("touch", touch).put("connected", connected)

    companion object {
        fun of(input: Input, touch: Touch, connected: JSONArray) = Controls(input, modeWords(input), touch.id, connected)

        fun fromJson(text: String?): Controls {
            val json = jsonOrNull(text) ?: JSONObject()
            return Controls(Input.entries.firstOrNull { it.name == json.optString("input") }, json.optString("mode"),
                            json.optString("touch"), json.optJSONArray("connected") ?: JSONArray())
        }

        internal fun modeWords(input: Input) = when (input) {
            Input.PAD -> "pad"
            Input.KEYS -> "mouse & keys"
            Input.KEYBOARD -> "keyboard"
        }
    }
}
