package app.pocketfoundry.ui.screens.launcher

import android.content.Intent
import android.provider.DocumentsContract
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.game.GameImport
import app.pocketfoundry.core.logs.Reports
import app.pocketfoundry.core.saves.OldApp
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.Settings.Consent
import app.pocketfoundry.ui.kit.Arrow
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.link
import app.pocketfoundry.ui.kit.message

class FirstRunQuestions(private val launcher: LauncherActivity) {
    private val settings = Settings(launcher)
    private val host = launcher.host

    fun askNext() {
        if (GameImport.installedVersion(launcher) != null && settings.driverDownloads == Consent.ASK) askDriverDownloads()
        else if (settings.played && settings.shareResults == Consent.ASK) askShareResults()
        else offerOldSaves()
    }

    // F-Droid asks that anything that sends data is off until the player says yes, and saying no is as easy.
    private fun askShareResults() {
        val share = button(launcher, "Share", Tone.GREEN) {
            settings.shareResults = Consent.ON
            host.close()
        }
        host.show("Help Pocket Foundry", 480, "No thanks", share, onBack = { settings.shareResults = Consent.OFF }) {
            message("Share how your games run?", "After each game: your phone's model, GPU and driver, the game's " +
                "settings, its FPS and how it ended, with the logs if it didn't end well. No saves, nothing that names you. " +
                "It helps pick the right driver for every phone.", link(launcher, "Privacy", Reports.PRIVACY))
        }
    }

    /**
     * F-Droid asks before code from elsewhere, and saying no is as easy as yes: drivers come from
     * pocket-foundry-drivers, outside its checks.
     */
    fun askDriverDownloads() {
        val download = button(launcher, "Download", Tone.GREEN, Arrow.RIGHT) {
            host.close()
            launcher.turnOnDriverDownloads()
        }
        host.show("More drivers", 460, "Not now", download, onBack = {
            settings.driverDownloads = Consent.OFF
            launcher.refresh()
        }) {
            message("Connect to the internet to download more drivers?",
                    "From pocket-foundry-drivers on GitHub. They skip F-Droid's checks.")
        }
    }

    // 0.9 is a new app to Android. Only 0.8.18 hands its folder over; in Android's folder picker both apps' folders
    // are called Pocket Foundry.
    private fun offerOldSaves() {
        if (settings.oldSavesBrought || !OldApp.installed(launcher)) return
        val sends = OldApp.sends(launcher)
        val bring = button(launcher, "Bring them", Tone.GREEN, Arrow.RIGHT) {
            host.close()
            launcher.pickOldSaves(if (sends) OldApp.sendSaves else Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI, OldApp.folder))
        }
        host.show("Your saves from before 0.9", 460, "Not now", bring) {
            message("Bring the old Pocket Foundry's saves, mods and config here?",
                    if (sends) "Factorio needs importing once more." else "In Android's menu, pick Pocket Foundry, " +
                        "then Use this folder and Allow. Updating the old app to 0.8.18 first skips this.")
        }
    }
}
