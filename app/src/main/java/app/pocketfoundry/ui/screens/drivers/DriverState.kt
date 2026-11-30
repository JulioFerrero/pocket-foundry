package app.pocketfoundry.ui.screens.drivers

import android.content.Context
import android.widget.TextView
import app.pocketfoundry.core.drivers.Catalog
import app.pocketfoundry.core.drivers.DriverImport
import app.pocketfoundry.core.drivers.DriverRecords
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.drivers.Drivers.Driver
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.pad
import java.util.Locale

internal class DriverState(val text: String, val face: Int, val ink: Int) {
    companion object {
        private const val CHIP = 0xFF555455.toInt()
        private const val CHIP_INK = 0xFFE6E1DA.toInt()
        private const val TRY_INK = 0xFF3A2508.toInt()
        private const val UPDATE_INK = 0xFF10303D.toInt()

        fun of(context: Context, paths: Paths, driver: Driver, chosen: String): DriverState {
            val outcome = DriverRecords.outcome(context, driver.id)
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
