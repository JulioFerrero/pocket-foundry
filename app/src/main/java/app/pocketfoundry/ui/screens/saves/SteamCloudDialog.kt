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
import app.pocketfoundry.core.steam.AchievementQueue
import app.pocketfoundry.core.steam.CloudSaves
import app.pocketfoundry.core.steam.CloudSync
import app.pocketfoundry.core.steam.SteamAchievementBridge
import app.pocketfoundry.core.steam.SteamConnection
import app.pocketfoundry.core.steam.SteamGuard
import app.pocketfoundry.core.steam.SteamRefused
import app.pocketfoundry.core.steam.SteamState
import app.pocketfoundry.core.steam.SteamSync
import app.pocketfoundry.core.steam.SteamSync.Status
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
import app.pocketfoundry.ui.kit.message
import app.pocketfoundry.ui.kit.pad
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.shown
import app.pocketfoundry.ui.kit.stack
import app.pocketfoundry.ui.kit.textField
import app.pocketfoundry.ui.kit.withNote
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference

class SteamCloudDialog(private val launcher: LauncherActivity) {
    private val host = launcher.host
    private val state = SteamState.of(launcher)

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
    private val warning = label(launcher, "", 14f, Factorio.ERROR)

    private val account = label(launcher, "", 14f, Factorio.MUTED).capped(1)
    private val signOut = button(launcher, "Sign out", size = 14f) { signOut() }
    private val accountBar = row(launcher) {
        add(account, end = 10)
        add(signOut, height = SMALL_HEIGHT)
    }
    private val signIn = button(launcher, "Sign in", Tone.GREEN, Arrow.RIGHT) { signIn() }
    private val syncNow = button(launcher, "Sync now", Tone.GREEN) { SteamSync.sync(launcher, anySize = true) }
    private val syncAnyway = button(launcher, "Sync anyway", Tone.GREEN) { SteamSync.sync(launcher, anySize = true) }
    private val choose = button(launcher, "Choose", Tone.GREEN, Arrow.RIGHT) {
        (SteamSync.status as? Status.Choose)?.let { chooseNext(conflicts(it.result), emptyMap()) }
    }
    private val statusChanged: () -> Unit = { showStatus() }
    private var signingIn = false

    @Volatile private var connection: SteamConnection? = null
    private var cancel: Cancel? = null
    private var codeAsked: CompletableFuture<String>? = null

    init {
        // The keyboard covers Sign in.
        for (field in listOf(password, code)) field.setOnEditorActionListener { _, _, _ -> signIn(); true }
    }

    fun show() {
        SteamSync.addListener(statusChanged)
        host.show("Steam Cloud", 520, "Close", signIn, syncNow, syncAnyway, choose, titleEnd = accountBar, onDismiss = {
            SteamSync.removeListener(statusChanged)
            stop()
        }) {
            add(lead)
            add(form)
            add(codeBox)
            add(progress.view)
            add(headline)
            add(note)
            add(warning)
        }
        showStatus()
        SteamSync.keepSynced(launcher)
    }

    private fun only(vararg views: View) {
        for (view in listOf(lead, form, codeBox, progress.view, headline, note, warning, accountBar, signIn, syncNow, syncAnyway, choose)) {
            view.shown = view in views
        }
    }

    private fun note(text: String, error: Boolean = false) {
        note.text = text
        note.setTextColor(if (error) Factorio.ERROR else Factorio.MUTED)
        note.shown = true
    }

    private fun showSignIn(error: String? = null) {
        signingIn = false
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
        SteamAchievementBridge.cancelPending()
        for (view in listOf(name, password, signIn)) view.isEnabled = false
        signIn.text = "Signing in…"
        signingIn = true
        val queueFile = Paths(launcher).achievementsQueue
        val guardData = state.guard(account)
        trip({ cancel ->
            SteamConnection(cancel).also { connection = it }.use { it.signIn(account, secret, guardData, guard) }
        }) { result ->
            codeAsked = null
            result.onSuccess { (signedIn, newGuard) ->
                // Clear previous account's queue before state.account is published to prevent cross-account flush.
                state.signIn(signedIn, newGuard) { AchievementQueue.clear(queueFile) }
                password.setText("")
                signingIn = false
                SteamSync.signedIn(launcher)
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

    private fun showStatus() {
        if (signingIn) return
        val account = state.account
        if (account == null) {
            return showSignIn(if (SteamSync.status == Status.SignInAgain) "Steam signed this phone out. Sign in again." else null)
        }
        this.account.text = account.name
        signOut.isEnabled = true
        when (val status = SteamSync.status) {
            is Status.Working -> {
                only(accountBar, progress.view)
                if (status.done == null) progress.busy(status.text) else progress.show(status.text, status.done)
            }
            is Status.Synced -> {
                val extra = listOfNotNull(autosaveWords(status.result), achievementUnlockedWords(status.result))
                    .takeIf { it.isNotEmpty() }?.joinToString(" ")
                told(movedWords(status.result) ?: "Up to date.", extra ?: SYNCS_ITSELF, syncNow,
                     warningText = status.result.achievementWarning)
            }
            is Status.Choose -> {
                val saves = conflicts(status.result)
                val head = when {
                    saves.size == 1 && saves[0].save.isGameFile -> "${saves[0].save.title} changed both here and on Steam."
                    saves.size == 1 -> "\"${saves[0].save.title}\" changed both here and on Steam."
                    saves.any { it.save.isGameFile } -> "${saves.size} files changed both here and on Steam."
                    else -> "${saves.size} saves changed both here and on Steam."
                }
                val more = listOfNotNull("Both copies stay as they are until you choose.", achievementUnlockedWords(status.result))
                    .joinToString(" ")
                told(head, more, choose, warningText = status.result.achievementWarning)
            }
            is Status.Heavy -> told("${status.bytes / 1_000_000} MB is waiting for Wi-Fi.",
                                    "On mobile data, it only syncs up to 20 MB by itself.", syncAnyway)
            Status.Offline -> told("No connection to Steam.", "It will try again when you're back online.", syncNow)
            is Status.Failed -> {
                only(accountBar, note, syncNow)
                note(status.message, error = true)
            }
            Status.NotChecked, Status.SignedOut, Status.SignInAgain -> told("Not checked yet.", SYNCS_ITSELF, syncNow)
        }
    }

    private fun told(head: String, more: String, action: View, warningText: String? = null) {
        if (warningText != null) {
            only(accountBar, headline, note, warning, action)
            warning.text = warningText
        } else {
            only(accountBar, headline, note, action)
        }
        headline.text = head
        note(more)
    }

    private fun conflicts(result: CloudSync.Result) =
        result.later.filter { !it.save.autosave }.ifEmpty { result.later }

    private fun chooseNext(left: List<CloudSync.Conflict>, picks: Map<String, CloudSync.Pick>) {
        val next = left.firstOrNull()
        if (next == null) {
            if (picks.isNotEmpty()) SteamSync.sync(launcher, picks, anySize = true)
            return
        }
        pick(next) { chooseNext(left.drop(1), if (it == CloudSync.Pick.LATER) picks else picks + (CloudSaves.key(next.save.name) to it)) }
    }

    private fun <T> trip(work: (Cancel) -> T, onDone: (Result<T>) -> Unit) {
        val cancel = Cancel()
        if (!running.compareAndSet(null, cancel)) {
            if (state.account != null) {
                signingIn = false
                signOut.isEnabled = true
                only(accountBar, note, syncNow)
                note("Steam Cloud is still stopping. Try again in a moment.", error = true)
            } else {
                showSignIn("Steam Cloud is still stopping. Try again in a moment.")
            }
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

    private fun pick(conflict: CloudSync.Conflict, onPicked: (CloudSync.Pick) -> Unit) {
        val save = conflict.save
        val phone = conflict.file.lastModified()
        var picked = CloudSync.Pick.LATER
        fun side(where: String, time: Long, newer: Boolean, pick: CloudSync.Pick) =
            button(launcher, withNote(where, saved(time)), if (newer) Tone.GREEN else Tone.GREY) {
                picked = pick
                host.close()
            }
        val ask = if (save.isGameFile) "Which ${save.title.lowercase(Locale.ROOT)} to keep?" else "Which ${save.title} to keep?"
        host.show(ask, 560, "Later", onDismiss = { mainHandler.post { onPicked(picked) } }) {
            save.type.backups?.let { backups ->
                message("The one you pick replaces the other.",
                        "The other is kept in Files, in $backups.")
            }
            add(row(launcher) {
                add(side("This phone", phone, phone >= save.time, CloudSync.Pick.PHONE), width = 0, height = BUTTON_HEIGHT, weight = 1f)
                add(side("Steam", save.time, save.time > phone, CloudSync.Pick.STEAM), width = 0, height = BUTTON_HEIGHT, weight = 1f, start = 8)
            })
        }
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
        val loginId = state.loginId
        stop()
        signingIn = true
        only(accountBar, progress.view)
        signOut.isEnabled = false
        progress.busy("Signing out")
        val queueFile = Paths(launcher).achievementsQueue
        trip({ dialogCancel ->
            SteamSync.finishWithin(0)
            SteamAchievementBridge.stopWithin(STOPPING_MS)
            // Clear local credentials before revoking so closing the dialog mid-revoke can't restart keepSynced().
            AchievementQueue.clear(queueFile)
            state.signOut()
            mainHandler.post { SteamSync.signedOut() }
            // Run revocation on a detached daemon thread so closing the dialog releases `running` immediately for a
            // fresh sign-in without aborting server-side revocation.
            val revokeOutcome = CompletableFuture<Throwable?>()
            kotlin.concurrent.thread(name = "steam-revoke", isDaemon = true) {
                val err = try {
                    SteamConnection(Cancel()).use { it.revoke(account, loginId) }
                    null
                } catch (e: Exception) {
                    e
                }
                revokeOutcome.complete(err)
                if (err != null && dialogCancel.asked) {
                    Log.w(TAG, "Steam sign-out revocation after dialog close", err)
                }
            }
            dialogCancel.onAsk { revokeOutcome.cancel(false) }
            val err = try {
                revokeOutcome.get()
            } catch (_: java.util.concurrent.CancellationException) {
                throw Cancel.Cancelled()
            }
            if (err != null) throw err
        }) { result ->
            name.setText("")
            SteamSync.signedOut()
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
        const val SYNCS_ITSELF = "It syncs by itself when the app opens and after each game."
        const val STOPPING_MS = 5_000L
        val running = AtomicReference<Cancel?>()
    }
}
