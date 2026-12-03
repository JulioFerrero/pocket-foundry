package app.pocketfoundry.core.game

import android.content.Context
import androidx.core.content.edit
import app.pocketfoundry.core.system.Settings
import org.json.JSONObject

object BetaFailure {
    class Failure(val driver: String, val name: String, val beta: String, val tested: String?, val what: String)

    fun record(context: Context, failure: Failure) =
        Settings.prefs(context).edit { putString(KEY, toJson(failure).toString()) }

    fun pending(context: Context): Failure? = fromJson(Settings.prefs(context).getString(KEY, null))

    fun shown(context: Context) = Settings.prefs(context).edit { remove(KEY) }

    internal fun toJson(failure: Failure): JSONObject = JSONObject()
        .put("driver", failure.driver).put("name", failure.name).put("beta", failure.beta)
        .put("tested", failure.tested ?: "").put("what", failure.what)

    internal fun fromJson(text: String?): Failure? = runCatching {
        val json = JSONObject(text ?: return null)
        Failure(json.getString("driver"), json.getString("name"), json.getString("beta"),
                json.optString("tested").ifEmpty { null }, json.getString("what"))
    }.getOrNull()

    private const val KEY = "betaFailure"
}
