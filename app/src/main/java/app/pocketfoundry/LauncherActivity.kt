package app.pocketfoundry

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.provider.DocumentsContract
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import com.termux.x11.MainActivity
import app.pocketfoundry.core.controller.ButtonMap
import app.pocketfoundry.core.controller.Input
import app.pocketfoundry.core.controller.isGamepad
import app.pocketfoundry.core.drivers.Catalog
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Gpu
import app.pocketfoundry.core.game.AutoChanges
import app.pocketfoundry.core.game.BetaFailure
import app.pocketfoundry.core.game.GameImport
import app.pocketfoundry.core.game.Session
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.runtime.Runtime
import app.pocketfoundry.core.saves.OldApp
import app.pocketfoundry.core.saves.Saves
import app.pocketfoundry.core.steam.AchievementPrototypes
import app.pocketfoundry.core.steam.SteamSync
import app.pocketfoundry.core.system.GITHUB
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.background
import app.pocketfoundry.core.system.isStock
import app.pocketfoundry.core.system.mainHandler
import app.pocketfoundry.ui.screens.game.GameScreens
import app.pocketfoundry.ui.screens.launcher.BetaFailedDialog
import app.pocketfoundry.ui.screens.launcher.SteamControllerDialog
import app.pocketfoundry.ui.screens.launcher.ChangesDialog
import app.pocketfoundry.ui.screens.launcher.FirstRunQuestions
import app.pocketfoundry.ui.screens.launcher.HomeScreen
import app.pocketfoundry.ui.screens.launcher.ImportScreen
import app.pocketfoundry.ui.screens.launcher.MemoryWarningDialog
import app.pocketfoundry.ui.screens.launcher.ProcessingDialog
import app.pocketfoundry.ui.screens.launcher.DOWNLOAD
import app.pocketfoundry.ui.screens.launcher.SettingsScreen
import app.pocketfoundry.ui.screens.launcher.SignInActivity
import app.pocketfoundry.ui.screens.launcher.WelcomeScreen
import app.pocketfoundry.ui.screens.layout.LayoutActivity
import app.pocketfoundry.ui.stage.Stage
import app.pocketfoundry.ui.kit.Arrow
import app.pocketfoundry.ui.kit.DialogHost
import app.pocketfoundry.ui.kit.Dropdown
import app.pocketfoundry.ui.kit.FullScreenActivity
import app.pocketfoundry.ui.kit.MATCH
import app.pocketfoundry.ui.kit.MaxWidth
import app.pocketfoundry.ui.kit.Progress
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.WRAP
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.message
import app.pocketfoundry.ui.kit.onBack
import app.pocketfoundry.ui.kit.openLink
import app.pocketfoundry.ui.kit.padForCutout
import app.pocketfoundry.ui.kit.panel
import app.pocketfoundry.ui.kit.shown
import java.io.File

class LauncherActivity : FullScreenActivity() {
    private val paths by lazy { Paths(this) }
    private val settings by lazy { Settings(this) }
    val host = DialogHost(this, onClosed = { refresh() })
    var keyCapture: ((KeyEvent) -> Boolean)? = null
    private val buttons by lazy { ButtonMap(this) }
    // The game needs the memory its sprites hold.
    private var stage: Stage? = null
    private val stageHolder by lazy { FrameLayout(this) }

    private val welcome by lazy { WelcomeScreen(this) }
    private val startProgress by lazy { Progress(this) }
    private val startScreen by lazy { panel(this, "Getting ready") { add(startProgress.view) } }
    private val importing by lazy { ImportScreen(this) { stage?.progress(it) } }
    private val home by lazy { HomeScreen(this) }
    private val settingsScreen by lazy { SettingsScreen(this) }
    private val questions by lazy { FirstRunQuestions(this) }
    private var focusedFor: Pair<View, Boolean>? = null
    private var importingNow = false
    private var loading = false
    // Settings and the Driver dialog hide the start screen: downloads turned on there showed nothing for 6 or 7 s.
    var fetching: String? = null
        private set
    private var settingsOpen = false
    private var busy: String? = null
    private var error: String? = null
    private var afterAsking: (() -> Unit)? = null
    private var onPicked: ((List<Uri>) -> Unit)? = null
    private val sessionChanged: () -> Unit = { refresh() }
    private val cloudChanged: () -> Unit = { if (SteamSync.running) home.showCloud(busy) else refresh() }
    private val processingDialog by lazy {
        ProcessingDialog(
            this,
            title = "Processing version information",
            message = "Reading achievement definitions",
            detail = "Running Factorio headlessly once to read achievement thresholds for this version.",
            onCancel = { AchievementPrototypes.cancelProcessing() },
        )
    }
    private var resumed = false
    private val updateProcessingDialog = Runnable {
        if (!resumed || isFinishing || isDestroyed) return@Runnable
        if (AchievementPrototypes.processing) processingDialog.show() else processingDialog.dismiss()
    }
    private val processingChanged: () -> Unit = {
        mainHandler.post(updateProcessingDialog)
    }

    // Android may recreate the activity while the picker is open.
    private val gamePicker = registerForActivityResult(StartActivityForResult()) { result -> picked(result)?.let(::importGame) }
    private val signIn = registerForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) importGame { importing.download(it) }
    }
    private val filesPicker = registerForActivityResult(StartActivityForResult()) { result ->
        val callback = onPicked.also { onPicked = null }
        picked(result)?.let { callback?.invoke(it) }
    }
    private val oldSavesPicker = registerForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) result.data?.data?.let(::bringOldSaves)
    }
    private val notificationsAsked = registerForActivityResult(RequestPermission()) {
        afterAsking?.also { afterAsking = null }?.invoke()
    }
    private val bluetoothAsked = registerForActivityResult(RequestPermission()) {}

    private class Showing(val screen: View, val scene: Stage.Scene, val dim: Float = 1f, val saturate: Float = 1f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!started) startUp()
        val overlay = FrameLayout(this).apply {
            padForCutout()
            add(welcome.view, 460, WRAP, Gravity.CENTER)
            add(importing.view, 560, WRAP, Gravity.CENTER)
            add(startScreen, 560, WRAP, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM, bottom = 24)
            add(home.view)
            add(MaxWidth(this@LauncherActivity, SETTINGS_WIDTH).apply { add(settingsScreen.view) }, MATCH, MATCH,
                Gravity.CENTER, start = 24, top = 16, end = 24, bottom = 16)
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Stage.BACKGROUND)
            add(stageHolder)
            add(overlay)
        })
        onBack(::back)
        if (!checked) checkBuild()
    }

    private fun checkBuild() {
        checked = true
        if (isStock) return
        val github = button(this, "GitHub", Tone.GREEN, Arrow.RIGHT) { openLink(GITHUB) }
        host.show("Modified copy", 460, "Continue", github) {
            message("This isn't the official Pocket Foundry", "Someone changed it, and their code runs with your saves and " +
                    "factorio.com login. The real one is free on GitHub.")
        }
    }

    override fun onStart() {
        super.onStart()
        if (stage == null) stage = Stage(this, paths).also { stageHolder.add(it) }
    }

    override fun onStop() {
        stage?.let { stageHolder.removeView(it); it.release() }
        stage = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        stage?.resume()
        Session.addListener(sessionChanged)
        SteamSync.addListener(cloudChanged)
        AchievementPrototypes.addListener(processingChanged)
        Session.keepAlive(this)
        refresh()
        updateProcessingDialog.run()
    }

    override fun onPause() {
        resumed = false
        mainHandler.removeCallbacks(updateProcessingDialog)
        AchievementPrototypes.removeListener(processingChanged)
        SteamSync.removeListener(cloudChanged)
        Session.removeListener(sessionChanged)
        stage?.pause()
        super.onPause()
    }

    // androidx.core marks ComponentActivity's dispatchKeyEvent restricted, though Activity's is public API.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (keyCapture?.invoke(event) == true) return true
        val device = event.device
        val moved = if (device != null && isGamepad(device)) buttons.moved(device.descriptor, event.keyCode) else null
        if (moved == null) return super.dispatchKeyEvent(event)
        if (moved.launcherKey != 0) {
            super.dispatchKeyEvent(KeyEvent(event.downTime, event.eventTime, event.action, moved.launcherKey, event.repeatCount,
                                            event.metaState, event.deviceId, event.scanCode, event.flags, event.source))
        }
        return true
    }

    private fun back(): Boolean {
        when {
            Dropdown.dismissOpen() -> {}
            host.isOpen -> host.close()
            settingsOpen -> showSettings(false)
            importingNow || loading -> {}            // only the import's own Cancel stops it: a stray Back would lose GBs
            else -> return false
        }
        return true
    }

    fun refresh() {
        val version = GameImport.installedVersion(this)
        showScreen(version, Session.inGame)
        welcome.update(error ?: GameImport.installedRefusal(this))
        if (version != null) {
            home.update(busy, error)
            settingsScreen.update(busy == null)
            showChanges()
            if (busy == null) SteamSync.keepSynced(this)
        }
    }

    private fun showChanges() {
        if (Session.inGame || busy != null || host.isOpen) return
        BetaFailure.pending(this)?.let { return BetaFailedDialog(this, it).show() }
        if (SteamControllerDialog.wanted(this)) return SteamControllerDialog(this).show()
        AutoChanges.pending(this)?.let { ChangesDialog(this, it).show() }
    }

    private fun showScreen(version: String?, inGame: Boolean) {
        val showing = showing(version, inGame)
        val screen = showing.screen
        for (view in listOf(startScreen, welcome.view, importing.view, home.view, settingsScreen.view)) {
            view.shown = view === screen
        }
        // Home and the pause menu are one view with different first buttons (Continue, Resume).
        if (screen to inGame != focusedFor) {
            if (screen !== focusedFor?.first) Dropdown.dismissOpen()
            focusedFor = screen to inGame
            if (!host.isOpen) if (screen === welcome.view) welcome.focus() else screen.requestFocus()
        }
        stage?.show(showing.scene, showing.dim, showing.saturate)
    }

    private fun showing(version: String?, inGame: Boolean): Showing {
        val starting = loading && !settingsOpen
        return when {
            starting && version == null -> Showing(startScreen, Stage.Scene.WELCOME)
            starting -> Showing(startScreen, Stage.Scene.FACTORY, dim = 0.75f)
            importingNow -> Showing(importing.view, Stage.Scene.IMPORT)
            version == null -> Showing(welcome.view, Stage.Scene.WELCOME)
            settingsOpen -> Showing(settingsScreen.view, Stage.Scene.FACTORY, dim = 0.55f)
            inGame -> Showing(home.view, Stage.Scene.FACTORY, dim = 0.55f, saturate = 0.8f)
            else -> Showing(home.view, Stage.Scene.FACTORY, dim = 0.75f)
        }
    }

    fun showSettings(show: Boolean) {
        settingsOpen = show
        refresh()
    }

    fun editLayout() {
        if (!Session.live || (Session.input == Input.KEYS) != (settings.controls == Settings.ScreenControls.MOUSE_AND_KEYS)) {
            startActivity(Intent(this, LayoutActivity::class.java))
            return
        }
        GameScreens.openEditor()
        settingsOpen = false
        showGame()
    }

    fun pickFiles(mimeTypes: List<String> = emptyList(), multiple: Boolean = false, onPicked: (List<Uri>) -> Unit) {
        this.onPicked = onPicked
        filesPicker.launch(openDocument(mimeTypes, multiple))
    }

    fun pickGame() = gamePicker.launch(openDocument())

    fun downloadGame() = signIn.launch(Intent(this, SignInActivity::class.java))

    fun getGame() {
        val file = button(this, "Import file", size = 15f) { host.close(); pickGame() }
        val download = button(this, "Download", Tone.GREEN, Arrow.RIGHT) { host.close(); downloadGame() }
        host.show("Import game", 460, "Back", file, download) {
            message("A new version of Factorio, or another one.", DOWNLOAD)
        }
    }

    fun pickOldSaves(ask: Intent) = oldSavesPicker.launch(ask)

    private fun openDocument(mimeTypes: List<String> = emptyList(), multiple: Boolean = false) =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            // Android's picker opens on Recent files, empty on a phone that never picked one (#97).
            putExtra(DocumentsContract.EXTRA_INITIAL_URI, DOWNLOADS)
            if (mimeTypes.isNotEmpty()) putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
            if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }

    private fun picked(result: ActivityResult): List<Uri>? {
        val data = result.data
        val picked = data?.clipData?.let { clip -> (0 until clip.itemCount).map { clip.getItemAt(it).uri } }
            ?: listOfNotNull(data?.data)
        return picked.takeIf { result.resultCode == RESULT_OK && it.isNotEmpty() }
    }

    private fun importGame(picked: List<Uri>) = importGame { importing.start(picked.first(), it) }

    private fun importGame(start: (onFinished: (Boolean, String?) -> Unit) -> Unit) {
        importingNow = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        settingsOpen = false
        error = null
        start { imported, failure ->
            importingNow = false
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            error = failure
            refresh()
            if (imported && settings.driverDownloads == Settings.Consent.ASK) questions.askDriverDownloads()
        }
        refresh()
    }

    fun showGame() = startActivity(Intent(this, MainActivity::class.java))

    private fun startUp() {
        started = true
        fetchDrivers { if (!Session.inGame && !host.isOpen) questions.askNext() }
    }

    private fun fetchDrivers(onStep: (String, Float) -> Unit = { _, _ -> }, then: () -> Unit) {
        loading = true
        val show = { text: String, done: Float ->
            runOnUiThread {
                startProgress.show(text, done)
                onStep(text, done)
                showFetching(text)
            }
        }
        show(if (Drivers.downloads(this)) "Fetching the driver list" else finding(), 0f)
        background("drivers", {
            Drivers.refreshCatalog(this)
            show(finding(), 0.1f)
            if (!Session.inGame) Session.setUpDriver(this, show)
        }) { result ->
            loading = false
            fetching = null
            result.onFailure { error = it.message }
            refresh()
            then()
        }
    }

    private fun showFetching(text: String) {
        if (text == fetching) return
        fetching = text
        refresh()
    }

    private fun finding() = "Finding the driver for your ${Gpu.name ?: "GPU"}"

    fun turnOnDriverDownloads(onStep: (String, Float) -> Unit = { _, _ -> }, then: () -> Unit = {}) {
        settings.driverDownloads = Settings.Consent.ON
        fetchDrivers(onStep, then)
    }

    private fun bringOldSaves(tree: Uri) {
        if (!OldApp.isOldAppsFolder(tree)) {
            error = "That folder isn't the old Pocket Foundry's: try the other Pocket Foundry in the menu."
            refresh()
            return
        }
        showProgress("Bringing your saves", 0f)
        val bring = { OldApp.bring(this, tree, paths.gameData) { progress("Bringing your saves", it / 100f) } }
        background("old-saves", bring) {
            loading = false
            it.onSuccess { files ->
                settings.oldSavesBrought = true
                host.show("Your saves are here", 420, "OK") {
                    add(label(this@LauncherActivity, "${if (files == 1) "1 file" else "$files files"} from the old Pocket Foundry.", 16f, weight = 600))
                }
            }.onFailure { e -> error = "Couldn't bring the saves: ${e.message}" }
            refresh()
        }
    }

    private fun progress(text: String, done: Float) = runOnUiThread { showProgress(text, done) }

    private fun showProgress(text: String, done: Float) {
        startProgress.show(text, done)
        if (loading) return
        loading = true
        refresh()
    }

    fun play(save: File?, memoryChecked: Boolean = false) {
        if (SteamSync.running) return playAfterSync(save)
        if (askForNotifications(then = { play(save, memoryChecked) })) return
        if (!memoryChecked && MemoryWarningDialog(this, save).showIfShort(then = { play(save, memoryChecked = true) })) return
        error = null
        busy = "Starting…"
        refresh()
        background("start", {
            // The start couldn't get the driver list (no connection yet): without it the GPU may get no driver.
            if (!Catalog.fetched && Drivers.downloads(this)) {
                progress("Fetching the driver list", 0f)
                Drivers.refreshCatalog(this)
            }
            val args = if (save != null) listOf("--load-game", save.path) else emptyList()
            try {
                start(args)
            } catch (e: Session.NoOpenGL) {
                // Session dropped the driver, so the second start tries the next.
                start(args)
            }
        }) { result ->
            busy = null
            loading = false
            result.onFailure { error = it.message ?: "Factorio didn't start. See Logs."; ScreenLog.add("didn't start: $it") }
            refresh()
            if (result.isSuccess) showGame()
        }
    }

    private fun playAfterSync(save: File?) {
        val newest = save != null && save == Saves.newest(paths)
        busy = "Syncing with Steam…"
        refresh()
        background("steam-wait", { SteamSync.finishWithin(SYNC_WAIT_MS) }) {
            mainHandler.post {
                busy = null
                play(if (newest) Saves.newest(paths) else save)
            }
        }
    }

    private fun start(args: List<String>) {
        if (!Runtime.isInstalled(this)) runOnUiThread { busy = "Getting ready…"; refresh() }
        Session.start(this, args, ::progress)
    }

    fun askForBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) bluetoothAsked.launch(Manifest.permission.BLUETOOTH_CONNECT)
    }

    private fun askForNotifications(then: () -> Unit): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return false
        if (settings.askedNotifications) return false
        settings.askedNotifications = true
        afterAsking = then
        notificationsAsked.launch(Manifest.permission.POST_NOTIFICATIONS)
        return true
    }

    private companion object {
        const val SETTINGS_WIDTH = 660
        const val SYNC_WAIT_MS = 15_000L
        var checked = false
        var started = false
        val DOWNLOADS: Uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download")
    }
}
