package app.pocketfoundry.ui.screens.launcher

import androidx.core.graphics.drawable.toDrawable
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.game.GameEnding
import app.pocketfoundry.core.game.Session
import app.pocketfoundry.core.saves.Saves
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.ui.kit.Arrow
import app.pocketfoundry.ui.kit.BUTTON_HEIGHT
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Fitting
import app.pocketfoundry.ui.kit.Frame
import app.pocketfoundry.ui.kit.MATCH
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.WRAP
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.capped
import app.pocketfoundry.ui.kit.column
import app.pocketfoundry.ui.kit.groove
import app.pocketfoundry.ui.kit.heading
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.message
import app.pocketfoundry.ui.kit.pad
import app.pocketfoundry.ui.kit.panel
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.shown
import app.pocketfoundry.ui.kit.spacer
import app.pocketfoundry.ui.kit.stack
import app.pocketfoundry.ui.kit.withNote
import app.pocketfoundry.ui.screens.saves.SavePicture
import app.pocketfoundry.ui.screens.saves.SavesDialog
import app.pocketfoundry.ui.screens.saves.SteamCloudDialog
import app.pocketfoundry.ui.screens.saves.savedAgo
import app.pocketfoundry.ui.screens.saves.whenSaved
import app.pocketfoundry.ui.screens.saves.whenSavedShort
import java.io.File

class HomeScreen(private val launcher: LauncherActivity) {
    private val paths = Paths(launcher)
    private val title = heading(launcher, "Pocket Foundry")
    private val continueSave = button(launcher, "Continue", Tone.GREEN, size = 17f) { Saves.newest(paths)?.let(launcher::play) }
    private val resume = button(launcher, "Resume", Tone.GREEN, size = 17f, onClick = launcher::showGame)
    private val mainMenu = button(launcher, "Main menu") { launcher.play(null) }
    private val steamCloud = CloudButton(launcher) { SteamCloudDialog(launcher).show() }
    private val settings = button(launcher, "Settings") { launcher.showSettings(true) }
    private val logs = button(launcher, "Logs") { LogActivity.open(launcher) }
    private val quit = button(launcher, "Quit", Tone.RED, Arrow.LEFT) { confirmQuit() }
    private val groove = groove(launcher)
    private val settingsGroove = groove(launcher)
    private val footerLeft = label(launcher, "", 15f, weight = 700).capped(2)
    private val footerRight = label(launcher, "", 15f, weight = 700)
    private val report = button(launcher, "Report it") { LogActivity.open(launcher, report = true) }
    private val footer = stack(launcher, Frame.SHALLOW) {
        add(row(launcher) {
            pad(horizontal = 8, vertical = 6)
            add(footerLeft, width = 0, weight = 1f)
            add(footerRight)
        })
    }
    private val card = SaveCard(launcher)
    private val recentSaves = Fitting(launcher)
    private val recentTitle = label(launcher, "Recent", 13f, Factorio.MUTED, 600)
    private val noSaves = label(launcher, "No saves yet: tap Main menu to start a new game in Factorio.", 13f, Factorio.MUTED)
    private val recent = column(launcher, gap = 2) {
        // A word alone was too small to hit.
        add(row(launcher) {
            add(recentTitle, width = 0, weight = 1f)
            add(label(launcher, "All saves ›", 13f, Factorio.LINK, 600))
        }.apply {
            pad(6, 3)
            background = pressable()
            setOnClickListener { SavesDialog(launcher).show() }
        }, top = 2)
        add(noSaves.apply { pad(6, 3) })
        add(recentSaves, height = 0, weight = 1f)
    }
    private var recentOf: List<String>? = null
    private lateinit var inGameGap: View

    val view: View = FrameLayout(launcher).apply {
        add(panel(launcher, title) {
            add(stack(launcher, Frame.DEEP, padding = 8, gap = 4) {
                for (button in listOf(continueSave, resume)) add(button, height = BUTTON_HEIGHT)
                add(groove, height = 3)
                add(mainMenu, height = 40)
                add(settingsGroove, height = 3)
                for (button in listOf(settings, logs, report)) add(button, height = 40)
                add(recent, height = 0, weight = 1f)
                inGameGap = spacer()
                add(quit, WRAP, 40)
            }, height = 0, weight = 1f)
            add(footer)
        }, 288, MATCH, start = 24, top = 16, bottom = 16)
        add(steamCloud.view, WRAP, WRAP, Gravity.END or Gravity.TOP, end = 24, top = 16)
        add(card.view, 256, WRAP, Gravity.END or Gravity.BOTTOM, end = 24, bottom = 16)
    }

    fun update(busy: String?, error: String?) {
        val inGame = Session.inGame
        val saves = Saves.all(paths)
        val save = saves.firstOrNull()
        title.text = busy ?: when (Session.state) {
            Session.State.QUITTING -> "Quitting…"
            Session.State.RUNNING, Session.State.PAUSED -> "Paused"
            Session.State.STOPPED -> "Pocket Foundry"
        }
        continueSave.shown = !inGame && save != null
        if (save != null) continueSave.text = withNote("Continue  ", save.nameWithoutExtension, Tone.GREEN.dark, 14, gap = "")
        resume.shown = inGame
        quit.shown = inGame
        groove.shown = inGame || save != null
        mainMenu.shown = !inGame
        settingsGroove.shown = !inGame
        showCloud(busy)
        val idle = busy == null
        for (b in listOf(continueSave, mainMenu, settings)) b.isEnabled = idle
        for (b in listOf(resume, quit)) b.isEnabled = idle && Session.live
        card.update(save, inGame)
        recent.shown = !inGame
        inGameGap.shown = inGame
        noSaves.shown = saves.isEmpty()
        if (!inGame) showRecent(saves.drop(1), idle)

        val ending = Session.lastGame?.takeIf { error == null && !inGame }
        val failure = error ?: ending?.let { GameEnding.describe(launcher, it, advise = true) }
        report.shown = ending?.failure != null || ending?.closedBy != null
        footerLeft.setTextColor(if (failure != null) Factorio.ERROR else Factorio.TEXT)
        footerLeft.textSize = if (failure != null) 13f else 15f
        footer.shown = failure != null || inGame
        val (left, right) = when {
            failure != null -> failure to ""
            inGame -> "Last saved" to (save?.let { savedAgo(it, short = true) } ?: "Never")
            else -> "" to ""
        }
        footerLeft.text = left
        footerRight.text = right
    }

    fun showCloud(busy: String?) = steamCloud.update(shown = !Session.inGame, idle = busy == null)

    private fun showRecent(saves: List<File>, idle: Boolean) {
        recentTitle.text = if (saves.isEmpty()) "Saves" else "Recent"
        val key = saves.map(Saves::previewKey) + idle.toString()
        if (key == recentOf) return
        recentOf = key
        recentSaves.removeAllViews()
        for (save in saves.take(RECENT_MOST)) recentSaves.addView(recentRow(save, idle))
    }

    private fun recentRow(save: File, idle: Boolean) = row(launcher) {
        add(label(launcher, save.nameWithoutExtension, 14f).capped(1), width = 0, weight = 1f)
        add(label(launcher, whenSavedShort(launcher, save), 13f, Factorio.FAINT), start = 8)
    }.apply {
        pad(6, 3)
        background = pressable()
        isEnabled = idle
        alpha = if (idle) 1f else 0.5f
        setOnClickListener { launcher.play(save) }
    }

    private fun pressable() = RippleDrawable(ColorStateList.valueOf(Factorio.INSET_LIGHT), null, Color.WHITE.toDrawable())

    private fun confirmQuit() {
        val save = Saves.newest(paths)
        val host = launcher.host
        val quit = button(launcher, "Quit", Tone.GREEN, Arrow.RIGHT) {
            host.close()
            Session.quit()
        }
        host.show("Quit Factorio?", 440, "Cancel", quit) {
            message(save?.let { "Last saved " + savedAgo(it) } ?: "Nothing has been saved yet.",
                    if (save != null) "Anything after that is lost." else "This game's progress is lost.")
        }
    }
}

private const val RECENT_MOST = 6

private class SaveCard(private val context: Context) {
    private val name = heading(context, "", 17f).capped(1)
    private val time = label(context, "", 13f, Factorio.MUTED)
    private val picture = SavePicture(context, sample = 3, 118)

    val view: View = stack(context, Frame.PANEL, padding = 4, gap = 6) {
        add(row(context) {
            pad(horizontal = 2, vertical = 0)
            add(name, width = 0, weight = 1f)
            add(time)
        })
        add(picture.view)
    }

    fun update(save: File?, inGame: Boolean) {
        view.shown = save != null
        if (save == null) return
        name.text = save.nameWithoutExtension
        time.text = if (inGame) "Paused" else whenSaved(context, save)
        picture.show(save)
    }
}
