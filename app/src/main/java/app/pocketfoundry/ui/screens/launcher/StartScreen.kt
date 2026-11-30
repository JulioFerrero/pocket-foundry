package app.pocketfoundry.ui.screens.launcher

import android.view.View
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.ui.kit.Progress
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.panel

class StartScreen(launcher: LauncherActivity) {
    private val progress = Progress(launcher)

    val view: View = panel(launcher, "Getting ready") { add(progress.view) }

    fun show(text: String, done: Float) = progress.show(text, done)
}
