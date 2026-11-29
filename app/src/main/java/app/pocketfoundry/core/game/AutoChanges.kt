package app.pocketfoundry.core.game

import android.content.Context
import app.pocketfoundry.core.drivers.Drivers
import app.pocketfoundry.core.system.Settings
import org.json.JSONObject

/**
 * What the app changes by itself for the next game when one ends badly or a driver can't play: the driver, the sprites.
 * Never silently: the launcher shows it with why (ChangesDialog), and the player keeps it or puts back what they had.
 */
object AutoChanges {
    /** What the next game plays with, of what the app may change. */
    data class Setup(val driver: String, val sprites: String)

    /** From [before] to [after], for [why]: a sentence, as "The phone ran out of memory loading sprites.". */
    class Change(val before: Setup, val after: Setup, val why: String)

    fun setup(context: Context) = Setup(Drivers.chosen(context), Settings(context).spriteQuality)

    /**
     * Runs [react], the app's own answer to a problem, and keeps what it changed of the next game's setup for the
     * player, with [why]: null where the problem was none of the app's business to answer (no change is kept then).
     */
    fun <T> around(context: Context, why: () -> String?, react: () -> T): T {
        val before = setup(context)
        val result = react()
        val after = setup(context)
        if (after != before) why()?.let { record(context, before, after, it) }
        return result
    }

    /** Changes the player hasn't seen yet add up: from what they last had to what comes now. */
    internal fun record(context: Context, before: Setup, after: Setup, why: String) {
        val from = pending(context)?.before ?: before
        if (from == after) clear(context) else save(context, Change(from, after, why))
    }

    /** The change the player hasn't answered yet. */
    fun pending(context: Context): Change? = runCatching {
        val json = JSONObject(Settings.prefs(context).getString(KEY, null) ?: return null)
        Change(setupOf(json.getJSONObject("before")), setupOf(json.getJSONObject("after")), json.getString("why"))
    }.getOrNull()

    /** Shown to the player: kept unless they put it back (putBack), and not shown again. */
    fun shown(context: Context) = clear(context)

    /** The player puts back what they had before [change]: their choice now, the driver too. */
    fun putBack(context: Context, change: Change) {
        if (Drivers.chosen(context) != change.before.driver) Drivers.choose(context, change.before.driver)
        Settings(context).spriteQuality = change.before.sprites
        clear(context)
    }

    private fun save(context: Context, change: Change) = Settings.prefs(context).edit().putString(KEY, JSONObject()
        .put("before", json(change.before)).put("after", json(change.after)).put("why", change.why).toString()).apply()

    private fun clear(context: Context) = Settings.prefs(context).edit().remove(KEY).apply()

    private fun json(setup: Setup) = JSONObject().put("driver", setup.driver).put("sprites", setup.sprites)
    private fun setupOf(json: JSONObject) = Setup(json.getString("driver"), json.getString("sprites"))

    private const val KEY = "autoChange"
}
