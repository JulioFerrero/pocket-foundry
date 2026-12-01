package app.pocketfoundry.core.game

import android.content.Context
import androidx.core.content.edit
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.Settings.SpriteQuality
import org.json.JSONObject

object AutoChanges {
    data class Setup(val driver: String, val sprites: SpriteQuality)

    class Change(val before: Setup, val after: Setup, val why: String)

    fun setup(context: Context) = Setup(Drivers.chosen(context), Settings(context).spriteQuality)

    fun <T> around(context: Context, why: () -> String?, react: () -> T): T {
        val before = setup(context)
        val result = react()
        val after = setup(context)
        if (after != before) why()?.let { record(context, before, after, it) }
        return result
    }

    private fun record(context: Context, before: Setup, after: Setup, why: String) {
        val change = merged(pending(context), before, after, why)
        if (change == null) clear(context) else save(context, change)
    }

    /** One the player hasn't seen yet goes on from where it began, and a change back to there is none. */
    internal fun merged(pending: Change?, before: Setup, after: Setup, why: String): Change? {
        val from = pending?.before ?: before
        return if (from == after) null else Change(from, after, why)
    }

    fun pending(context: Context): Change? = runCatching {
        val json = JSONObject(Settings.prefs(context).getString(KEY, null) ?: return null)
        Change(setupOf(json.getJSONObject("before")), setupOf(json.getJSONObject("after")), json.getString("why"))
    }.getOrNull()

    fun shown(context: Context) = clear(context)

    fun putBack(context: Context, change: Change) {
        if (Drivers.chosen(context) != change.before.driver) Drivers.choose(context, change.before.driver)
        Settings(context).spriteQuality = change.before.sprites
        clear(context)
    }

    private fun save(context: Context, change: Change) = Settings.prefs(context).edit {
        putString(KEY, JSONObject().put("before", json(change.before)).put("after", json(change.after))
            .put("why", change.why).toString())
    }

    private fun clear(context: Context) = Settings.prefs(context).edit { remove(KEY) }

    private fun json(setup: Setup) = JSONObject().put("driver", setup.driver).put("sprites", setup.sprites.id)
    private fun setupOf(json: JSONObject) =
        Setup(json.getString("driver"), Settings.choiceOf(json.getString("sprites"), SpriteQuality.HIGH))

    private const val KEY = "autoChange"
}
