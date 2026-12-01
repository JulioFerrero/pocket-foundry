package app.pocketfoundry.ui.screens.launcher

import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.drivers.GraphicsDefaults
import app.pocketfoundry.core.game.MemoryNeed
import app.pocketfoundry.core.game.Session
import app.pocketfoundry.core.runtime.DebugEnv
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.Settings.SpriteQuality
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.message
import java.io.File
import java.util.Locale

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
