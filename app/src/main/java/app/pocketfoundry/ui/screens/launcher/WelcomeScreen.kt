package app.pocketfoundry.ui.screens.launcher

import android.net.Uri
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import app.pocketfoundry.core.drivers.Gpu
import app.pocketfoundry.core.drivers.Recommender
import app.pocketfoundry.core.game.FactorioDownload
import app.pocketfoundry.core.game.GameImport
import app.pocketfoundry.core.system.Cancel
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.Uris
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.ui.kit.Arrow
import app.pocketfoundry.ui.kit.BUTTON_HEIGHT
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.GuiSprites
import app.pocketfoundry.ui.kit.Progress
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.WRAP
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.core.system.background
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.capped
import app.pocketfoundry.ui.kit.heading
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.link
import app.pocketfoundry.ui.kit.message
import app.pocketfoundry.ui.kit.panel
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.shown
import app.pocketfoundry.ui.kit.spacer
import app.pocketfoundry.ui.screens.drivers.DriverDialog

class WelcomeScreen(private val launcher: LauncherActivity) {
    private val error = label(launcher, "", 14f, Factorio.ERROR).capped(3)
    private val gpuNote = label(launcher, "", 14f, Factorio.MUTED)
    private val downloadButton = button(launcher, "Download", Tone.GREEN, Arrow.RIGHT, onClick = launcher::downloadGame)

    val view: View = panel(launcher, "Pocket Foundry") {
        val file = row(launcher, Gravity.TOP) {
            add(label(launcher, "Or import its Linux arm64 .tar.xz from ", 14f, Factorio.MUTED))
            add(link(launcher, "factorio.com", "https://factorio.com/download"))
        }
        message("Your own Factorio, running on this phone.", DOWNLOAD, file, gpuNote, error)
        add(row(launcher) {
            add(button(launcher, "Driver", size = 15f) { DriverDialog(launcher).show() }, height = BUTTON_HEIGHT)
            add(button(launcher, "Logs", size = 15f) { LogActivity.open(launcher) }, height = BUTTON_HEIGHT, start = 4)
            spacer()
            add(button(launcher, "Import", size = 15f, onClick = launcher::pickGame), height = BUTTON_HEIGHT, start = 12)
            add(downloadButton, height = BUTTON_HEIGHT, start = 4)
        })
    }

    fun focus() = downloadButton.requestFocus()

    fun update(error: String?) {
        // The catalog can arrive while the screen shows, with a driver for the GPU.
        gpuNote.text = when (Recommender.recommended(launcher)) {
            // Without the driver list there's no CPU driver either.
            Drivers.CPU -> if (Drivers.find(launcher, Drivers.CPU) == null) ""
                           else "No GPU driver for this phone's ${Gpu.name} yet: the game runs on the CPU, slowly."
            Drivers.PHONE -> "This phone's ${Gpu.name} runs the game through its own driver."
            else -> ""
        }
        gpuNote.shown = gpuNote.text.isNotEmpty()
        this.error.text = error
        this.error.shown = error != null
    }
}

const val DOWNLOAD = "Tap Download and sign in to factorio.com, through Steam if you bought it there: your copy installs itself."

class ImportScreen(private val launcher: LauncherActivity, private val onProgress: (Int) -> Unit) {
    private val progress = Progress(launcher).apply { text.ellipsize = TextUtils.TruncateAt.MIDDLE }
    private val title = heading(launcher, "")
    private val stop = button(launcher, "Cancel", Tone.RED, Arrow.LEFT) { cancel() }
    private var file = ""
    private var cancel = Cancel()
    private val placing = { launcher.runOnUiThread { stop.shown = false } }

    val view: View = panel(launcher, title) {
        add(progress.view)
        add(stop, WRAP, BUTTON_HEIGHT, top = 8)
    }

    fun start(uri: Uri, onFinished: (imported: Boolean, error: String?) -> Unit) =
        run("Importing Factorio", Uris.displayName(launcher, uri) ?: "Factorio", onFinished) { onPercent, cancel ->
            GameImport.import(launcher, uri, onPercent, cancel, placing)
        }

    fun download(onFinished: (imported: Boolean, error: String?) -> Unit) {
        val cookies = SignInActivity.cookies()
        SignInActivity.signOut()
        run("Downloading Factorio", "factorio.com", onFinished) { onPercent, cancel ->
            val named = { name: String -> launcher.runOnUiThread { file = name; show(0) } }
            FactorioDownload.download(launcher, cookies, named, onPercent, cancel, placing)
        }
    }

    private fun run(title: String, file: String, onFinished: (imported: Boolean, error: String?) -> Unit,
                    work: ((Int) -> Unit, Cancel) -> Unit) {
        val cancel = Cancel().also { this.cancel = it }
        this.title.text = title
        this.file = file
        stop.isEnabled = true
        stop.shown = true
        show(0)
        background("import", { work({ percent -> launcher.runOnUiThread { show(percent) } }, cancel) }) { result ->
            val failure = result.exceptionOrNull()
            if (failure != null) {
                if (cancel.asked) return@background onFinished(false, null)
                Log.w(TAG, "The import failed", failure)
                return@background onFinished(false, failure.message ?: "The import failed.")
            }
            stop.shown = false
            GuiSprites.reload()
            show(100)
            view.postDelayed({ onFinished(true, null) }, 2500)
        }
    }

    private fun cancel() {
        title.text = "Cancelling"
        stop.isEnabled = false
        // Asking cuts the download's connection, and Android refuses network calls on the main thread.
        background("cancel", cancel::ask) {}
    }

    private fun show(value: Int) {
        progress.show(file, value / 100f)
        onProgress(value)
    }
}
