package app.pocketfoundry.ui.screens.drivers

import android.graphics.Color
import android.net.Uri
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.TypefaceSpan
import android.view.View
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.drivers.Catalog
import app.pocketfoundry.core.drivers.DriverCheck
import app.pocketfoundry.core.drivers.DriverImport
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
import app.pocketfoundry.ui.kit.dialogWidth
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.listAndDetails
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.say
import app.pocketfoundry.ui.kit.shown
import app.pocketfoundry.ui.kit.statusLine
import app.pocketfoundry.ui.kit.withNote

class DriverDialog(private val launcher: LauncherActivity) {
    private val host = launcher.host
    private val paths = Paths(launcher)
    private val list = SelectableList<String>(launcher, ROW_PAD, ::view)
    private val details = DriverDetails(launcher)
    private var viewing = ""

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
        host.show(title, launcher.dialogWidth(WIDTH), "Close", importButton, removeButton, checkButton, useButton,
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
        useButton.isEnabled = !inUse && Drivers.fits(driver)
        removeButton.shown = driver.origin != Drivers.Origin.APP && downloaded
        // The check's program has nothing to try on MobileGlues, only to time.
        checkButton.shown = downloaded && Route.of(paths, id).let { it.checked || it == Route.MOBILEGLUES }
        checkButton.isEnabled = !Session.inGame
    }

    private fun use(id: String) {
        val entry = Drivers.pending(launcher, id).takeIf { DriverImport.downloaded(paths, id) == null }
        if (entry != null && !Drivers.downloads(launcher)) {
            return status.say("Driver downloads are off: turn them on above.", error = true)
        }
        val name = Drivers.name(launcher, id)
        working(if (entry != null) "Downloading $name" else "Checking $name")
        background("driver-use", {
            if (entry != null) Drivers.download(launcher, entry) { step("Downloading $name", it / 100f) }
            if (Route.of(paths, id).checked && DriverCheck.passed(launcher, id) == null) {
                Session.checkDriver(launcher, id, ::step)
            }
            DriverCheck.passed(launcher, id) != false
        }) { result ->
            downloading.view.shown = false
            checkButton.isEnabled = !Session.inGame
            result.onSuccess { plays ->
                if (plays || Settings(launcher).testDrivers) {
                    status.say(if (plays) "$name is ready." else "$name didn't pass the check: chosen as a test driver.")
                    choose(id)
                } else {
                    status.say("$name can't play on this phone: ${DriverCheck.brief(launcher, id)}. Logs has the check.",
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
            downloading.view.shown = false
            status.say(result.fold({ "${DriverCheck.brief(it)}. Logs has the details." },
                                   { it.message ?: "The check didn't run. See Logs." }),
                       error = result.isFailure || result.getOrNull()?.let(DriverCheck::passed) == false)
            // A check can unpack a new runtime, under which past games don't count.
            listDrivers()
        }
    }

    private fun working(text: String) {
        useButton.isEnabled = false
        checkButton.isEnabled = false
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
        removeButton.isEnabled = false
        importButton.isEnabled = false
        status.say("Checking the driver…")
        background("driver", { DriverImport.import(launcher, uri) }) { result ->
            importButton.isEnabled = true
            removeButton.isEnabled = true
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
