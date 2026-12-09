package app.pocketfoundry.ui.screens.drivers

import androidx.core.view.isNotEmpty
import androidx.core.view.isEmpty
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.widget.doAfterTextChanged
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.drivers.Catalog
import app.pocketfoundry.core.drivers.DriverCheck
import app.pocketfoundry.core.drivers.DriverRecords
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Drivers.Driver
import app.pocketfoundry.core.drivers.Gpu
import app.pocketfoundry.core.drivers.Route
import app.pocketfoundry.core.drivers.SpeedTest
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.X11Prefs
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Frame
import app.pocketfoundry.ui.kit.FrameTabs
import app.pocketfoundry.ui.kit.SMALL_HEIGHT
import app.pocketfoundry.ui.kit.WRAP
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.capped
import app.pocketfoundry.ui.kit.checkBox
import app.pocketfoundry.ui.kit.column
import app.pocketfoundry.ui.kit.dpi
import app.pocketfoundry.ui.kit.groove
import app.pocketfoundry.ui.kit.heading
import app.pocketfoundry.ui.kit.immersive
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.link
import app.pocketfoundry.ui.kit.pad
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.scrollPane
import app.pocketfoundry.ui.kit.shown
import app.pocketfoundry.ui.kit.spacer
import app.pocketfoundry.ui.kit.stack
import app.pocketfoundry.ui.kit.textField
import app.pocketfoundry.ui.kit.withNote

class DriverDetails(private val launcher: LauncherActivity) {
    private val paths = Paths(launcher)
    private var driverId = ""

    private val running = column(launcher)
    private val about = column(launcher)
    private val settings = column(launcher)
    private val panes = listOf(running, about, settings).map(::scrollPane)
    private val tabs = FrameTabs(launcher, listOf("Running", "About", "Settings"), Frame.DEEP, vertical = false, ::showTab)

    private val name = heading(launcher, "", 20f)
    private val chip = stateChip(launcher)
    private val version = label(launcher, "", 14f, Factorio.MUTED).capped(1)

    private val facts = column(launcher, gap = FACT_GAP)
    private val byline = row(launcher) {}
    private val text = label(launcher, "", 14f)
    private val tested = row(launcher) {}
    private val footer = label(launcher, "", 13f, Factorio.FAINT).capped(2)

    private val checkboxes = column(launcher, gap = 6)
    private val options = optionsField()

    val view: View = column(launcher) {
        add(tabs, WRAP, WRAP)
        add(stack(launcher, Frame.DEEP, padding = 10) {
            add(row(launcher, Gravity.CENTER_VERTICAL) {
                add(name)
                add(chip, start = 10)
            }, top = 4)
            add(version, top = 1)
            for (pane in panes) add(pane, height = 0, weight = 1f)
        }, height = 0, weight = 1f).apply { (layoutParams as MarginLayoutParams).topMargin = -launcher.dpi(FrameTabs.OVERLAP) }
    }

    init {
        running.add(facts, top = 14)
        about.apply {
            add(byline, top = 12)
            add(text, top = 6)
            add(tested, top = 10)
            add(View(launcher), height = 0, weight = 1f)
            add(groove(launcher), height = 2, top = 10)
            add(footer, top = 6)
        }
        settings.apply {
            add(checkboxes, top = 12)
            add(section("Options"), top = 14)
            add(stack(launcher, Frame.SHALLOW, padding = 4) { add(options) }, top = 5)
            add(label(launcher, "For testing: NAME=value pairs, set when the game starts.", 13f, Factorio.FAINT),
                top = 4)
            add(View(launcher), height = 0, weight = 1f)
            add(row(launcher) {
                spacer()
                add(button(launcher, "Reset", size = 14f) { reset() }, height = SMALL_HEIGHT)
            })
        }
        showTab(0)
    }

    fun show(driver: Driver) {
        driverId = driver.id
        val chosen = Drivers.chosen(launcher)
        val downloaded = isDownloaded(paths, driver)
        name.text = driver.name
        chip.paint(DriverState.of(launcher, paths, driver, chosen))
        val build = when {
            driver.origin != Drivers.Origin.CATALOG -> null
            !downloaded -> "not downloaded"
            Drivers.pending(launcher, driverId) != null -> "newer build next game"
            else -> "up to date"
        }
        version.text = listOfNotNull(Drivers.version(launcher, driver).ifEmpty { null }, build).joinToString(" · ")
        showRunning(driver, inUse = driverId == chosen)
        showAbout(driver, downloaded)
        showSettings(driver)
    }

    private fun showTab(tab: Int) {
        panes.forEachIndexed { i, pane -> pane.shown = i == tab }
    }

    private fun section(title: String) = label(launcher, title, 13f, Factorio.MUTED, 600)

    private fun optionsField() = textField(launcher, "NAME=value …", 13f).apply {
        typeface = Typeface.MONOSPACE
        imeOptions = imeOptions or EditorInfo.IME_ACTION_DONE
        doAfterTextChanged { DriverRecords(launcher).setOptions(driverId, it?.toString().orEmpty().trim()) }
        setOnEditorActionListener { view, _, _ ->
            view.clearFocus()
            launcher.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
            launcher.immersive()
            true
        }
    }

    private fun showRunning(driver: Driver, inUse: Boolean) {
        facts.removeAllViews()
        val id = driver.id
        val check = DriverCheck.kept(launcher, id)
        if (driver.origin == Drivers.Origin.CATALOG && !Route.of(driver).anyGpu) {
            val fixes = Catalog.fixesFor(Catalog.get(launcher), id, Gpu.name, Catalog.android)
            fact("Fix", fixes.joinToString(", ") { it.name }.ifEmpty { "None needed" })
        }
        if (Route.of(paths, id, driver.entry).checked) {
            fact("Driver check", check?.brief ?: "Not checked yet")
        }
        check?.speed?.takeIf { it.isNotEmpty() }?.let { fact("Speed test", SpeedTest.summary(it)) }
        if (inUse) fact("Resolution", resolution(id))
        when (Drivers.compression(paths, id, check?.gpuCompresses)) {
            Drivers.Compression.CPU -> fact("Textures", "Compressed by the CPU")
            Drivers.Compression.NONE -> fact("Textures", "Not compressed")
            Drivers.Compression.ASTC -> fact("Textures", "ASTC, made from the game's own sprites")
            Drivers.Compression.GPU -> {}
        }
        val offered = driver.entry?.settings.orEmpty()
        if (offered.isNotEmpty()) {
            val ticked = DriverRecords(launcher).settings(id)
            fact("Settings", offered.filter { it.id in ticked }.joinToString(", ") { it.label }.ifEmpty { "Default" })
        }
        DriverRecords(launcher).options(id).takeIf { it.isNotEmpty() }?.let { fact("Options", it) }
        if (facts.isEmpty()) facts.add(label(launcher, "Nothing else runs with it.", 14f, Factorio.FAINT))
    }

    private fun fact(what: String, value: CharSequence) = facts.add(row(launcher, Gravity.TOP) {
        add(label(launcher, what, 15f, Factorio.FAINT), FACT_LABEL, WRAP)
        add(label(launcher, value, 15f), 0, WRAP, weight = 1f)
    })

    private fun resolution(id: String): CharSequence {
        val x11 = X11Prefs(launcher)
        val settings = Settings(launcher)
        val (width, height) = x11.gameSize(x11.resolutionScale)
        val default = x11.resolutionScale == x11.defaultResolutionScale
        val why = when {
            !settings.graphicsChosen && settings.graphicsDriver == id &&
                DriverCheck.kept(launcher, id)?.speed.orEmpty().isNotEmpty() ->
                if (default) "speed test kept the default" else "lowered by the speed test"
            default -> "default"
            settings.graphicsChosen -> "your choice"
            else -> null
        }
        val size = "$width × $height"
        return if (why == null) size else withNote(size, "· $why", Factorio.FAINT, 13, gap = " ")
    }

    private fun showAbout(driver: Driver, downloaded: Boolean) {
        val entry = driver.entry
        showByline(driver)
        text.text = when {
            Drivers.toTry(driver) ->
                "Not tried on your ${Gpu.name} yet: it was made for ${entry?.forGpus}. " + driver.about
            else -> driver.about.ifEmpty { "A driver you imported." }
        }
        val phones = entry?.tested.orEmpty().filter { it.result == "plays" || it.result == "menu" }
            .distinctBy { it.phone }
        tested.shown = phones.isNotEmpty()
        tested.removeAllViews()
        tested.add(section("Tested on"))
        for (test in phones.take(MAX_TAGS)) tested.add(tag(test.phone), start = 6)
        if (phones.size > MAX_TAGS) {
            tested.add(label(launcher, "+${phones.size - MAX_TAGS}", 13f, Factorio.FAINT), start = 8)
        }
        footer.text = footer(driver, entry, downloaded)
    }

    private fun showByline(driver: Driver) {
        byline.removeAllViews()
        val entry = driver.entry
        when {
            entry != null -> {
                byline.add(label(launcher, "by ", 13f, Factorio.FAINT))
                byline.add(link(launcher, entry.madeBy, entry.source, 13f))
                if (entry.mesa.isNotEmpty() && entry.version != entry.mesa) {
                    byline.add(label(launcher, " · on Mesa ${entry.mesa.substringBefore('-')}", 13f, Factorio.FAINT))
                }
            }
            // MaliBridge's licence asks for this credit wherever the app shows credits.
            Drivers.isPhone(driver.id) -> byline.add(link(launcher, "Uses MaliBridge by ASEbrahim", MALIBRIDGE, 13f))
            else -> byline.add(label(launcher, "Imported from ${driver.file}", 13f, Factorio.FAINT).capped(1))
        }
    }

    private fun tag(text: String) = label(launcher, text, 13f).apply {
        setBackgroundColor(Factorio.INSET_LIGHT)
        pad(9, 2)
    }

    private fun footer(driver: Driver, entry: Catalog.Entry?, downloaded: Boolean): String {
        val lastGame = when (DriverRecords(launcher).outcome(driver.id)) {
            Drivers.Outcome.RAN -> "ran fine"
            Drivers.Outcome.STOPPED -> "stopped unexpectedly"
            Drivers.Outcome.DIDNT_START -> "didn't start"
            Drivers.Outcome.FAILED -> "lost the GPU or crashed"
            null -> "not tried yet"
        }
        return listOfNotNull(downloadSize(entry)?.takeIf { downloaded }, "Last game: $lastGame").joinToString(" · ")
    }

    private fun showSettings(driver: Driver) {
        checkboxes.removeAllViews()
        val ticked = DriverRecords(launcher).settings(driver.id)
        for (setting in driver.entry?.settings.orEmpty()) {
            checkboxes.add(row(launcher) {
                add(label(launcher, setting.label, 14f), 0, WRAP, weight = 1f)
                add(checkBox(launcher, setting.id in ticked) {
                    DriverRecords(launcher).setSetting(driver.id, setting.id, it)
                    showRunning(driver, driver.id == Drivers.chosen(launcher))
                })
            })
            if (setting.about.isNotEmpty()) checkboxes.add(label(launcher, setting.about, 13f, Factorio.FAINT))
        }
        checkboxes.shown = checkboxes.isNotEmpty()
        options.setText(DriverRecords(launcher).options(driver.id))
    }

    private fun reset() {
        DriverRecords(launcher).setOptions(driverId, "")
        val driver = Drivers.find(launcher, driverId) ?: return
        for (setting in driver.entry?.settings.orEmpty()) DriverRecords(launcher).setSetting(driverId, setting.id, false)
        show(driver)
    }

    private companion object {
        const val MALIBRIDGE = "https://github.com/ASEbrahim/MaliBridge"
        const val MAX_TAGS = 2
        const val FACT_LABEL = 118
        const val FACT_GAP = 9
    }
}
