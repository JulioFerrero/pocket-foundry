package app.pocketfoundry.ui.screens.saves

import android.graphics.BitmapFactory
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
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.widget.doAfterTextChanged
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.steam.AchievementSync
import app.pocketfoundry.core.steam.CloudAchievements
import app.pocketfoundry.core.steam.CloudBlueprints
import app.pocketfoundry.core.steam.CloudSaves
import app.pocketfoundry.core.steam.CloudSync
import app.pocketfoundry.core.steam.SteamConnection
import app.pocketfoundry.core.steam.SteamGuard
import app.pocketfoundry.core.steam.SteamRefused
import app.pocketfoundry.core.steam.SteamState
import app.pocketfoundry.core.steam.SteamSync
import app.pocketfoundry.core.steam.SteamSync.Status
import app.pocketfoundry.core.system.Cancel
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
import app.pocketfoundry.ui.kit.dpi
import app.pocketfoundry.ui.kit.keepScrollBar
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
        (SteamSync.status as? Status.Choose)?.let {
            chooseNext(conflicts(it.result), emptyMap(), it.result)
        }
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
        }
        showStatus()
        SteamSync.keepSynced(launcher)
    }

    private fun only(vararg views: View) {
        for (view in listOf(lead, form, codeBox, progress.view, headline, note, accountBar, signIn, syncNow, syncAnyway, choose)) view.shown = view in views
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
        for (view in listOf(name, password, signIn)) view.isEnabled = false
        signIn.text = "Signing in…"
        signingIn = true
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
        val account = state.account
        if (account == null) {
            if (signingIn) return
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
                val extra = listOfNotNull(autosaveWords(status.result), achievementNote(status.result))
                    .takeIf { it.isNotEmpty() }?.joinToString(" ")
                told(movedWords(status.result) ?: "Up to date.", extra ?: SYNCS_ITSELF, syncNow)
                if (status.result.achievementWarning != null) note(extra ?: status.result.achievementWarning, error = true)
            }
            is Status.Choose -> {
                val saves = conflicts(status.result)
                val ach = status.result.pendingAchievements
                val head = when {
                    saves.isEmpty() && ach.size == 1 -> "1 achievement unlocked. Sync with Steam?"
                    saves.isEmpty() && ach.isNotEmpty() -> "${ach.size} achievements unlocked. Sync with Steam?"
                    saves.size == 1 && saves[0].save.isGameFile -> "${saves[0].save.title} changed both here and on Steam."
                    saves.size == 1 -> "\"${saves[0].save.title}\" changed both here and on Steam."
                    saves.any { it.save.isGameFile } -> "${saves.size} files changed both here and on Steam."
                    else -> "${saves.size} saves changed both here and on Steam."
                }
                val detail = when {
                    saves.isEmpty() -> "Review the list to sync to Steam first, postpone, or discard."
                    ach.isNotEmpty() -> "Both copies stay as they are until you choose, and ${ach.size} achievement${if (ach.size == 1) " is" else "s are"} waiting."
                    else -> "Both copies stay as they are until you choose."
                }
                told(head, detail, choose)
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

    private fun told(head: String, more: String, action: View) {
        only(accountBar, headline, note, action)
        headline.text = head
        note(more)
    }

    private fun conflicts(result: CloudSync.Result) =
        result.later.filter { !it.save.autosave }.ifEmpty { result.later }

    private fun chooseNext(
        left: List<CloudSync.Conflict>,
        picks: Map<String, CloudSync.Pick>,
        result: CloudSync.Result,
    ) {
        val next = left.firstOrNull()
        if (next == null) {
            val basePicks = if (result.uploadPhoneAchievements && CloudSaves.key(CloudAchievements.FILE) !in picks) {
                picks + (CloudSaves.key(CloudAchievements.FILE) to CloudSync.Pick.PHONE)
            } else {
                picks
            }
            if (basePicks[CloudSaves.key(CloudAchievements.FILE)] == CloudSync.Pick.STEAM) {
                SteamSync.sync(launcher, basePicks, anySize = true)
            } else if (result.pendingAchievements.isNotEmpty()) {
                askAchievements(result.pendingAchievements) { choice ->
                    when (choice) {
                        AchievementSync.Choice.SYNC ->
                            SteamSync.sync(launcher, basePicks, anySize = true, achievementChoice = AchievementSync.Choice.SYNC)
                        AchievementSync.Choice.DISCARD -> {
                            val discardPicks = if (result.uploadPhoneAchievements) {
                                basePicks + (CloudSaves.key(CloudAchievements.FILE) to CloudSync.Pick.STEAM)
                            } else {
                                basePicks - CloudSaves.key(CloudAchievements.FILE)
                            }
                            SteamSync.sync(
                                launcher,
                                discardPicks,
                                anySize = true,
                                achievementChoice = AchievementSync.Choice.DISCARD,
                            )
                        }
                        AchievementSync.Choice.POSTPONE, AchievementSync.Choice.NONE -> {
                            if (picks.isNotEmpty()) {
                                SteamSync.sync(launcher, picks, anySize = true, achievementChoice = AchievementSync.Choice.POSTPONE)
                            } else {
                                SteamSync.postponeAchievements(result)
                            }
                        }
                    }
                }
            } else if (picks.isNotEmpty()) {
                SteamSync.sync(launcher, picks, anySize = true)
            }
            return
        }
        pick(next) {
            chooseNext(
                left.drop(1),
                if (it == CloudSync.Pick.LATER) picks else picks + (CloudSaves.key(next.save.name) to it),
                result,
            )
        }
    }

    private fun askAchievements(
        items: List<AchievementSync.Item>,
        onPicked: (AchievementSync.Choice) -> Unit,
    ) {
        var picked = AchievementSync.Choice.POSTPONE
        val count = items.size
        val title = if (count == 1) "1 achievement unlocked" else "$count achievements unlocked"
        val counter = if (count > 1) label(launcher, "$count total", 14f, Factorio.MUTED) else null
        fun action(labelText: String, detail: String, tone: Tone, choice: AchievementSync.Choice) =
            button(launcher, withNote(labelText, detail), tone) {
                picked = choice
                host.close()
            }
        host.show(
            title,
            560,
            "Postpone",
            titleEnd = counter,
            onDismiss = { mainHandler.post { onPicked(picked) } },
        ) {
            add(
                label(
                    launcher,
                    "Sync unlocks these on Steam first, then uploads achievements.dat. Discard restores Steam's copy.",
                    13f,
                    Factorio.MUTED,
                ),
                bottom = 10,
            )
            val list = column(launcher, gap = 8) {
                for (item in items) {
                    val bitmap = item.icon?.let { file -> runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull() }
                    add(row(launcher) {
                        gravity = Gravity.CENTER_VERTICAL
                        if (bitmap != null) {
                            val icon = ImageView(launcher).apply {
                                scaleType = ImageView.ScaleType.FIT_CENTER
                                setImageBitmap(bitmap)
                                contentDescription = item.displayName
                            }
                            add(stack(launcher, Frame.DEEP, padding = 3) { add(icon, width = 48, height = 48) }, end = 10)
                        }
                        add(column(launcher, gap = 2) {
                            add(label(launcher, item.displayName, 16f, Factorio.TEXT, 600))
                            item.description?.let { add(label(launcher, it, 13f, Factorio.MUTED)) }
                        }, width = 0, weight = 1f)
                    })
                }
            }
            val maxHeightPx = (launcher.resources.displayMetrics.heightPixels - launcher.dpi(260))
                .coerceIn(launcher.dpi(80), launcher.dpi(240))
            val scroll = object : android.widget.ScrollView(launcher) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val capped = View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.AT_MOST)
                    super.onMeasure(widthMeasureSpec, capped)
                }
            }.apply {
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(launcher.dpi(16))
                addView(list)
                keepScrollBar()
            }
            add(stack(launcher, Frame.DEEP, padding = 8) { add(scroll) }, bottom = 12)
            add(row(launcher) {
                add(action("Discard", "Restore from Steam", Tone.GREY, AchievementSync.Choice.DISCARD),
                    width = 0, height = BUTTON_HEIGHT, weight = 1f)
                add(action("Sync", "Unlock & upload", Tone.GREEN, AchievementSync.Choice.SYNC),
                    width = 0, height = BUTTON_HEIGHT, weight = 1f, start = 8)
            })
        }
    }

    private fun <T> trip(work: (Cancel) -> T, onDone: (Result<T>) -> Unit) {
        val cancel = Cancel()
        if (!running.compareAndSet(null, cancel)) {
            showSignIn("Steam Cloud is still stopping. Try again in a moment.")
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
        val ask = if (save.isGameFile) "Which ${save.title.lowercase()} to keep?" else "Which ${save.title} to keep?"
        host.show(ask, 560, "Later", onDismiss = { mainHandler.post { onPicked(picked) } }) {
            when {
                save.isBlueprint -> message(
                    "The one you pick replaces the other.",
                    "The other is kept in Files, in ${CloudBlueprints.BACKUPS}.",
                )
                save.isAchievement -> {
                    val queueNote = if (CloudAchievements.isModded(save.name)) "" else
                        " Picking Steam clears queued achievement prompts."
                    message(
                        "The one you pick replaces the other.$queueNote",
                        "The other is kept in Files, in ${CloudAchievements.BACKUPS}.",
                    )
                }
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
        stop()
        signingIn = true
        only(accountBar, progress.view)
        signOut.isEnabled = false
        progress.busy("Signing out")
        trip({ cancel ->
            SteamSync.finishWithin(0)
            try {
                SteamConnection(cancel).also { connection = it }.use { it.revoke(account, state.loginId) }
            } finally {
                state.signOut()
            }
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
        val running = AtomicReference<Cancel?>()
    }
}
