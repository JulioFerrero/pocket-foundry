package app.pocketfoundry.core.logs

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import app.pocketfoundry.core.controller.gamepads
import app.pocketfoundry.core.controller.otherInputs
import app.pocketfoundry.core.drivers.Catalog
import app.pocketfoundry.core.drivers.DriverCheck
import app.pocketfoundry.core.drivers.DriverRecords
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Gpu
import app.pocketfoundry.core.drivers.SpeedTest
import app.pocketfoundry.core.game.GameEnding
import app.pocketfoundry.core.game.Session
import app.pocketfoundry.core.runtime.Runtime
import app.pocketfoundry.core.system.Http
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.WEBSITE
import app.pocketfoundry.core.system.appVersion
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.UUID

object Reports {
    const val PRIVACY = "$WEBSITE/privacy/"
    private const val URL = "https://reports.pocketfoundry.dev/report"
    /** An Acrarium reporter can send reports and nothing else, and every ACRA app ships its own. */
    private const val REPORTER = "QWzL85yVnZXGkfHa:gwJdaa28uZskYImi"
    private const val TIMEOUT_MS = 20_000

    fun send(context: Context, driver: String, gpu: String, ending: String?, comment: String, contact: String,
             logs: String): String = post(context, REPORTER, installation(context, ID), "$driver: $gpu",
                                          ending.orEmpty(), comment, contact,
                                          JSONObject().put("driver", driver).put("gpu", gpu)
                                              .put("ending", ending.orEmpty()), logs)

    /** Acrarium groups by the report's first line. */
    internal fun post(context: Context, reporter: String, installation: String, group: String, details: String,
                      comment: String, contact: String, custom: JSONObject, logs: String?): String {
        val id = UUID.randomUUID().toString()
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val report = JSONObject()
            .put("REPORT_ID", id)
            .put("STACK_TRACE", listOf(group, details).filter { it.isNotEmpty() }.joinToString("\n"))
            .put("USER_CRASH_DATE", date(Instant.now()))
            .put("INSTALLATION_ID", installation)
            .put("APP_VERSION_CODE", info.longVersionCode)
            .put("APP_VERSION_NAME", info.versionName)
            .put("ANDROID_VERSION", Build.VERSION.RELEASE)
            .put("PHONE_MODEL", Build.MODEL)
            .put("BRAND", Build.BRAND)
            .put("BUILD", JSONObject().put("DEVICE", Build.DEVICE).put("MANUFACTURER", Build.MANUFACTURER)
                .put("MARKETING_NAME", Phone.name))
            .put("USER_COMMENT", comment)
            .put("USER_EMAIL", contact)
            .put("IS_SILENT", false)
            .put("CUSTOM_DATA", custom)
        upload(reporter, report.toString(), logs?.let(::withoutSaveNames))
        return id
    }

    internal fun withoutSaveNames(logs: String) = SAVE.replace(logs, "\$1(save).zip")

    private val SAVE = Regex("""(/saves/)[^"\n/]*?\.zip""")

    private fun upload(reporter: String, report: String, logs: String?) {
        val authorization = mapOf("Authorization" to "Basic " + Base64.getEncoder().encodeToString(reporter.toByteArray()))
        if (logs == null) return Http.post(URL, report.toByteArray(), "application/json", authorization, TIMEOUT_MS)
        val boundary = "PocketFoundry" + UUID.randomUUID().toString().replace("-", "")
        Http.post(URL, multipart(boundary, report, logs).toByteArray(), "multipart/form-data; boundary=$boundary",
                  authorization, TIMEOUT_MS)
    }

    private fun multipart(boundary: String, report: String, logs: String) = buildString {
        append("--$boundary\r\nContent-Disposition: form-data; name=\"ACRA_REPORT\"\r\n")
        append("Content-Type: text/plain; charset=utf-8\r\n\r\n").append(report).append("\r\n")
        append("--$boundary\r\nContent-Disposition: form-data; name=\"ACRA_ATTACHMENT\"; ")
        append("filename=\"pocket-foundry-logs.txt\"\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n")
        append(logs).append("\r\n--$boundary--\r\n")
    }

    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.ROOT).withZone(ZoneOffset.UTC)

    internal fun date(time: Instant): String = DATE.format(time)

    /** An email left in a report would name results sent under its id. */
    internal fun installation(context: Context, key: String): String {
        val prefs = Settings.prefs(context)
        return prefs.getString(key, null) ?: UUID.randomUUID().toString().also { prefs.edit { putString(key, it) } }
    }

    fun phone(context: Context): String {
        // PanVK builds all report the same Mesa version.
        val played = ScreenLog.driver ?: Drivers.chosen(context)
        val driver = Drivers.find(context, played)?.let { "${it.name} (${Drivers.version(context, it)})" }
        val facts = listOfNotNull(Phone.label, "Android ${Build.VERSION.RELEASE}",
                                  Gpu.renderer ?: "GPU unknown", driver, "Pocket Foundry ${context.appVersion()}")
        val lastGame = Session.lastGame?.let { GameEnding.describe(context, it) }
        val pads = gamepads(context).joinToString(", ") { it.name + if (it.isExternal) "" else " (built in)" }
        val others = otherInputs(context).joinToString(", ")
        val options = DriverRecords(context).options(played)
        val checks = Drivers.all(context).sortedBy { it.id != played }.mapNotNull { driver ->
            DriverCheck.kept(context, driver.id)?.let { "Driver check, ${driver.name}: ${it.summary}\n" }
        }
        val speed = DriverCheck.kept(context, played)?.speed.orEmpty()
        val formats = Gpu.textureFormats.joinToString(", ").ifEmpty { "none" }
        val settings = Settings(context)
        fun onOff(on: Boolean) = if (on) "on" else "off"
        val chosen = listOf("${settings.frameRate} FPS", "sprites ${settings.spriteQuality.id}",
                            "graphics " + if (settings.lightGraphics) "light" else "full",
                            "overlay " + settings.overlayStyle.let { style ->
                                if (style == Settings.Overlay.OFF) style.id
                                else "${style.id}: " + settings.overlayStats.joinToString(" ") { it.label }
                            },
                            "pause in background ${onOff(settings.pauseInBackground)}",
                            "detailed logs ${onOff(settings.detailedLogs)}",
                            "fast start ${onOff(settings.fastStart)}",
                            "fast cores kept awake ${onOff(settings.keepCoresAwake)}")
        return "── phone ──\n" + facts.joinToString(" · ") + "\n" +
            (lastGame?.let { "Last game: $it\n" } ?: "") +
            "Settings: ${chosen.joinToString(" · ")}\n" +
            (if (pads.isNotEmpty()) "Controllers: $pads\n" else "") +
            (if (others.isNotEmpty()) "Other input devices: $others\n" else "") +
            (if (options.isNotEmpty()) "Driver options: $options\n" else "") +
            "GPU's compressed textures: $formats\n" +
            (Runtime.misplaced(context)?.let { "Runtime: $it\n" } ?: "") +
            checks.joinToString("") +
            (if (speed.isNotEmpty()) "Speed test: ${SpeedTest.summary(speed)}\n" else "") +
            "Driver list: ${Catalog.status ?: "not fetched yet"}\n"
    }

    fun excerpts(paths: Paths): String = LOGS.joinToString("\n") { excerpt ->
        val file = excerpt.log(paths)
        "── ${file.name} ──\n" + excerpt.of(file)
    }

    /**
     * The clipboard and a GitHub issue hold far less, but a driver's first error can be anywhere in a log (28,000
     * lines on a Pixel 10, #65).
     */
    fun whole(paths: Paths): String = LOGS.joinToString("\n") { excerpt ->
        val file = excerpt.log(paths)
        "── ${file.name} ──\n" + Excerpt.whole(file)
    }

    /**
     * GitHub answers 500 to a new-issue link much past 6,500 characters, and left to the clipboard the logs often
     * weren't pasted (#104). The phone's lines go whole; the logs share what's left, a short one taking all of it.
     */
    fun forIssue(logs: String, budget: Int): String {
        val sections = mutableListOf<List<String>>()
        for (line in withoutSaveNames(logs).trimEnd().lines())
            if (LOG_HEADING.matches(line) || sections.isEmpty()) sections += listOf(line)
            else sections[sections.lastIndex] = sections.last() + line
        if (sections.sumOf(::linkSize) <= budget) return sections.joinToString("\n") { it.joinToString("\n") }

        val logs = sections.drop(1)
        var left = budget - linkSize(CUT) - logs.sumOf { linkSize(it.first()) + linkSize(earlier(it.size)) }
        val phone = sections.first().fitting(left).also { left -= linkSize(it) }
        val kept = logs.toMutableList()
        logs.indices.sortedBy { linkSize(logs[it]) }.forEachIndexed { n, i ->
            val lines = logs[i].drop(1)
            val tail = lines.asReversed().fitting(left / (logs.size - n)).asReversed().also { left -= linkSize(it) }
            if (tail.size < lines.size) kept[i] = listOf(logs[i].first(), earlier(lines.size - tail.size)) + tail
        }
        return (listOf(phone) + kept).joinToString("\n") { it.joinToString("\n") } + "\n" + CUT
    }

    private fun earlier(lines: Int) = "… $lines earlier lines"

    private fun List<String>.fitting(room: Int): List<String> {
        var free = room
        return takeWhile { line -> linkSize(line).let { size -> size <= free && run { free -= size; true } } }
    }

    private fun linkSize(lines: List<String>) = lines.sumOf(::linkSize)

    /** With its line break; Android's Uri leaves a few more characters as they are than URLEncoder does. */
    private fun linkSize(line: String) = URLEncoder.encode(line, "UTF-8").replace("+", "%20").length + 3

    /** drivercheck.log has its own "── speed test" lines. */
    private val LOG_HEADING = Regex("""── \S+ ──""")
    private const val CUT = "(Cut to fit a link. Logs -> Copy has more; Logs -> Report -> Send sends them whole.)"

    /** Factorio's first lines say what it runs on, and a log full of errors can push them out. */
    private val LOGS = listOf(Excerpt(Paths::gameLog, last = 340, first = 60), Excerpt(Paths::wmLog, 20),
                              Excerpt(Paths::screenLog, 120), Excerpt(Paths::x11Log, 120),
                              Excerpt(Paths::driverCheckLog, 40))

    internal class Excerpt(val log: (Paths) -> File, private val last: Int, private val first: Int = 0) {
        private var readStamp: Pair<Long, Long>? = null
        private var excerpt = ""

        @Synchronized
        fun of(file: File): String {
            empty(file)?.let {
                readStamp = null
                return it
            }
            val stamp = file.length() to file.lastModified()
            if (stamp != readStamp) {
                excerpt = read(file)
                readStamp = stamp
            }
            return excerpt
        }

        private fun read(file: File): String {
            val head = ArrayList<String>(first)
            val tail = ArrayDeque<String>(last + 1)
            var count = 0
            file.useLines { lines ->
                for (line in lines) {
                    count++
                    if (head.size < first) head += line
                    else {
                        tail.addLast(line)
                        if (tail.size > last) tail.removeFirst()
                    }
                }
            }
            val between = count - head.size - tail.size
            val marker = if (between > 0) listOf("… $between lines: Report sends them all …") else emptyList()
            return (head + marker + tail).joinToString("\n")
        }

        companion object {
            fun whole(file: File): String = empty(file) ?: file.readText().trimEnd()

            fun empty(file: File): String? = when {
                !file.exists() -> "(none yet)"
                file.length() == 0L -> "(empty)"
                else -> null
            }
        }
    }

    private const val ID = "reportsId"
}
