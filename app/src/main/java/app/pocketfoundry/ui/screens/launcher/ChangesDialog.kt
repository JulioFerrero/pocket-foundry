package app.pocketfoundry.ui.screens.launcher

import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.game.AutoChanges
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Frame
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.stack

/**
 * After a game that ended badly, or a driver that couldn't play: what the app changed for the next game by itself
 * (AutoChanges), from what to what, and why. Shown once; it stays unless the player puts back what they had.
 */
class ChangesDialog(private val launcher: LauncherActivity, private val change: AutoChanges.Change) {
    fun show() {
        AutoChanges.shown(launcher)
        // Back puts back what they had; Keep, or a tap beside it, keeps the change.
        val keep = button(launcher, "Keep", tone = Tone.GREEN, size = 15f) { launcher.host.close() }
        val driverChanged = change.before.driver != change.after.driver
        launcher.host.show("Changed for the next game", DIALOG_DP, "Put back", keep, onBack = {
            AutoChanges.putBack(launcher, change)
            launcher.refresh()
        }) {
            add(label(launcher, "${change.why} The next game tries what's below, which may play better.", 15f))
            add(stack(launcher, Frame.DEEP, padding = 10, gap = 6) {
                if (driverChanged) add(line("Driver", driverName(change.before.driver), driverName(change.after.driver)))
                if (change.before.sprites != change.after.sprites)
                    add(line("Sprite quality", Settings.spriteName(change.before.sprites), Settings.spriteName(change.after.sprites)))
            }, top = 10)
            if (driverChanged && !Settings(launcher).graphicsChosen)
                add(label(launcher, "Resolution and graphics follow the new driver's speed test.", 13f, Factorio.FAINT), top = 8)
            add(label(launcher, "Keep it, or put back what you had.", 13f, Factorio.MUTED), top = 8)
        }
    }

    /** "Driver   Phone's OpenGL ES -> Phone's Vulkan". */
    private fun line(what: String, from: String, to: String) = row(launcher) {
        add(label(launcher, what, 15f, weight = 600), width = NAME_DP)
        add(label(launcher, from, 15f, Factorio.MUTED))
        add(label(launcher, "  ->  ", 15f, Factorio.FAINT))
        add(label(launcher, to, 15f))
    }

    private fun driverName(id: String) = Drivers.find(launcher, id)?.name ?: id

    private companion object {
        const val DIALOG_DP = 560
        const val NAME_DP = 130
    }
}
