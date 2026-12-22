package app.pocketfoundry.ui.screens.saves

import app.pocketfoundry.core.steam.CloudBlueprints
import app.pocketfoundry.core.steam.CloudSync
import app.pocketfoundry.core.steam.SteamSync.Status
import kotlin.math.roundToInt

enum class CloudMark { NONE, WORKING, DONE, NEEDS_YOU, WRONG }

class CloudLook(val mark: CloudMark, val words: String)

internal fun cloudLook(status: Status): CloudLook = when (status) {
    Status.SignedOut -> CloudLook(CloudMark.NONE, "Sign in to sync")
    Status.NotChecked -> CloudLook(CloudMark.NONE, "Not checked yet")
    is Status.Working -> CloudLook(CloudMark.WORKING, status.done?.let { "Syncing ${(it * 100).roundToInt()}%" } ?: "Syncing…")
    is Status.Synced -> CloudLook(CloudMark.DONE, "Synced" + when (val apart = status.result.later.size) {
        0 -> ""
        1 -> ", except 1 autosave"
        else -> ", except $apart autosaves"
    })
    is Status.Choose -> {
        val choices = status.result.later.filter { !it.save.autosave }
        val words = when {
            choices.size == 1 && choices[0].save.isBlueprint -> "Choose blueprints"
            choices.size == 1 -> "Choose a save"
            choices.any { it.save.isBlueprint } -> "Choose for ${choices.size} files"
            else -> "Choose for ${choices.size} saves"
        }
        CloudLook(CloudMark.NEEDS_YOU, words)
    }
    is Status.Heavy -> CloudLook(CloudMark.NEEDS_YOU, "Waiting for Wi-Fi")
    Status.SignInAgain -> CloudLook(CloudMark.WRONG, "Sign in again")
    Status.Offline -> CloudLook(CloudMark.WRONG, "Offline, not synced")
    is Status.Failed -> CloudLook(CloudMark.WRONG, "Didn't sync")
}

internal fun movedWords(result: CloudSync.Result): String? {
    val got = names(result.got)
    val sent = names(result.sent)
    return when {
        got != null && sent != null -> "Got $got from Steam, sent $sent."
        got != null -> "Got $got from Steam."
        sent != null -> "Sent $sent to Steam."
        else -> null
    }
}

internal fun autosaveWords(result: CloudSync.Result): String? {
    val apart = result.later.filter { it.save.autosave }.map { it.save.title }
    val which = names(apart) ?: return null
    return if (apart.size == 1) "$which is different on Steam, so it wasn't synced. To move that game, save it under its own name."
    else "$which are different on Steam, so they weren't synced. To move one of those games, save it under its own name."
}

private fun names(titles: List<String>) = when {
    titles.isEmpty() -> null
    titles.size > 3 -> "${titles.size} " + if (CloudBlueprints.TITLE in titles) "files" else "saves"
    titles.size == 1 -> titles[0]
    else -> titles.dropLast(1).joinToString(", ") + " and " + titles.last()
}
