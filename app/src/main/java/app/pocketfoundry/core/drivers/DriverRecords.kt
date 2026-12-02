package app.pocketfoundry.core.drivers

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import app.pocketfoundry.core.runtime.Runtime
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.strings
import org.json.JSONArray
import org.json.JSONObject

internal class DriverRecords(private val prefs: SharedPreferences, private val runtime: () -> String) {
    constructor(context: Context) : this(Settings.prefs(context), { Runtime.version(context) })

    fun choice(): String? = prefs.getString(CHOICE, null)

    fun setChoice(id: String?) = prefs.edit { putString(CHOICE, id) }

    fun options(id: String): String = read(OPTIONS).optString(id)

    fun setOptions(id: String, text: String) =
        update(OPTIONS) { if (text.isEmpty()) it.remove(id) else it.put(id, text) }

    fun moveOldOptions(toId: String) {
        val old = prefs.getString(OLD_OPTIONS, "").orEmpty()
        if (old.isEmpty()) return
        setOptions(toId, old)
        prefs.edit { remove(OLD_OPTIONS) }
    }

    fun outcome(id: String): Drivers.Outcome? {
        val ending = read(GAMES).optJSONObject(id) ?: return null
        if (ending.optString("runtime") != runtime()) return null
        return Drivers.Outcome.entries.find { it.name == ending.optString("outcome") }
    }

    fun setOutcome(id: String, outcome: Drivers.Outcome) = update(GAMES) {
        it.put(id, JSONObject().put("outcome", outcome.name).put("runtime", runtime()))
    }

    fun settings(id: String): Set<String> = read(SETTINGS).optJSONArray(id)?.strings().orEmpty().toSet()

    fun setSetting(id: String, setting: String, on: Boolean) = update(SETTINGS) {
        val ticked = settings(id).let { if (on) it + setting else it - setting }
        if (ticked.isEmpty()) it.remove(id) else it.put(id, JSONArray(ticked.sorted()))
    }

    fun check(id: String): CheckRecord? = read(CHECKS).optJSONObject(id)?.let(CheckRecord::fromJson)

    fun setCheck(id: String, check: CheckRecord) = update(CHECKS) { it.put(id, check.toJson()) }

    fun remove(id: String) {
        for (key in BY_DRIVER) update(key) { it.remove(id) }
    }

    fun forgetGames(id: String) {
        for (key in listOf(GAMES, CHECKS)) update(key) { it.remove(id) }
    }

    fun rename(from: String, to: String) {
        if (choice() == from) setChoice(to)
        for (key in BY_DRIVER) update(key) {
            if (it.has(from) && !it.has(to)) it.put(to, it.get(from))
            it.remove(from)
        }
    }

    private fun update(key: String, change: (JSONObject) -> Unit) = synchronized(LOCK) {
        prefs.edit { putString(key, read(key).also(change).toString()) }
    }

    private fun read(key: String): JSONObject {
        val text = prefs.getString(key, "{}").orEmpty()
        return try {
            JSONObject(text)
        } catch (e: Exception) {
            Log.w(TAG, "$key unreadable, starting over: $text", e)
            JSONObject()
        }
    }

    private companion object {
        const val CHOICE = "driver"
        const val OPTIONS = "driverOptionsById"
        const val GAMES = "driverGames"
        const val CHECKS = "driverChecks"
        const val SETTINGS = "driverSettings"
        const val OLD_OPTIONS = "driverOptions"
        val BY_DRIVER = listOf(OPTIONS, GAMES, CHECKS, SETTINGS)
        val LOCK = Any()
    }
}
