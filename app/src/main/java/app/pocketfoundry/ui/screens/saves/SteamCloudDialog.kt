package app.pocketfoundry.ui.screens.saves

import android.os.Build
import android.text.InputFilter
import android.text.InputType
import android.text.format.DateFormat
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.widget.doAfterTextChanged
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.steam.CloudSave
import app.pocketfoundry.core.steam.CloudSync
import app.pocketfoundry.core.steam.SteamConnection
import app.pocketfoundry.core.steam.SteamGuard
import app.pocketfoundry.core.steam.SteamOffline
import app.pocketfoundry.core.steam.SteamRefused
import app.pocketfoundry.core.steam.SteamState
import app.pocketfoundry.core.system.Cancel
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.background
import app.pocketfoundry.core.system.mainHandler
import app.pocketfoundry.ui.kit.Arrow
import app.pocketfoundry.ui.kit.BUTTON_HEIGHT
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Frame
import app.pocketfoundry.ui.kit.Progress
import app.pocketfoundry.ui.kit.SMALL_HEIGHT
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.capped
import app.pocketfoundry.ui.kit.column
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.pad
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.shown
import app.pocketfoundry.ui.kit.stack
import app.pocketfoundry.ui.kit.textField
import app.pocketfoundry.ui.kit.withNote
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

/** Factorio on the PC keeps its saves in Steam Cloud: this brings the newer ones to the phone. */
class SteamCloudDialog(private val launcher: LauncherActivity) {
    private val host = launcher.host
    private val state = SteamState.of(launcher)
    private val saves = Paths(launcher).saves

    private val lead = label(launcher, "", 15f, Factorio.MUTED)
    private val name = field("Steam account name").apply {
        setAutofillHints(View.AUTOFILL_HINT_USERNAME)
        imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
    }
    private val password = field("Password").apply {
        // A password's input type brings a monospace font with it.
        val font = typeface
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        typeface = font
        setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
    }
    private val code = field("Code", 22f).apply {
        gravity = Gravity.CENTER
        // Setting the input type changes the font too.
        val font = typeface
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        typeface = font
        // Spaced out, the hint would read "C o d e".
        doAfterTextChanged { letterSpacing = if (it.isNullOrEmpty()) 0f else 0.3f }
        filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(8))
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
    }
    private val form = column(launcher, gap = 8) {
        add(boxed(name))
        add(boxed(password))
    }
    private val codeBox = boxed(code)
    private val progress = Progress(launcher)
    private val headline = label(launcher, "", 17f, Factorio.TEXT, 600)
    private val note = label(launcher, "", 14f, Factorio.MUTED)

    private val account = label(launcher, "", 14f, Factorio.MUTED).capped(1)
    private val signOut = button(launcher, "Sign out", size = 14f) { signOut() }
    private val accountBar = row(launcher) {
        add(account, end = 10)
        add(signOut, height = SMALL_HEIGHT)
    }
    private val signIn = button(launcher, "Sign in", Tone.GREEN, Arrow.RIGHT) { signIn() }
    private val retry = button(launcher, "Try again", Tone.GREEN, Arrow.RIGHT) { sync() }

    @Volatile private var connection: SteamConnection? = null
    private var cancel: Cancel? = null
    private var codeAsked: CompletableFuture<String>? = null

    init {
        // The keyboard covers Sign in.
        for (field in listOf(password, code)) field.setOnEditorActionListener { _, _, _ -> signIn(); true }
    }

    fun show() {
        host.show("Steam Cloud", 520, "Close", signIn, retry, titleEnd = accountBar, onDismiss = ::stop) {
            add(lead)
            add(form)
            add(codeBox)
            add(progress.view)
            add(headline)
            add(note)
        }
        if (state.account == null) showSignIn() else sync()
    }

    private fun only(vararg views: View) {
        for (view in listOf(lead, form, codeBox, progress.view, headline, note, accountBar, signIn, retry)) view.shown = view in views
    }

    private fun note(text: String, error: Boolean = false) {
        note.text = text
        note.setTextColor(if (error) Factorio.ERROR else Factorio.MUTED)
        note.shown = true
    }

    private fun showSignIn(error: String? = null) {
        only(form, note, signIn)
        for (view in listOf(name, password, signIn)) view.isEnabled = true
        password.setText("")
        signIn.text = "Sign in"
        note(error ?: "Your password goes only to Steam.", error != null)
    }

    private fun signIn() {
        if (!signIn.isEnabled || !signIn.shown) return
        codeAsked?.let { asked ->
            val typed = code.text.toString().trim()
            if (typed.isEmpty()) return
            codeAsked = null
            signIn.isEnabled = false
            signIn.text = "Checking…"
            note.shown = false
            asked.complete(typed)
            return
        }
        val account = name.text.toString().trim()
        val secret = password.text.toString()
        if (account.isEmpty() || secret.isEmpty()) {
            (if (account.isEmpty()) name else password).requestFocus()
            return
        }
        for (view in listOf(name, password, signIn)) view.isEnabled = false
        signIn.text = "Signing in…"
        val guardData = state.guard(account)
        trip({ cancel ->
            SteamConnection(cancel).also { connection = it }.use { it.signIn(account, secret, guardData, guard) }
        }) { result ->
            codeAsked = null
            result.onSuccess { (signedIn, newGuard) ->
                state.account = signedIn
                newGuard?.let { state.keepGuard(signedIn.name, it) }
                state.save()
                password.setText("")
                sync()
            }.onFailure {
                Log.w(TAG, "Steam sign-in", it)
                showSignIn(when ((it as? SteamRefused)?.result?.name) {
                    "InvalidPassword" -> "Wrong account name or password."
                    "RateLimitExceeded", "AccountLoginDeniedThrottle" -> "Too many tries. Wait a few minutes, then try again."
                    "Expired", "Timeout" -> "The sign-in timed out. Try again."
                    null -> "Couldn't reach Steam. Check the connection and try again."
                    else -> "Steam didn't sign you in (${(it as SteamRefused).result.name})."
                })
            }
        }
    }

    private val guard = object : SteamGuard {
        override fun code(email: String?, wrong: Boolean): CompletableFuture<String> {
            val asked = CompletableFuture<String>()
            mainHandler.post {
                codeAsked = asked
                only(lead, codeBox, signIn)
                lead.text = if (email == null) "Type the code from the Steam app." else "Type the code Steam emailed to $email."
                code.setText("")
                signIn.text = "Continue"
                signIn.isEnabled = true
                if (wrong) note("That code didn't work. Type the newest one.", error = true)
                code.requestFocus()
                launcher.getSystemService(InputMethodManager::class.java)?.showSoftInput(code, 0)
            }
            return asked
        }

        override fun approveInApp() {
            mainHandler.post {
                only(progress.view)
                progress.busy("Approve the sign-in in the Steam app")
            }
        }
    }

    private fun sync() {
        val account = state.account ?: return showSignIn()
        only(accountBar, progress.view)
        this.account.text = account.name
        signOut.isEnabled = false
        progress.busy("Connecting to Steam")
        val onProgress = { text: String, done: Float? ->
            mainHandler.post { if (done == null) progress.busy(text) else progress.show(text, done) }
            Unit
        }
        trip({ cancel ->
            SteamConnection(cancel).also { connection = it }.use { steam ->
                state.account = steam.logOn(account, state.loginId)
                state.save()
                CloudSync(steam, state, saves, cancel).run({ save, file -> pick(save, file, cancel).get() }, onProgress)
            }
        }) { done ->
            signOut.isEnabled = true
            done.onSuccess(::showOutcome).onFailure {
                Log.w(TAG, "Steam Cloud sync", it)
                if (it is SteamRefused && it.again) {
                    state.account = null
                    state.save()
                    showSignIn("Steam signed this phone out. Sign in again.")
                } else {
                    only(accountBar, note, retry)
                    val message = (it as? IOException)?.takeUnless(::offline)?.message
                    note(message ?: "Couldn't reach Steam. Check the connection.", error = true)
                }
            }
        }
    }

    private fun offline(e: IOException) = e is SteamOffline || e is SocketException || e is SocketTimeoutException ||
        e is UnknownHostException || e is SSLException

    private fun <T> trip(work: (Cancel) -> T, onDone: (Result<T>) -> Unit) {
        val cancel = Cancel()
        if (!running.compareAndSet(null, cancel)) {
            only(note, retry)
            note("Steam Cloud is still stopping. Try again in a moment.", error = true)
            return
        }
        this.cancel = cancel
        background("steam", {
            try {
                work(cancel)
            } finally {
                connection = null
                running.set(null)
            }
        }) { result ->
            if (cancel.asked || !host.isOpen) return@background
            this.cancel = null
            onDone(result)
        }
    }

    /** One line for what moved, one for what waits: the saves list shows the rest. */
    private fun showOutcome(result: CloudSync.Result) {
        only(accountBar, headline)
        val got = names(result.got)
        val sent = names(result.sent)
        headline.text = when {
            got != null && sent != null -> "Got $got from Steam, sent $sent."
            got != null -> "Got $got from Steam."
            sent != null -> "Sent $sent to Steam."
            else -> "Up to date."
        }
        when {
            result.later.isNotEmpty() -> note("Left for later: ${names(result.later)}.")
            got == null && sent == null -> note("Just played on the PC? Quit Factorio there first.")
        }
    }

    private fun names(titles: List<String>) = when {
        titles.isEmpty() -> null
        titles.size > 3 -> "${titles.size} saves"
        titles.size == 1 -> titles[0]
        else -> titles.dropLast(1).joinToString(", ") + " and " + titles.last()
    }

    /** Both sides changed since the last sync: the player says which one is the game to go on with. */
    private fun pick(save: CloudSave, file: File, cancel: Cancel): CompletableFuture<CloudSync.Pick> {
        val picked = CompletableFuture<CloudSync.Pick>()
        mainHandler.post {
            if (cancel.asked) {
                picked.complete(CloudSync.Pick.LATER)
                return@post
            }
            val phone = file.lastModified()
            fun side(where: String, time: Long, newer: Boolean, pick: CloudSync.Pick) =
                button(launcher, withNote(where, saved(time)), if (newer) Tone.GREEN else Tone.GREY) {
                    picked.complete(pick)
                    host.close()
                }
            host.show("Which ${save.title} to keep?", 560, "Later", onDismiss = { picked.complete(CloudSync.Pick.LATER) }) {
                add(row(launcher) {
                    add(side("This phone", phone, phone >= save.time, CloudSync.Pick.PHONE), width = 0, height = BUTTON_HEIGHT, weight = 1f)
                    add(side("Steam", save.time, save.time > phone, CloudSync.Pick.STEAM), width = 0, height = BUTTON_HEIGHT, weight = 1f, start = 8)
                })
            }
        }
        return picked
    }

    private fun saved(time: Long): String {
        val day = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
        val today = LocalDate.now()
        val clock = DateFormat.getTimeFormat(launcher).format(time)
        return when {
            day == today -> "Today, $clock"
            day == today.minusDays(1) -> "Yesterday, $clock"
            day.year == today.year -> "${day.format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()))}, $clock"
            else -> day.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()))
        }
    }

    /** Steam cancels the token too: a copy of it elsewhere stops working. */
    private fun signOut() {
        val account = state.account ?: return showSignIn()
        stop()
        only(accountBar, progress.view)
        signOut.isEnabled = false
        progress.busy("Signing out")
        trip({ cancel ->
            try {
                SteamConnection(cancel).also { connection = it }.use { it.revoke(account, state.loginId) }
            } finally {
                state.signOut()
            }
        }) { result ->
            name.setText("")
            showSignIn()
            val revoked = result.isSuccess || (result.exceptionOrNull() as? SteamRefused)?.again == true
            if (revoked) note("Signed out.")
            else {
                Log.w(TAG, "Steam sign-out", result.exceptionOrNull())
                note("Signed out here, but Steam was offline: remove \"Pocket Foundry on ${Build.MODEL}\" " +
                     "from Steam's authorized devices.", error = true)
            }
        }
    }

    private fun stop() {
        codeAsked?.cancel(true)
        codeAsked = null
        cancel?.ask()
        cancel = null
        connection?.close()
    }

    private fun field(hint: String, size: Float = 16f) = textField(launcher, hint, size).apply {
        typeface = Factorio.font(launcher, 400)
        pad(horizontal = 10, vertical = 0)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
    }

    private fun boxed(field: EditText): LinearLayout = stack(launcher, Frame.DEEP) { add(field, height = BUTTON_HEIGHT - 8) }

    private companion object {
        val running = AtomicReference<Cancel?>()
    }
}
