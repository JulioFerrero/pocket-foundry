package app.pocketfoundry.ui.screens.launcher

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import app.pocketfoundry.core.controller.SteamController
import app.pocketfoundry.core.controller.gamepads
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Gpu
import app.pocketfoundry.core.drivers.GraphicsDefaults
import app.pocketfoundry.core.game.FactorioConfig
import app.pocketfoundry.core.game.Session
import app.pocketfoundry.core.logs.GameResults
import app.pocketfoundry.core.logs.Reports
import app.pocketfoundry.core.saves.GameFilesProvider
import app.pocketfoundry.core.steam.SteamAchievementBridge
import app.pocketfoundry.core.steam.SteamPresence
import app.pocketfoundry.core.steam.SteamState
import app.pocketfoundry.core.system.GITHUB
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Phone
import app.pocketfoundry.core.runtime.Runtime
import app.pocketfoundry.core.system.ResolutionScale
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.Settings.Consent
import app.pocketfoundry.core.system.Settings.Overlay
import app.pocketfoundry.core.system.Settings.ScreenControls
import app.pocketfoundry.core.system.Settings.SpriteQuality
import app.pocketfoundry.core.system.Settings.Touch
import app.pocketfoundry.core.system.WEBSITE
import app.pocketfoundry.core.system.X11Prefs
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.system.appVersion
import app.pocketfoundry.ui.kit.BUTTON_HEIGHT
import app.pocketfoundry.ui.kit.Choice
import app.pocketfoundry.ui.kit.Dropdown
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Frame
import app.pocketfoundry.ui.kit.MATCH
import app.pocketfoundry.ui.kit.SMALL_HEIGHT
import app.pocketfoundry.ui.kit.FrameTabs
import app.pocketfoundry.ui.kit.Slider
import app.pocketfoundry.ui.kit.WRAP
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.capped
import app.pocketfoundry.ui.kit.buttonBar
import app.pocketfoundry.ui.kit.checkBox
import app.pocketfoundry.ui.kit.column
import app.pocketfoundry.ui.kit.dpi
import app.pocketfoundry.ui.kit.heading
import app.pocketfoundry.ui.kit.keepScrollBar
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.link
import app.pocketfoundry.ui.kit.panel
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.shown
import app.pocketfoundry.ui.kit.stack
import app.pocketfoundry.ui.kit.withNote
import app.pocketfoundry.ui.controller.ControlSprites
import app.pocketfoundry.ui.controller.longPressDropdown
import app.pocketfoundry.ui.screens.drivers.DriverDialog

class SettingsScreen(private val launcher: LauncherActivity) {
    private val settings = Settings(launcher)
    private val paths = Paths(launcher)
    private val x11 = X11Prefs(launcher)
    private val note = label(launcher, "Graphics but the frame rate, detailed logs, fast start and Steam achievements " +
                             "change when Factorio next starts.", 13f, Factorio.MUTED)
    private val fastStart = label(launcher, FAST_START, 15f)
    private val shareResultsLabel = label(launcher, "", 15f)
    private val driverDownloadsLabel = label(launcher, "", 15f)
    private val steamStatusLabel = label(launcher, "", 15f)
    private val shareResults = checkBox(launcher, settings.shareResults == Consent.ON) { on ->
        settings.shareResults = if (on) Consent.ON else Consent.OFF
    }
    private val driverDownloads = checkBox(launcher, settings.driverDownloads == Consent.ON) { on ->
        if (on == (settings.driverDownloads == Consent.ON)) return@checkBox
        if (on) launcher.turnOnDriverDownloads() else settings.driverDownloads = Consent.OFF
    }
    private val steamStatus = checkBox(launcher, settings.showPlayingOnSteam) { on ->
        if (SteamState.loaded?.account == null || on == settings.showPlayingOnSteam) return@checkBox
        settings.showPlayingOnSteam = on
        SteamPresence.onSettingChanged(launcher, on)
    }
    private val resolution = Dropdown(launcher, resolutionNames()) {
        x11.resolutionScale = x11.resolutionScales[it]
        settings.graphicsChosen = true
        scalingRow.shown = ResolutionScale.canBeSharp(x11.resolutionScale)
    }
    private val scaling = Choice(launcher, listOf("Sharp", "Smooth")) {
        settings.smoothScaling = it == SMOOTH
        x11.setFiltering()
    }
    private val scalingRow by lazy { setting(noteLabel("Scaling", "smooth takes less memory"), scaling) }
    private val phone = Phone.of(launcher)
    private val recommended = button(launcher, "Recommended", size = 15f) { recommend() }
    private val lightLoading = checkBox(launcher, settings.lightLoading) { settings.lightLoading = it }
    private val soundsOnStorage = checkBox(launcher, settings.soundsOnStorage) { settings.soundsOnStorage = it }
    private val animatedButtons = checkBox(launcher, settings.animatedButtons) {
        settings.animatedButtons = it
        ControlSprites.reload()
    }
    private val steamAchievements = checkBox(launcher, settings.steamAchievements) {
        settings.steamAchievements = it
        if (!it) SteamAchievementBridge.cancelPending()
    }
    private var idle = true
    private val border = Dropdown(launcher, BORDERS.map { it.second }) {
        settings.border = BORDERS[it].first
    }
    private val interfaceScaleLabel = label(launcher, "", 15f)
    private val interfaceScale = Slider(launcher, FactorioConfig.INTERFACE_SCALES, step = 5, INTERFACE_SIZE) {
        settings.nextInterfaceScale = it
        showInterfaceScale()
    }
    private val overlayLabel = label(launcher, "", 15f)
    private val overlayChange = button(launcher, "Change", size = 15f) { OverlayDialog(launcher, ::showOverlay).show() }
    private val frameRate = Choice(launcher, Settings.FRAME_RATES.map { "$it FPS" }) {
        Runtime.setFrameRate(launcher, Settings.FRAME_RATES[it])
    }
    private val sprites = Dropdown(launcher, SpriteQuality.entries.map { it.label }) {
        settings.spriteQuality = SpriteQuality.entries[it]
        settings.graphicsChosen = true
    }
    private val graphics = Choice(launcher, listOf("Full", "Light")) {
        settings.lightGraphics = it == LIGHT
        settings.graphicsChosen = true
    }
    private val controls = Choice(launcher, listOf("Gamepad", "Mouse & keys"), width = 132) {
        settings.controls = ScreenControls.entries[it]
    }
    private val touch = Choice(launcher, listOf("Direct", "Trackpad", "Box"), width = 96) {
        settings.touch = Touch.entries[it]
        trackpadSpeedRow.shown = settings.touch != Touch.DIRECT
    }
    private val trackpadSpeed = Dropdown(launcher, Settings.TRACKPAD_SPEEDS.map(::speedName)) {
        settings.trackpadSpeed = Settings.TRACKPAD_SPEEDS[it]
    }
    private val trackpadSpeedRow by lazy { dropdownSetting("Trackpad speed", trackpadSpeed) }
    private val longPress = longPressDropdown(launcher, settings)
    private val editLayout = button(launcher, "Edit layout", size = 15f, onClick = launcher::editLayout)
    private val controllerButtons = button(launcher, "Change", size = 15f) {
        gamepads(launcher).firstOrNull()?.let { ButtonsDialog(launcher, it).show() }
    }
    // On a narrow phone the bar below has no room for it.
    private val credit = row(launcher) {
        add(link(launcher, "Pocket Foundry", WEBSITE, 13f))
        add(label(launcher, " ${launcher.appVersion()} · GPL-3.0 · ", 13f, Factorio.FAINT))
        add(link(launcher, "GitHub", GITHUB, 13f))
    }
    private val importAgain = button(launcher, "Import game", size = 15f, onClick = launcher::getGame)
    private val driver = button(launcher, "", size = 15f) { DriverDialog(launcher).show() }.capped(1).apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(launcher.dpi(14), 0, launcher.dpi(14), 0)
    }

    private val pages = listOf(graphicsPage(), interfacePage(), controlsPage(), otherPage())
    private val pageFrame = FrameLayout(launcher).apply { pages.forEach { add(it) } }
    private val tabs = FrameTabs(launcher, listOf("Graphics", "Interface", "Controls", "Other"), Frame.SHALLOW, vertical = true, ::open)

    init {
        open(0)
    }

    val view: View = panel(launcher, header()) {
        add(row(launcher, Gravity.TOP) {
            add(tabs)
            add(stack(launcher, Frame.SHALLOW, padding = 10) { add(pageFrame, height = MATCH) }, 0, MATCH, weight = 1f)
                .apply { (layoutParams as MarginLayoutParams).marginStart = -launcher.dpi(FrameTabs.OVERLAP) }
        }, height = 0, weight = 1f)
        add(buttonBar(launcher, "Back", { launcher.showSettings(false) }).apply {
            add(button(launcher, "Files", size = 15f) { GameFilesProvider.open(launcher) }, height = BUTTON_HEIGHT, start = 12)
            add(importAgain, height = BUTTON_HEIGHT, start = 4)
        })
    }

    private fun header() = row(launcher) {
        add(heading(launcher, "Settings"), width = 0, weight = 1f)
        add(note, end = 4)
        add(credit, end = 4)
    }

    private fun open(tab: Int) {
        tabs.selected = tab
        pages.forEachIndexed { i, page -> page.shown = i == tab }
    }

    private fun graphicsPage() = page(
        setting(noteLabel("This phone", phone.summary(Gpu.name)),
                FrameLayout(launcher).apply { add(recommended, WRAP, 40, Gravity.END) }),
        dropdownSetting("Resolution", resolution),
        scalingRow,
        setting("Frame rate", frameRate),
        dropdownSetting("Sprite quality", sprites),
        setting("Graphics", graphics),
        noteSetting("Light loading", "less memory, slower to load", lightLoading),
        noteSetting("Sounds on storage", "less memory, writes to storage at each start", soundsOnStorage),
        setting("Driver", driver, CONTROL_WIDTH, SMALL_HEIGHT))

    private fun interfacePage() = page(
        setting(interfaceScaleLabel, interfaceScale, SLIDER_WIDTH, SMALL_HEIGHT),
        dropdownSetting("Border", border),
        setting(overlayLabel, FrameLayout(launcher).apply { add(overlayChange, WRAP, 40, Gravity.END) }),
        checkSetting("Pause in background", settings.pauseInBackground) { settings.pauseInBackground = it })

    private fun controlsPage() = page(
        setting("Controls", controls),
        setting("Touch", touch),
        trackpadSpeedRow,
        dropdownSetting("Long press", longPress),
        checkSetting("Vibration", settings.vibration) { settings.vibration = it },
        noteSetting("Animated buttons", "more graphics memory", animatedButtons),
        setting("Controller buttons", controllerButtons),
        setting("Layout", FrameLayout(launcher).apply { add(editLayout, WRAP, 40, Gravity.END) }))

    private fun otherPage() = page(
        setting(fastStart, checkBox(launcher, settings.fastStart) {
            settings.fastStart = it
            if (!it) paths.atlasCache.delete()
            showFastStart()
        }, controlHeight = SMALL_HEIGHT),
        setting(label(launcher, "", 15f).apply { text = withNote("Keep fast cores awake", "warmer, more battery", Factorio.FAINT) },
                checkBox(launcher, settings.keepCoresAwake) { settings.keepCoresAwake = it }, controlHeight = SMALL_HEIGHT),
        checkSetting("Detailed logs", settings.detailedLogs) { settings.detailedLogs = it },
        noteSetting("Steam achievements", "new ones unlock on Steam, earlier ones don't", steamAchievements),
        setting(steamStatusLabel, steamStatus, controlHeight = SMALL_HEIGHT),
        setting(driverDownloadsLabel, driverDownloads, controlHeight = SMALL_HEIGHT),
        setting(label(launcher, "", 15f).apply { text = withNote("Beta drivers", "newer versions, first", Factorio.FAINT) },
                checkBox(launcher, settings.betaDrivers) { settings.betaDrivers = it }, controlHeight = SMALL_HEIGHT),
        setting(shareResultsLabel, shareResults, controlHeight = SMALL_HEIGHT),
        setting("Privacy", link(launcher, "What's sent and kept", Reports.PRIVACY, 15f).apply {
            gravity = Gravity.CENTER_VERTICAL
        }, controlHeight = SMALL_HEIGHT))

    private fun showSteamStatus() {
        val loaded = SteamState.loaded
        val account = loaded?.account
        steamStatus.isEnabled = account != null
        steamStatus.isChecked = account != null && settings.showPlayingOnSteam
        val note = when {
            account != null -> "as ${account.name} · clears after 5 min paused"
            loaded == null -> "loading Steam account…"
            else -> "sign in via Steam Cloud first"
        }
        steamStatusLabel.text = withNote("Show playing on Steam", note, Factorio.FAINT)
    }

    private fun showDriverDownloads() {
        driverDownloadsLabel.text = withNote("Driver downloads",
                                             launcher.fetching?.let { "$it…" } ?: "from GitHub, outside F-Droid's checks",
                                             Factorio.FAINT)
    }

    private fun showShareResults() {
        val id = GameResults.shownId(launcher)
        shareResultsLabel.text = withNote("Share results", if (id == null) "how each game ran" else "how each game ran, id $id",
                                          Factorio.FAINT)
    }

    private fun page(vararg rows: View) = ScrollView(launcher).apply {
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(launcher.dpi(24))
        keepScrollBar()
        addView(column(launcher, gap = 6) { rows.forEach { add(it) } })
    }

    private fun setting(text: String, control: View, controlWidth: Int = WRAP, controlHeight: Int = 40) =
        setting(label(launcher, text, 15f), control, controlWidth, controlHeight)

    private fun setting(name: TextView, control: View, controlWidth: Int = WRAP, controlHeight: Int = 40) =
        row(launcher) {
            add(name, width = 0, weight = 1f)
            add(control, controlWidth, controlHeight)
        }

    private fun showOverlay() {
        val style = settings.overlayStyle
        val what = if (style == Overlay.OFF) "Off"
            else style.label + " · " + settings.overlayStats.joinToString(" ") { it.label }
        overlayLabel.text = withNote("Overlay", what, Factorio.FAINT)
    }

    private fun showInterfaceScale() {
        val scale = FactorioConfig.interfaceScale(launcher, paths)
        interfaceScale.value = scale ?: AUTOMATIC_SCALE
        val size = scale?.let { "$it%" } ?: "Automatic"
        val waits = Session.inGame && settings.nextInterfaceScale > 0
        interfaceScaleLabel.text = withNote(INTERFACE_SIZE, if (waits) "$size from the next start" else size, Factorio.FAINT)
    }

    private fun showFastStart() {
        val size = paths.atlasCache.length()
        fastStart.text = if (size > 0) withNote(FAST_START, "${size / 1_000_000} MB", Factorio.FAINT) else FAST_START
    }

    private fun dropdownSetting(text: String, dropdown: Dropdown) = setting(text, dropdown, CONTROL_WIDTH, SMALL_HEIGHT)

    private fun checkSetting(text: String, checked: Boolean, onChange: (Boolean) -> Unit) =
        setting(text, checkBox(launcher, checked, onChange), controlHeight = SMALL_HEIGHT)

    private fun noteLabel(text: String, note: String) =
        label(launcher, "", 15f).apply { this.text = withNote(text, note, Factorio.FAINT) }

    private fun noteSetting(text: String, note: String, control: View) =
        setting(noteLabel(text, note), control, controlHeight = SMALL_HEIGHT)

    /** The phone's own defaults again, and the speed test's graphics for its driver. */
    private fun recommend() {
        GraphicsDefaults.set(launcher, Drivers.cpu(launcher), onlyUnset = false)
        settings.setPhoneDefaults(phone, onlyUnset = false)
        x11.setFiltering()
        ControlSprites.reload()
        update(idle)
    }

    private fun resolutionNames(): List<CharSequence> {
        val default = x11.defaultResolutionScale
        return x11.resolutionScales.map { scale ->
            val size = x11.gameSize(scale).let { (width, height) -> "$width × $height" }
            val note = when (scale) {
                ResolutionScale.NATIVE -> "Native"
                default -> "Default"
                ResolutionScale.cpu(default) -> "CPU"
                ResolutionScale.HALF -> "Half"
                else -> null
            }
            if (note != null) withNote(size, note) else size
        }
    }

    fun update(idle: Boolean) {
        this.idle = idle
        val scales = x11.resolutionScales
        resolution.selected = scales.indexOf(ResolutionScale.nearest(scales, x11.resolutionScale))
        scaling.selected = if (settings.smoothScaling) SMOOTH else SHARP
        scalingRow.shown = ResolutionScale.canBeSharp(x11.resolutionScale)
        lightLoading.isChecked = settings.lightLoading
        soundsOnStorage.isChecked = settings.soundsOnStorage
        animatedButtons.isChecked = settings.animatedButtons
        steamAchievements.isChecked = settings.steamAchievements
        border.selected = BORDERS.indexOfFirst { it.first == settings.border }.coerceAtLeast(0)
        frameRate.selected = Settings.FRAME_RATES.indexOf(settings.frameRate)
        sprites.selected = settings.spriteQuality.ordinal
        graphics.selected = if (settings.lightGraphics) LIGHT else FULL
        touch.selected = settings.touch.ordinal
        controls.selected = settings.controls.ordinal
        trackpadSpeed.selected = Settings.TRACKPAD_SPEEDS.indexOf(settings.trackpadSpeed).coerceAtLeast(0)
        trackpadSpeedRow.shown = settings.touch != Touch.DIRECT
        longPress.selected = Settings.LONG_PRESSES.indexOf(settings.longPress).coerceAtLeast(0)
        showInterfaceScale()
        showOverlay()
        showFastStart()
        note.shown = Session.inGame
        credit.shown = !Session.inGame
        importAgain.isEnabled = !Session.inGame && idle
        driverDownloads.isChecked = settings.driverDownloads == Consent.ON
        showSteamStatus()
        showDriverDownloads()
        shareResults.isChecked = settings.shareResults == Consent.ON
        showShareResults()
        val pad = gamepads(launcher).any()
        controllerButtons.isEnabled = pad
        // It plays over Bluetooth, not as a gamepad Android lists, and its buttons are bound in the game.
        controllerButtons.text = when {
            pad -> "Change"
            SteamController.usable(launcher) -> "Steam Controller"
            else -> "None connected"
        }
        driver.text = launcher.fetching?.let { "$it…" } ?: Drivers.find(launcher, Drivers.chosen(launcher))?.name
            ?: "None can play"
    }

    private companion object {
        const val CONTROL_WIDTH = 170
        const val SLIDER_WIDTH = 260
        const val INTERFACE_SIZE = "Factorio's interface size"
        const val AUTOMATIC_SCALE = 100
        const val FULL = 0
        const val LIGHT = 1
        const val SHARP = 0
        const val SMOOTH = 1

        fun speedName(percent: Int): String =
            (if (percent % 100 == 0) "${percent / 100}" else "${percent / 100.0}") + "×"
        const val FAST_START = "Fast start"
        val BORDERS = listOf(0 to "Off", 10 to "Thin", 20 to "Wide")
    }
}
