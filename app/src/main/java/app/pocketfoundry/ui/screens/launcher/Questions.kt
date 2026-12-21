package app.pocketfoundry.ui.screens.launcher

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.DocumentsContract
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.controller.SteamController
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.GraphicsDefaults
import app.pocketfoundry.core.game.AutoChanges
import app.pocketfoundry.core.game.BetaFailure
import app.pocketfoundry.core.game.GameImport
import app.pocketfoundry.core.game.MemoryNeed
import app.pocketfoundry.core.game.Session
import app.pocketfoundry.core.logs.GameResults
import app.pocketfoundry.core.logs.Reports
import app.pocketfoundry.core.runtime.DebugEnv
import app.pocketfoundry.core.saves.OldApp
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.Settings.Consent
import app.pocketfoundry.core.system.Settings.SpriteQuality
import app.pocketfoundry.ui.kit.Arrow
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Frame
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.link
import app.pocketfoundry.ui.kit.message
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.stack
import java.io.File
import java.util.Locale

class FirstRunQuestions(private val launcher: LauncherActivity) {
    private val settings = Settings(launcher)
    private val host = launcher.host

    fun askNext() {
        val unsent = if (settings.shareResults == Consent.ON) null else GameResults.unsentEnding(launcher)
        if (GameImport.installedVersion(launcher) != null && settings.driverDownloads == Consent.ASK) askDriverDownloads()
        else if (unsent != null) offerUnsentGame(unsent)
        else if (settings.played && settings.shareResults == Consent.ASK) askShareResults()
        else if (settings.shareResults == Consent.ON && settings.shareMore == Consent.ASK) askShareMore()
        else offerOldSaves()
    }

    private fun offerUnsentGame(ending: String) {
        val send = button(launcher, "Send", Tone.GREEN) {
            GameResults.sendUnsent(launcher)
            host.close()
        }
        host.show("Help fix this", 480, "No", send, onBack = { GameResults.declineUnsent(launcher) }) {
            message(ending, "Send this game's result and logs so a next version can fix it? Only this game: your " +
                "phone's model, GPU and driver, the game's settings and how it ended, with its logs. No saves, nothing " +
                "that names you.", link(launcher, "Privacy", Reports.PRIVACY))
        }
    }

    // F-Droid asks that anything that sends data is off until the player says yes, and saying no is as easy.
    private fun askShareResults() {
        val share = button(launcher, "Share", Tone.GREEN) {
            settings.shareResults = Consent.ON
            settings.shareMore = Consent.ON
            host.close()
        }
        host.show("Help Pocket Foundry", 480, "No thanks", share, onBack = { settings.shareResults = Consent.OFF }) {
            message("Share how your games run?", "After each game: your phone's model, memory, screen, GPU and driver; " +
                "the game's settings, language, loading time, FPS and how it ended, with the logs if it didn't end " +
                "well; battery and heat; the map's size and how many mods; the time of day, and where the app " +
                "and Factorio came from. While a game runs, every 5 minutes, that it's still running. No saves, no mod " +
                "names, nothing that names you. " +
                "It helps pick the right driver for every phone, and a phone that plays goes on pocketfoundry.dev's " +
                "list.", link(launcher, "Privacy", Reports.PRIVACY))
        }
    }

    private fun askShareMore() {
        val share = button(launcher, "Share", Tone.GREEN) {
            settings.shareMore = Consent.ON
            host.close()
        }
        host.show("Help Pocket Foundry", 480, "No thanks", share, onBack = { settings.shareMore = Consent.OFF }) {
            message("Share a bit more?", "You already share how your games run. With your yes, each game would also say " +
                "how the FPS went over time, battery and heat, how long loading took, the map's size, how many " +
                "mods, your phone's memory and screen, where the app and Factorio came from, the language, and the time " +
                "of day. No saves, no mod names, nothing that names you. A no changes nothing.",
                link(launcher, "Privacy", Reports.PRIVACY))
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

class MemoryWarningDialog(private val launcher: LauncherActivity, private val save: File?) {
    private val host = launcher.host
    private val sprites = GraphicsDefaults.nextSprites(launcher)
    private val check = MemoryNeed.check(launcher, save, sprites)
    private val closedLastTime = Session.lastGame?.let { it.outOfMemory && !it.spritesLowered } == true

    fun showIfShort(then: () -> Unit): Boolean {
        val always = DebugEnv.read(launcher, "app")["memory_warning"] == "always"
        if (!closedLastTime && !always && (!check.short || MemoryNeed.warned(launcher, save, sprites))) return false
        MemoryNeed.warned(launcher, save, sprites, mark = true)
        show(then)
        return true
    }

    private fun show(then: () -> Unit) {
        val start = button(launcher, "Start anyway") {
            host.close()
            then()
        }
        val low = if (sprites == SpriteQuality.LOW || check.mapHeavy) null else button(launcher, "Lower to Low", tone = Tone.GREEN) {
            Settings(launcher).apply {
                spriteQuality = SpriteQuality.LOW
                graphicsChosen = true
            }
            host.close()
            then()
        }
        val have = check.freeMb?.let { "This phone has ${megabytes(it)} free. " }.orEmpty()
        val why = if (closedLastTime) "Last time Android closed it for memory while it loaded."
                  else "Android may close it while it loads."
        val help = when {
            check.mapHeavy -> "Most of it is this save's map, which lower sprites wouldn't make up for."
            low != null -> "Low sprites need about ${megabytes(MemoryNeed.check(launcher, save, SpriteQuality.LOW).neededMb)}. " +
                "Closing other apps frees memory too."
            else -> "Closing other apps frees memory."
        }
        host.show("Short of memory", 560, "Back", *listOfNotNull(start, low).toTypedArray()) {
            message("${have}Factorio needs about ${megabytes(check.neededMb)}.", "$why $help")
        }
    }

    private fun megabytes(mb: Long) = if (mb < 1024) "$mb MB" else "%.1f GB".format(Locale.ROOT, mb / 1024.0)
}

class BetaFailedDialog(private val launcher: LauncherActivity, private val failure: BetaFailure.Failure) {
    fun show() {
        BetaFailure.shown(launcher)
        val host = launcher.host
        val keep = button(launcher, "Keep the beta") {
            Drivers.keepBeta(launcher, failure.driver)
            host.close()
            launcher.refresh()
        }
        val report = button(launcher, "Report", Tone.GREEN) {
            host.close()
            LogActivity.open(launcher, report = true)
        }
        val tested = failure.tested?.let { ", $it" }.orEmpty()
        host.show("The beta driver failed", 520, "OK", keep, report) {
            message("${failure.name}'s beta, ${failure.beta}, ${failure.what}.",
                    "The next game goes back to the tested version$tested. A report with this game's logs helps " +
                    "fix the beta before everyone gets it.")
        }
    }
}

class ChangesDialog(private val launcher: LauncherActivity, private val change: AutoChanges.Change) {
    fun show() {
        AutoChanges.shown(launcher)
        val keep = button(launcher, "Keep", tone = Tone.GREEN, size = 15f) { launcher.host.close() }
        val driverChanged = change.before.driver != change.after.driver
        launcher.host.show("Changed for the next game", DIALOG_DP, "Put back", keep, onBack = {
            AutoChanges.putBack(launcher, change)
            launcher.refresh()
        }) {
            add(label(launcher, "${change.why} The next game tries what's below, which may play better.", 15f))
            add(stack(launcher, Frame.DEEP, padding = 10, gap = 6) {
                if (driverChanged) add(line("Driver", Drivers.name(launcher, change.before.driver), Drivers.name(launcher, change.after.driver)))
                if (change.before.sprites != change.after.sprites)
                    add(line("Sprite quality", change.before.sprites.label, change.after.sprites.label))
            }, top = 10)
            if (driverChanged && !Settings(launcher).graphicsChosen)
                add(label(launcher, "Resolution and graphics follow the new driver's speed test.", 13f, Factorio.FAINT), top = 8)
            add(label(launcher, "Keep it, or put back what you had.", 13f, Factorio.MUTED), top = 8)
        }
    }

    private fun line(what: String, from: String, to: String) = row(launcher) {
        add(label(launcher, what, 15f, weight = 600), width = NAME_DP)
        add(label(launcher, from, 15f, Factorio.MUTED))
        add(label(launcher, "  ->  ", 15f, Factorio.FAINT))
        add(label(launcher, to, 15f))
    }

    private companion object {
        const val DIALOG_DP = 560
        const val NAME_DP = 130
    }
}

class SteamControllerDialog(private val launcher: LauncherActivity) {
    fun show() {
        Settings(launcher).askedBluetooth = true
        val allow = button(launcher, "Allow", Tone.GREEN) {
            launcher.host.close()
            launcher.askForBluetooth()
        }
        launcher.host.show("Steam Controller", 520, "Not now", allow) {
            message("Android connects the Steam Controller as a mouse and a keyboard, so games can't see it as a controller.",
                    "Pocket Foundry can talk to it over Bluetooth instead, with Android's permission to connect to nearby " +
                    "devices. Outside the game it stays a mouse and a keyboard.")
        }
    }

    companion object {
        fun wanted(context: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !Settings(context).askedBluetooth &&
            !SteamController.permitted(context) && SteamController.seen(context)
    }
}
