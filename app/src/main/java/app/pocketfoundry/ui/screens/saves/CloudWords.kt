package app.pocketfoundry.ui.screens.saves

import app.pocketfoundry.core.steam.CloudAchievements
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
        val ach = status.result.pendingAchievements.size
        val achWord = if (ach == 1) "1 achievement" else "$ach achievements"
        val words = when {
            choices.isEmpty() && ach > 0 -> "Sync $achWord"
            choices.size == 1 && choices[0].save.isBlueprint && ach == 0 -> "Choose blueprints"
            choices.size == 1 && choices[0].save.isAchievement && ach == 0 ->
                if (CloudAchievements.isModded(choices[0].save.name)) "Choose modded achievements" else "Choose achievements"
            choices.size == 1 && ach == 0 -> "Choose a save"
            ach > 0 -> "Choose for ${choices.size + ach} items"
            choices.any { it.save.isGameFile } -> "Choose for ${choices.size} files"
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
    val ach = when (result.achievements) {
        0 -> null
        1 -> "1 achievement"
        else -> "${result.achievements} achievements"
    }
    val pushed = listOfNotNull(sent, ach).takeIf { it.isNotEmpty() }?.joinToString(" and ")
    return when {
        got != null && pushed != null -> "Got $got from Steam, sent $pushed."
        got != null -> "Got $got from Steam."
        pushed != null -> "Sent $pushed to Steam."
        else -> null
    }
}

internal fun achievementNote(result: CloudSync.Result): String? {
    val cleared = when (result.clearedAchievements) {
        0 -> null
        1 -> "Cleared 1 queued achievement after updating from Steam Cloud."
        else -> "Cleared ${result.clearedAchievements} queued achievements after updating from Steam Cloud."
    }
    val queued = when (result.postponedAchievements) {
        0 -> null
        1 -> "1 achievement left in queue."
        else -> "${result.postponedAchievements} achievements left in queue."
    }
    return listOfNotNull(cleared, queued, result.achievementNote, result.achievementWarning).takeIf { it.isNotEmpty() }?.joinToString(" ")
}

internal fun autosaveWords(result: CloudSync.Result): String? {
    val apart = result.later.filter { it.save.autosave }.map { it.save.title }
    val which = names(apart) ?: return null
    return if (apart.size == 1) "$which is different on Steam, so it wasn't synced. To move that game, save it under its own name."
    else "$which are different on Steam, so they weren't synced. To move one of those games, save it under its own name."
}

private fun names(titles: List<String>) = when {
    titles.isEmpty() -> null
    titles.size > 3 -> "${titles.size} " + if (titles.any { it in FILE_TITLES }) "files" else "saves"
    titles.size == 1 -> titles[0]
    else -> titles.dropLast(1).joinToString(", ") + " and " + titles.last()
}

private val FILE_TITLES = setOf(CloudBlueprints.TITLE, CloudAchievements.TITLE, CloudAchievements.MODDED_TITLE)
