package app.pocketfoundry.ui.screens.saves

import android.content.Context
import android.net.Uri
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.widget.ImageView
import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.core.game.Session
import app.pocketfoundry.core.saves.Saves
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.background
import app.pocketfoundry.ui.kit.Arrow
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Frame
import app.pocketfoundry.ui.kit.MATCH
import app.pocketfoundry.ui.kit.SelectableList
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.capped
import app.pocketfoundry.ui.kit.heading
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.listAndDetails
import app.pocketfoundry.ui.kit.message
import app.pocketfoundry.ui.kit.say
import app.pocketfoundry.ui.kit.shown
import app.pocketfoundry.ui.kit.stack
import app.pocketfoundry.ui.kit.statusLine
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class SavesDialog(private val launcher: LauncherActivity) {
    private val host = launcher.host
    private val paths = Paths(launcher)
    private val list = SelectableList<File>(launcher, ROW_PAD, ::view)
    private var viewing: File? = null

    private val name = heading(launcher, "", 20f).capped(1)
    private val facts = label(launcher, "", 14f, Factorio.MUTED).capped(2)
    private val noPicture = label(launcher, "This save has no picture.", 14f, Factorio.FAINT)
    private val picture = SavePicture(launcher, sample = 2, MATCH, missing = noPicture)
    private val status = statusLine(launcher)

    private val importButton = button(launcher, "Import") {
        launcher.pickFiles(Saves.MIME_TYPES, multiple = true) { if (host.isOpen) import(it) }
    }
    private val exportButton = button(launcher, "Export") { viewing?.let(::export) }
    private val deleteButton = button(launcher, "Delete") { viewing?.let(::confirmDelete) }
    private val benchmarkButton = button(launcher, "Benchmark") {
        viewing?.let { save -> BenchmarkDialog(launcher).show(save) }
    }
    private val loadButton = button(launcher, "Load", Tone.GREEN, Arrow.RIGHT) { viewing?.let(::load) }

    fun show(select: File? = null) {
        val details = stack(launcher, Frame.DEEP, padding = 10, gap = 4) {
            add(name)
            add(facts)
            add(picture.view, height = 0, weight = 1f, top = 6)
            add(noPicture, top = 6)
        }
        host.show("Saves", WIDTH, "Close", importButton, exportButton, deleteButton,
                  benchmarkButton, loadButton) {
            listAndDetails(list, LIST_WIDTH, details, PANES_HEIGHT)
            add(status)
        }
        status.shown = false
        listSaves(select)
    }

    private fun listSaves(select: File? = viewing) {
        val saves = Saves.all(paths)
        list.clear()
        if (saves.isEmpty()) list.addNote("No saves yet. Import brings in saves from elsewhere.")
        for (save in saves) {
            list.addRow(save, save.nameWithoutExtension, label(launcher, whenSavedShort(launcher, save), 13f, ROW_NOTE, 600))
        }
        view(select?.takeIf { it in list } ?: saves.firstOrNull())
    }

    private fun view(save: File?) {
        viewing = save
        list.select(save)
        for (b in listOf(exportButton, deleteButton)) b.isEnabled = save != null
        loadButton.isEnabled = save != null && !Session.inGame
        benchmarkButton.isEnabled = loadButton.isEnabled
        name.text = save?.nameWithoutExtension.orEmpty()
        facts.text = save?.let { "Saved ${whenSaved(launcher, it)} · ${Formatter.formatShortFileSize(launcher, it.length())}" }
            .orEmpty()
        picture.show(save)
    }

    private fun load(save: File) {
        host.close()
        launcher.play(save)
    }

    private fun confirmDelete(save: File) {
        val delete = button(launcher, "Delete", Tone.RED) {
            host.close()
            val gone = save.delete()
            listSaves(null)
            status.say(if (gone) "Deleted ${save.nameWithoutExtension}." else "Couldn't delete ${save.nameWithoutExtension}.")
        }
        host.show("Delete ${save.nameWithoutExtension}?", 440, "Cancel", delete) {
            message("Saved ${whenSaved(launcher, save)}", "It's gone for good, unless it was exported first.")
        }
    }

    private fun job(work: () -> String) {
        for (b in listOf(importButton, exportButton, deleteButton, benchmarkButton, loadButton)) b.isEnabled = false
        background("saves", work) { result ->
            importButton.isEnabled = true
            listSaves()
            status.say(result.getOrElse { "That didn't work: ${it.message ?: "see Logs"}." })
        }
    }

    private fun export(save: File) = job { "Exported ${save.nameWithoutExtension} to ${Saves.export(launcher, listOf(save))}." }

    private fun import(uris: List<Uri>) = job {
        when (val added = Saves.import(launcher, uris)) {
            0 -> "Nothing new: those are already here, or aren't Factorio saves."
            1 -> "Added 1 save."
            else -> "Added $added saves."
        }
    }

    private companion object {
        const val WIDTH = 820
        const val LIST_WIDTH = 320
        const val PANES_HEIGHT = 300
        const val ROW_PAD = 10
        const val ROW_NOTE = 0xFF3A3A3A.toInt()
    }
}

class SavePicture(context: Context, private val sample: Int, height: Int, private val missing: View? = null) {
    private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    val view = stack(context, Frame.SHALLOW) { add(image, height = height) }
    private var showing: String? = null

    fun show(save: File?) {
        val key = save?.let(Saves::previewKey)
        if (key == showing) return
        showing = key
        image.setImageDrawable(null)
        view.shown = save != null
        missing?.shown = false
        if (save == null) return
        background("preview", { Saves.preview(save, sample) }) { result ->
            if (showing != key) return@background
            val bitmap = result.getOrNull()
            image.setImageBitmap(bitmap)
            // Saves from servers often carry no picture.
            view.shown = bitmap != null
            missing?.shown = bitmap == null
        }
    }
}

fun whenSaved(context: Context, save: File): String {
    val day = day(save)
    val clock = DateFormat.getTimeFormat(context).format(save.lastModified())
    return when (day) {
        LocalDate.now() -> "Today $clock"
        LocalDate.now().minusDays(1) -> "Yesterday $clock"
        else -> day.format(DateTimeFormatter.ofPattern(if (day.year == LocalDate.now().year) "d MMM" else "d MMM yyyy",
                                                       Locale.getDefault()))
    }
}

fun whenSavedShort(context: Context, save: File): String {
    val day = day(save)
    return when {
        day == LocalDate.now() -> DateFormat.getTimeFormat(context).format(save.lastModified())
        day == LocalDate.now().minusDays(1) -> "Yesterday"
        day.year == LocalDate.now().year -> day.format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()))
        else -> day.format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.getDefault()))
    }
}

fun savedAgo(save: File, short: Boolean = false): CharSequence {
    val now = System.currentTimeMillis()
    return if (short) DateUtils.getRelativeTimeSpanString(save.lastModified(), now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
    else DateUtils.getRelativeTimeSpanString(save.lastModified(), now, DateUtils.MINUTE_IN_MILLIS)
}

private fun day(save: File) = Instant.ofEpochMilli(save.lastModified()).atZone(ZoneId.systemDefault()).toLocalDate()
