package app.pocketfoundry.ui.screens.launcher

import app.pocketfoundry.LauncherActivity
import app.pocketfoundry.ui.kit.DialogHost
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Progress
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.label

/** Shows a cancelable busy dialog for background version processing (e.g. headless Factorio metadata extraction). */
class ProcessingDialog(
    private val launcher: LauncherActivity,
    private val title: String = "Processing version information",
    private val message: String = "Reading achievement definitions",
    private val detail: String? = null,
    private val onCancel: (() -> Unit)? = null,
) {
    private val host = launcher.host
    private var handle: DialogHost.Handle? = null
    private var closingByCode = false

    fun show() {
        if (handle != null) return
        val progress = Progress(launcher).apply { busy(message) }
        val backLabel = if (onCancel != null) "Cancel" else "Close"
        handle = host.show(
            title,
            460,
            backLabel,
            onDismiss = {
                handle = null
                if (!closingByCode) onCancel?.invoke()
            },
        ) {
            add(progress.view)
            detail?.let { add(label(launcher, it, 14f, Factorio.MUTED)) }
        }
    }

    fun dismiss() {
        val current = handle ?: return
        closingByCode = true
        try {
            host.close(current)
        } finally {
            closingByCode = false
            handle = null
        }
    }
}
