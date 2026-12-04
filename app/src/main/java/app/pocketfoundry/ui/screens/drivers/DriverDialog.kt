package app.pocketfoundry.ui.screens.drivers

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.TypefaceSpan
import android.view.View
import android.widget.TextView
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.drivers.Catalog
import app.pocketfoundry.core.drivers.DriverCheck
import app.pocketfoundry.core.drivers.DriverImport
import app.pocketfoundry.core.drivers.DriverRecords
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Drivers.Driver
import app.pocketfoundry.core.drivers.Gpu
import app.pocketfoundry.core.drivers.Route
import app.pocketfoundry.core.game.Session
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.background
import app.pocketfoundry.ui.kit.Arrow
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Progress
import app.pocketfoundry.ui.kit.SelectableList
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.WRAP
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.listAndDetails
import app.pocketfoundry.ui.kit.pad
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.say
import app.pocketfoundry.ui.kit.shown
import app.pocketfoundry.ui.kit.statusLine
import app.pocketfoundry.ui.kit.withNote
import java.util.Locale

class DriverDialog(private val launcher: LauncherActivity) {
    private val host = launcher.host
    private val paths = Paths(launcher)
    private val list = SelectableList<String>(launcher, ROW_PAD, ::view)
    private val details = DriverDetails(launcher)
    private var viewing = ""
    // Each job chooses its driver when it ends: two at once could choose the one tapped first.
    private var busy = false

    private val useButton = button(launcher, "Use", Tone.GREEN) { use(viewing) }
    private val removeButton = button(launcher, "Remove") { remove(viewing) }
    private val checkButton = button(launcher, "Check") { checkDriver(viewing) }
    private val importButton = button(launcher, "Import") { launcher.pickFiles { if (host.isOpen) import(it.first()) } }
    private val status = statusLine(launcher, "Applies when Factorio next starts.")
    private val downloading = Progress(launcher)

    fun show() {
        status.shown = Session.inGame
        viewing = Drivers.chosen(launcher)
        val phone = listOfNotNull(Gpu.name, "Android ${Catalog.android}").joinToString(" · ")
        val title = withNote(TITLE, phone, Factorio.FAINT, 15, gap = "   ")
        host.show(title, WIDTH, "Close", importButton, removeButton, checkButton, useButton,
                  titleLongPress = ::toggleTestDrivers) {
            listAndDetails(list, LIST_WIDTH, details.view, PANES_HEIGHT)
            add(status)
            add(downloading.view)
        }
        downloading.view.shown = false
        listDrivers()
    }

    private fun listDrivers() {
        val chosen = Drivers.chosen(launcher)
        val drivers = Drivers.all(launcher)
        if (drivers.none { it.id == viewing }) viewing = chosen
        list.clear()
        if (!Drivers.downloads(launcher)) list.addBox(downloadsOff())
        val sections = listOf(
            "For your GPU" to drivers.filter(Drivers::forThisGpu),
            "To try" to drivers.filter(Drivers::toTry),
            "For any GPU" to drivers.filter { Route.of(it).anyGpu },
            "Imported" to drivers.filter { it.origin == Drivers.Origin.IMPORTED },
        ).filter { it.second.isNotEmpty() }
        for ((section, members) in sections) {
            list.addHeading(section)
            for (driver in members.sortedBy { it.entry?.priority ?: 0 }) {
                val chip = stateChip(launcher).apply { paint(DriverState.of(launcher, paths, driver, chosen)) }
                list.addRow(driver.id, nameAndVersion(driver), chip, titleLines = 2)
            }
        }
        view(viewing)
    }

    private fun downloadsOff() = row(launcher) {
        val text = withNote("Downloads are off", "More drivers from GitHub, outside F-Droid's checks", NOTE, 12,
            gap = "\n")
        add(label(launcher, text, 15f, Color.BLACK, 600), 0, WRAP, weight = 1f)
        lateinit var turnOn: View
        turnOn = button(launcher, "Turn on", Tone.GREEN, Arrow.RIGHT, size = 15f) {
            turnOn.isEnabled = false
            downloading.show("Fetching the driver list", 0f)
            downloading.view.shown = true
            launcher.turnOnDriverDownloads({ text, done -> downloading.show(text, done) }) {
                downloading.view.shown = false
                listDrivers()
            }
        }
        add(turnOn, height = 38, start = 8)
    }

    private fun nameAndVersion(driver: Driver): CharSequence =
        SpannableStringBuilder(withNote(driver.name, Drivers.version(launcher, driver), NOTE, 12, gap = "\n")).apply {
            setSpan(TypefaceSpan(Factorio.font(launcher, 400)), driver.name.length + 1, length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

    private fun view(id: String) {
        viewing = id
        list.select(id)
        val driver = Drivers.find(launcher, id) ?: return
        val inUse = id == Drivers.chosen(launcher)
        val downloaded = isDownloaded(paths, driver)
        details.show(driver)
        useButton.text = when {
            inUse -> "In use"
            !downloaded && Drivers.toTry(driver) -> "Try"
            !downloaded -> "Download"
            else -> "Use"
        }
        useButton.isEnabled = !busy && !inUse && Drivers.fits(driver)
        removeButton.shown = driver.origin != Drivers.Origin.APP && downloaded
        removeButton.isEnabled = !busy
        // The check's program has nothing to try on MobileGlues, only to time.
        checkButton.shown = downloaded && Route.of(paths, id).let { it.checked || it == Route.MOBILEGLUES }
        checkButton.isEnabled = !busy && !Session.inGame
    }

    private fun use(id: String) {
        val entry = Drivers.pending(launcher, id).takeIf { DriverImport.downloaded(paths, id) == null }
        if (entry != null && !Drivers.downloads(launcher)) {
            return status.say("Driver downloads are off: turn them on above.", error = true)
        }
        val name = Drivers.name(launcher, id)
        working(if (entry != null) "Downloading $name" else "Checking $name")
        background("driver-use", {
            if (entry != null) DriverImport.download(launcher, entry) { step("Downloading $name", it / 100f) }
            if (Route.of(paths, id).checked && DriverCheck.kept(launcher, id) == null) {
                Session.checkDriver(launcher, id, ::step)
            }
            DriverCheck.kept(launcher, id)?.passed != false
        }) { result ->
            busy = false
            downloading.view.shown = false
            checkButton.isEnabled = !Session.inGame
            result.onSuccess { plays ->
                if (plays || Settings(launcher).testDrivers) {
                    status.say(if (plays) "$name is ready." else "$name didn't pass the check: chosen as a test driver.")
                    choose(id)
                } else {
                    status.say("$name can't play on this phone: ${DriverCheck.kept(launcher, id)?.brief}. Logs has the check.",
                               error = true)
                    view(id)
                }
            }.onFailure {
                status.say("$name isn't ready: ${it.message ?: "see Logs"}", error = true)
                view(id)
            }
        }
    }

    private fun checkDriver(id: String) {
        working("Checking ${Drivers.name(launcher, id)}")
        background("driver-check", { Session.checkDriver(launcher, id, ::step) }) { result ->
            busy = false
            downloading.view.shown = false
            status.say(result.fold({ "${it.brief}. Logs has the details." },
                                   { it.message ?: "The check didn't run. See Logs." }),
                       error = result.isFailure || result.getOrNull()?.passed == false)
            // A check can unpack a new runtime, under which past games don't count.
            listDrivers()
        }
    }

    private fun working(text: String) {
        busy = true
        useButton.isEnabled = false
        checkButton.isEnabled = false
        removeButton.isEnabled = false
        status.shown = false
        downloading.show(text, 0f)
        downloading.view.shown = true
    }

    private fun step(text: String, done: Float) = launcher.runOnUiThread { downloading.show(text, done) }

    private fun choose(id: String) {
        Drivers.choose(launcher, id)
        listDrivers()
    }

    private fun remove(id: String) {
        Drivers.remove(launcher, id)
        viewing = ""
        listDrivers()
    }

    private fun toggleTestDrivers() {
        val settings = Settings(launcher)
        settings.testDrivers = !settings.testDrivers
        listDrivers()
        status.say(if (settings.testDrivers) "Test drivers shown." else "Test drivers hidden.")
    }

    private fun import(uri: Uri) {
        busy = true
        removeButton.isEnabled = false
        importButton.isEnabled = false
        status.say("Checking the driver…")
        background("driver", { DriverImport.import(launcher, uri) }) { result ->
            importButton.isEnabled = true
            busy = false
            status.say(result.fold({ "Added ${it.name}." }, { it.message ?: "That didn't work. See Logs." }),
                       error = result.isFailure)
            result.onSuccess { viewing = it.id; choose(it.id) }.onFailure { listDrivers() }
        }
    }

    private companion object {
        const val TITLE = "Graphics driver"
        const val NOTE = 0xFF2A2A2A.toInt()
        const val WIDTH = 880
        const val LIST_WIDTH = 340
        const val PANES_HEIGHT = 330
        const val ROW_PAD = 11
    }
}

internal class DriverState(val text: String, val face: Int, val ink: Int) {
    companion object {
        private const val CHIP = 0xFF555455.toInt()
        private const val CHIP_INK = 0xFFE6E1DA.toInt()
        private const val TRY_INK = 0xFF3A2508.toInt()
        private const val UPDATE_INK = 0xFF10303D.toInt()

        fun of(context: Context, paths: Paths, driver: Driver, chosen: String): DriverState {
            val outcome = DriverRecords(context).outcome(driver.id)
            val downloaded = isDownloaded(paths, driver)
            return when {
                driver.id == chosen -> DriverState("In use", Tone.GREEN.face, Tone.GREEN.dark)
                outcome == Drivers.Outcome.DIDNT_START -> DriverState("Didn't start", Tone.RED.face, Tone.RED.dark)
                outcome == Drivers.Outcome.FAILED -> DriverState("Failed", Tone.RED.face, Tone.RED.dark)
                !downloaded && Drivers.toTry(driver) -> DriverState("To try", Factorio.BAR, TRY_INK)
                !downloaded -> DriverState(downloadSize(driver.entry) ?: "Download", CHIP, CHIP_INK)
                Drivers.pending(context, driver.id) != null -> DriverState("Update", Factorio.LINK, UPDATE_INK)
                else -> DriverState("Ready", CHIP, CHIP_INK)
            }
        }
    }
}

internal fun stateChip(context: Context) = label(context, "", 12f, weight = 600).apply { pad(6, 2) }

internal fun TextView.paint(state: DriverState) {
    text = state.text
    setBackgroundColor(state.face)
    setTextColor(state.ink)
}

internal fun isDownloaded(paths: Paths, driver: Driver) =
    driver.origin != Drivers.Origin.CATALOG || DriverImport.downloaded(paths, driver.id) != null

internal fun downloadSize(entry: Catalog.Entry?) =
    entry?.size?.takeIf { it > 0 }?.let { "%.1f MB".format(Locale.ROOT, it / 1e6) }
