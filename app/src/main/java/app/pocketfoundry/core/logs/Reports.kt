package app.pocketfoundry.core.logs

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import app.pocketfoundry.core.system.Http
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.WEBSITE
import org.json.JSONObject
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

    private const val ID = "reportsId"
}
