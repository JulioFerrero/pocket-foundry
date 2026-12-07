package app.pocketfoundry.ui.screens.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.StyleSpan
import android.util.Log
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.net.toUri
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Gpu
import app.pocketfoundry.core.game.GameEnding
import app.pocketfoundry.core.game.Session
import app.pocketfoundry.core.logs.Phone
import app.pocketfoundry.core.logs.Reports
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.REPOSITORY
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.appVersion
import app.pocketfoundry.core.system.background
import app.pocketfoundry.core.system.mainHandler
import app.pocketfoundry.ui.kit.DialogHost
import app.pocketfoundry.ui.kit.FButton
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Frame
import app.pocketfoundry.ui.kit.FullScreenActivity
import app.pocketfoundry.ui.kit.MATCH
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.browser
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.buttonBar
import app.pocketfoundry.ui.kit.copy
import app.pocketfoundry.ui.kit.dpi
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.link
import app.pocketfoundry.ui.kit.onBack
import app.pocketfoundry.ui.kit.pad
import app.pocketfoundry.ui.kit.padForCutout
import app.pocketfoundry.ui.kit.panel
import app.pocketfoundry.ui.kit.stack
import app.pocketfoundry.ui.kit.textField
import kotlin.concurrent.thread

class LogActivity : FullScreenActivity() {
    private val paths by lazy { Paths(this) }
    private val text by lazy {
        TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(TEXT)
            setLineSpacing(0f, 1.15f)
            setTextIsSelectable(true)
            pad(12)
        }
    }
    private val scroll by lazy { ScrollView(this).apply { addView(text) } }
    private val phone by lazy { Reports.phone(this) }
    private var shown = ""
    private var reading = false
    private val refresh: Runnable = Runnable {
        load()
        mainHandler.postDelayed(refresh, 2000)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lateinit var copy: FButton
        val copied = Runnable { copy.text = "Copy" }
        copy = button(this, "Copy", size = 15f) {
            copy(LOGS_COPIED, shown)
            toLogcat(shown)
            copy.text = "Copied"
            mainHandler.removeCallbacks(copied)
            mainHandler.postDelayed(copied, 2000)
        }.apply { minWidth = dpi(110) }
        val report = button(this, "Report", size = 15f, onClick = ::report).apply { minWidth = dpi(110) }
        val panel = panel(this, "Logs") {
            add(stack(context, Frame.DEEP) { add(scroll, MATCH, MATCH) }, height = 0, weight = 1f)
            add(buttonBar(context, "Back", ::finish, report, copy))
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Factorio.BODY)
            padForCutout()
            add(panel, start = 24, top = 24, end = 24, bottom = 24)
        })
        onBack(::closeDialog)
    }

    override fun onResume() {
        super.onResume()
        mainHandler.post(refresh)
        // Back from the browser, the Logs resume.
        if (intent.getBooleanExtra(REPORT, false)) {
            intent.removeExtra(REPORT)
            mainHandler.post(::report)
        }
    }

    private val lastGame: String?
        get() = Session.lastGame?.let { GameEnding.describe(this, it) }

    private val host by lazy { DialogHost(this) {} }

    private fun report() {
        load()
        val what = textField(this, "What happened, in a few words", lines = 3).apply { setText(lastGame.orEmpty()) }
        val contact = textField(this, "Email or GitHub name, if you'd like an answer (optional)")
        val status = label(this, "", 13f, Factorio.MUTED)
        val github = button(this, "GitHub") {
            host.close()
            reportOnGitHub()
        }
        lateinit var send: FButton
        send = button(this, "Send", Tone.GREEN) {
            send.isEnabled = false
            status.text = "Sending…"
            val played = ScreenLog.driver ?: Drivers.chosen(this)
            val driver = Drivers.name(this, played)
            val gpu = Gpu.name ?: "GPU unknown"
            val ending = lastGame
            val head = phone
            val comment = what.text.toString().trim()
            val reply = contact.text.toString().trim()
            background("report", { Reports.send(this, driver, gpu, ending, comment, reply, head + Reports.whole(paths)) }) { sent ->
                sent.onSuccess { id ->
                    host.close()
                    host.show("Report sent", 420, "Close") {
                        add(label(context, "It's number ${id.take(8)}. If you also open an issue on GitHub, " +
                                           "mention it there.", 15f))
                    }
                }.onFailure {
                    status.text = "Couldn't send it: ${it.message}. Check the connection and try again."
                    send.isEnabled = true
                }
            }
        }
        host.show("Send a report", 480, "Cancel", github, send) {
            add(label(context, "Sends these logs, whole, and what you write here to Pocket Foundry's developer. " +
                               "Nothing is sent until you tap Send.", 14f))
            add(link(context, "Privacy", Reports.PRIVACY))
            add(stack(context, Frame.DEEP) { add(what) })
            add(stack(context, Frame.DEEP) { add(contact) })
            add(status)
        }
    }

    private fun reportOnGitHub() = background("report", { phone + Reports.excerpts(paths) }) { result ->
        val logs = result.getOrNull() ?: shown
        val model = Phone.label
        val what = lastGame
        val form = "https://github.com/$REPOSITORY/issues/new".toUri().buildUpon()
            .appendQueryParameter("template", "1-bug.yml")
            .appendQueryParameter("title", listOfNotNull("$model, ${Gpu.name ?: "GPU unknown"}", what).joinToString(": "))
            .appendQueryParameter("phone", model)
            .appendQueryParameter("version", appVersion())
            .apply { if (what != null) appendQueryParameter("what", what) }
        val room = ISSUE_LINK - form.build().toString().length - "&logs=".length
        val url = form.appendQueryParameter("logs", Reports.forIssue(logs, room)).build()
        copy(LOGS_COPIED, logs)
        try {
            // GitHub's app takes github.com links and opens a bare issue, without the form's fields (#115, #117).
            startActivity(Intent(Intent.ACTION_VIEW, url).apply { browser()?.let(::setPackage) })
            Toast.makeText(this, "The Logs are copied too, if the report's Logs box is empty.", Toast.LENGTH_LONG)
                .show()
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "No browser to open the report in. The Logs are copied.", Toast.LENGTH_LONG).show()
        }
    }

    private fun closeDialog(): Boolean {
        if (!host.isOpen) return false
        host.close()
        return true
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(refresh)
    }

    private fun load() {
        if (reading) return
        reading = true
        background("logs", { phone + Reports.excerpts(paths) }) { result ->
            reading = false
            val raw = result.getOrNull()
            if (raw == null || raw == shown || isDestroyed) return@background
            val atBottom = !scroll.canScrollVertically(1)
            shown = raw
            text.text = colorize(raw)
            if (atBottom) scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    /**
     * A phone in a cloud lab's clipboard doesn't reach the tester's; its log panel shows Android's log, and copies.
     * Logcat cuts entries at about 4 KB, and drops lines that come faster than a few hundred a second.
     */
    private fun toLogcat(text: String) = thread {
        text.lines().flatMap { it.chunked(LOGCAT_PIECE).ifEmpty { listOf("") } }.forEachIndexed { i, line ->
            if (i > 0 && i % LOGCAT_BURST == 0) Thread.sleep(LOGCAT_PAUSE_MS)
            Log.i(TAG, line)
        }
    }

    private fun colorize(raw: String): CharSequence {
        val out = SpannableStringBuilder()
        for (line in raw.lines()) {
            val start = out.length
            val end = start + line.length
            val stamp = TIMESTAMP.find(line)
            out.append(line).append('\n')
            fun span(what: Any, to: Int = end) = out.setSpan(what, start, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            when {
                line.startsWith("── ") -> {
                    span(ForegroundColorSpan(Factorio.HEADING))
                    span(StyleSpan(Typeface.BOLD))
                }
                LOOKUP.matches(line) -> span(ForegroundColorSpan(DIM))
                ERROR.containsMatchIn(line) -> span(ForegroundColorSpan(RED))
                WARNING.containsMatchIn(line) -> span(ForegroundColorSpan(AMBER))
                stamp != null -> span(ForegroundColorSpan(DIM), start + stamp.range.last + 1)
            }
            if (stamp != null) span(LeadingMarginSpan.Standard(0, text.paint.measureText(stamp.value).toInt()), end + 1)
        }
        return out
    }

    companion object {
        fun open(context: Context, report: Boolean = false) =
            context.startActivity(Intent(context, LogActivity::class.java).putExtra(REPORT, report))

        private const val REPORT = "report"
        private const val LOGS_COPIED = "Pocket Foundry logs"
        /** GitHub answered 500 from 7,000 characters. */
        private const val ISSUE_LINK = 6000
        private const val LOGCAT_PIECE = 3000
        private const val LOGCAT_BURST = 100
        private const val LOGCAT_PAUSE_MS = 250L
        /** libhybris's linker looks for a library in one of Android's namespaces before the one that has it. */
        private val LOOKUP = Regex("""library "[^"]+" not found""")
        private val TEXT = Color.rgb(0xD5, 0xD9, 0xE0)
        private val DIM = Color.rgb(0x7A, 0x78, 0x76)
        private val AMBER = Color.rgb(0xE6, 0xB4, 0x50)
        private val RED = Color.rgb(0xFF, 0x6B, 0x6B)
        private val TIMESTAMP = Regex("""^\s*\d+\.\d+ """)
        private val WARNING = Regex("[Ww]arning")
        private val ERROR = Regex("""\b(Error|error|ERROR|FATAL|Failed|failed|cannot|Couldn't)\b""")
    }
}
