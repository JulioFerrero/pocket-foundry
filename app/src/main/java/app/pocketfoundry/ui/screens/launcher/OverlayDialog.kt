package app.pocketfoundry.ui.screens.launcher

import android.graphics.BitmapFactory
import android.graphics.PorterDuff
import android.text.TextUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.game.FrameRate
import app.pocketfoundry.core.saves.Saves
import app.pocketfoundry.core.stats.Cores
import app.pocketfoundry.core.stats.GpuLoad
import app.pocketfoundry.core.stats.Stat
import app.pocketfoundry.core.stats.StatsSampler.Cluster
import app.pocketfoundry.core.stats.StatsSampler.Row
import app.pocketfoundry.core.stats.StatsSource
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.background
import app.pocketfoundry.ui.kit.Choice
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Frame
import app.pocketfoundry.ui.kit.MATCH
import app.pocketfoundry.ui.kit.WRAP
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.checkBox
import app.pocketfoundry.ui.kit.column
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.shown
import app.pocketfoundry.ui.kit.stack
import app.pocketfoundry.ui.screens.game.OverlayView
import java.io.File
import kotlin.math.sin

/**
 * Settings -> Interface -> Overlay: its style and the stats it shows, over the newest save's picture as an example of
 * how it looks while they change. Where it sits and how big it is are the layout editor's. [changed]: after each change.
 */
class OverlayDialog(private val launcher: LauncherActivity, private val changed: () -> Unit) {
    private val settings = Settings(launcher)
    private val example = ExampleStats()
    private val preview = OverlayView(launcher, example).apply { anchored = false }
    private val backdrop = ImageView(launcher).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        setColorFilter(DIM, PorterDuff.Mode.SRC_ATOP)
    }
    private val off = label(launcher, "Nothing over the game", 15f, Factorio.MUTED).apply { gravity = Gravity.CENTER }
    private val previewBox = FrameLayout(launcher).apply {
        add(backdrop)
        add(preview, WRAP, WRAP, Gravity.CENTER)
        add(off, WRAP, WRAP, Gravity.CENTER)
        addOnLayoutChangeListener { box, _, _, _, _, _, _, _, _ -> fit(box.width, box.height) }
    }
    private val styles = listOf(Settings.OVERLAY_OFF) + Settings.OVERLAY_STYLES
    private val style = Choice(launcher, styles.map { it.replaceFirstChar(Char::uppercase) }, width = 86) {
        settings.overlayStyle = styles[it]
        refresh()
    }
    private val gpuShared = GpuLoad.find() != null
    /** While [refresh] sets the checkboxes: they say nothing back. */
    private var refreshing = false
    private val checks = Stat.entries.associateWith { stat ->
        checkBox(launcher, false) { on -> if (!refreshing) choose(stat, on) }
    }

    fun show() {
        launcher.host.show("Overlay", DIALOG_DP, "Close") {
            // On a short screen the dialog shrinks this first, and the preview with it (fit).
            add(stack(launcher, Frame.DEEP) { add(previewBox, MATCH, MATCH) }, height = PREVIEW_DP, weight = 1f)
            add(style, WRAP, WRAP, Gravity.CENTER_HORIZONTAL, top = 10)
            add(row(launcher, Gravity.TOP) {
                for (third in Stat.entries.chunked((Stat.entries.size + 2) / 3)) {
                    add(column(launcher, gap = 2) { third.forEach { add(statRow(it)) } }, width = 0, weight = 1f)
                }
            }, top = 10)
        }
        showBackdrop()
        refresh()
    }

    /** A stat's checkbox, its name and what it is, in a line. */
    private fun statRow(stat: Stat) = row(launcher) {
        add(checks.getValue(stat), WRAP, ROW_DP)
        add(label(launcher, stat.label, 15f, weight = 600), width = NAME_DP, start = 6)
        add(label(launcher, about(stat), 13f, Factorio.FAINT).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, width = 0, weight = 1f)
    }

    private fun about(stat: Stat) = when (stat) {
        Stat.FPS -> "frames a second"
        Stat.FRAME -> "longest frame"
        Stat.CPU -> "the game's share"
        Stat.CORES -> "load on each core"
        Stat.CLOCK -> "each core's speed"
        Stat.RAM -> "used and free"
        Stat.GPU -> if (gpuShared) "graphics load" else "not on this phone"
        Stat.TEMP -> "battery"
    }

    /** The last stat stays on: an overlay of nothing is Off. */
    private fun choose(stat: Stat, on: Boolean) {
        val chosen = Stat.entries.filter { if (it == stat) on else it in settings.overlayStats }
        if (chosen.isNotEmpty()) settings.overlayStats = chosen
        refresh()
    }

    private fun refresh() {
        val styleId = settings.overlayStyle
        val stats = settings.overlayStats
        style.selected = styles.indexOf(styleId).coerceAtLeast(0)
        refreshing = true
        checks.forEach { (stat, box) -> box.isChecked = stat in stats }
        refreshing = false
        checks.getValue(Stat.GPU).alpha = if (gpuShared) 1f else 0.4f
        val on = styleId != Settings.OVERLAY_OFF
        preview.shown = on
        off.shown = !on
        if (on) {
            preview.style = styleId
            preview.stats = stats
            fit(previewBox.width, previewBox.height)
        }
        changed()
    }

    /** The preview as big as it is in a game, or smaller to fit the box. */
    private fun fit(width: Int, height: Int) {
        if (width > 0 && height > 0) preview.fit(width - MARGIN_PX, height - MARGIN_PX)
    }

    /** The newest save's picture, as the game would be behind the overlay; grass without one. */
    private fun showBackdrop() {
        val paths = Paths(launcher)
        background("overlay-backdrop", {
            Saves.newest(paths)?.let { Saves.preview(it, 1) }
                ?: BitmapFactory.decodeFile(File(paths.baseGraphics, GRASS).path)
        }) { picture -> picture.getOrNull()?.let(backdrop::setImageBitmap) }
    }

    private companion object {
        const val DIALOG_DP = 700
        const val PREVIEW_DP = 128
        const val ROW_DP = 32
        const val NAME_DP = 46
        const val MARGIN_PX = 24
        const val DIM = 0x66000000
        const val GRASS = "terrain/grass-1.png"
    }
}

/**
 * An example of the overlay's numbers, moving a little as a game's do, for the preview: there's no game to read in
 * Settings. Ten seconds of them from the start, so its graphs are full.
 */
private class ExampleStats : StatsSource {
    override var stats: List<Stat> = Stat.DEFAULT
    private val histories = Stat.entries.associateWith { ArrayDeque<Float>() }
    private var ticks = 0
    /** This phone's own cores, for the bars: their number, clusters and highest clocks. */
    private val phone = runCatching { Cores.ofThisPhone() }.getOrNull()
        ?: Cores(intArrayOf(0, 0, 0, 0, 1, 1, 1, 2), longArrayOf(2_000_000, 2_000_000, 2_000_000, 2_000_000,
                                                                2_850_000, 2_850_000, 2_850_000, 2_850_000))
    private val cores = phone.clusters
    private var loads = FloatArray(cores.size)
    private var clocks = FloatArray(cores.size)

    init {
        repeat(FrameRate.SAMPLES) { tick(0) }
    }

    override fun tick(nowNs: Long) {
        ticks++
        val wave = sin(ticks / 5.0).toFloat()
        val wobble = sin(ticks / 1.7).toFloat()
        for ((stat, history) in histories) {
            history.addLast(when (stat) {
                Stat.FPS -> if (ticks % 31 < 3) 51f + 3 * wobble else 60f
                Stat.FRAME -> if (ticks % 31 < 3) 31f else 18f + 2 * wobble
                Stat.CPU -> 31f + 6 * wave + 2 * wobble
                Stat.CORES -> 74f + 8 * wave
                Stat.CLOCK -> 2.8f
                Stat.RAM -> 2150f + 40 * wave
                Stat.GPU -> 58f + 9 * wave + 3 * wobble
                Stat.TEMP -> 37f + 0.3f * wave
            })
            while (history.size > FrameRate.SAMPLES) history.removeFirst()
        }
        // The game's main thread on a fast core, its helpers spread over the rest, slow cores mostly idle.
        loads = FloatArray(cores.size) { core ->
            val fast = cores[core] == cores.max()
            ((if (fast) 0.7f else 0.25f) + 0.12f * sin(ticks / 3.0 + core).toFloat()).coerceIn(0.03f, 1f)
        }
        clocks = FloatArray(cores.size) { core -> if (cores[core] == 0) 0.55f else 0.9f + 0.05f * wobble }
    }

    override fun rows() = stats.map { stat ->
        val history = histories.getValue(stat).toFloatArray()
        val bars = when (stat) {
            Stat.CORES -> loads
            Stat.CLOCK -> clocks
            else -> null
        }
        val detail = when (stat) {
            Stat.RAM -> "3.4G free"
            else -> null
        }
        Row(stat, history.lastOrNull(), history, stat.top(history, if (stat == Stat.CLOCK) 3f else TOTAL_MB), false,
            detail, bars, cores.takeIf { stat == Stat.CORES || stat == Stat.CLOCK },
            if (stat == Stat.CLOCK) clusters() else null)
    }

    /** Each cluster at the example's share of its highest clock. */
    private fun clusters() = (0..cores.max()).map { cluster ->
        val members = cores.indices.filter { cores[it] == cluster }
        val max = members.maxOf { phone.maxKhz[it] } / 1e6f
        Cluster(members.size, max * members.maxOf { clocks[it] }, max)
    }

    private companion object {
        const val TOTAL_MB = 8192f
    }
}
