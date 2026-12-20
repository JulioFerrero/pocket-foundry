package app.pocketfoundry.core.game

import android.content.Context
import android.util.Log
import app.pocketfoundry.core.system.Cancel
import app.pocketfoundry.core.system.Http
import app.pocketfoundry.core.system.ResumingInputStream
import app.pocketfoundry.core.system.TAG
import java.net.URL

/**
 * The player's own Factorio from factorio.com. The site has no way to hand a sign-in to an app, so the player signs in
 * on its own login page in the app (SignInActivity) and the session cookie comes from there. get-download sends an
 * owner on to the file on dl.factorio.com, with a signed link, and anyone else to the login page.
 */
object FactorioDownload {
    const val SITE = "https://www.factorio.com"
    const val SIGNED_IN = "/profile"
    const val SIGN_IN = "$SITE/login?next=$SIGNED_IN"
    // Space Age's file has the base game in it.
    private val PACKAGES = listOf("expansion", "alpha")
    private const val FILES = "dl.factorio.com"

    const val SIGNED_OUT = "factorio.com didn't keep the sign-in: tap Download again."
    const val NOT_OWNED = "This factorio.com account has no Factorio on it. Bought it on Steam? Sign in through Steam " +
        "on factorio.com's login page."

    class File(val url: String, val name: String)

    fun signedIn(cookies: String) = Http.redirect("$SITE$SIGNED_IN", mapOf("Cookie" to cookies)) == null

    fun find(cookies: String, cancel: Cancel): File {
        for (product in PACKAGES) {
            val to = try {
                Http.redirect("$SITE/get-download/stable/$product/linux-arm64", mapOf("Cookie" to cookies), cancel)
            } catch (e: Http.Status) {
                if (e.code == 403 || e.code == 404) null else throw e
            } ?: continue
            val url = URL(to)
            if (url.host == FILES) return File(to, url.path.substringAfterLast('/'))
            if (url.path.startsWith("/login")) throw GameImport.Refused(SIGNED_OUT)
        }
        throw GameImport.Refused(NOT_OWNED)
    }

    fun download(context: Context, cookies: String?, onName: (String) -> Unit, onPercent: (Int) -> Unit, cancel: Cancel,
                 onPlacing: () -> Unit) {
        if (cookies.isNullOrEmpty()) throw GameImport.Refused(SIGNED_OUT)
        var file = find(cookies, cancel)
        cancel.check()
        Log.i(TAG, "Downloading ${file.name} from factorio.com")
        onName(file.name)
        val stream = ResumingInputStream({ from ->
            try {
                Http.stream(file.url, from, cancel = cancel)
            } catch (e: Http.Status) {
                // The link on dl.factorio.com is signed for a while only.
                if (e.code !in 400..499 || e.worthRetrying) throw e
                file = try {
                    find(cookies, cancel)
                } catch (refused: GameImport.Refused) {
                    throw ResumingInputStream.NotResumable(refused.message.orEmpty())
                }
                Http.stream(file.url, from, cancel = cancel)
            }
        }, cancel = cancel).start()
        GameImport.import(context, GameImport.Source(file.name, stream.size, downloaded = true) { stream }, onPercent,
                          cancel, onPlacing)
    }
}
