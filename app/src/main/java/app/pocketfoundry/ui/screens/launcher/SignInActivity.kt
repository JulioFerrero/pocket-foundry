package app.pocketfoundry.ui.screens.launcher

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.net.toUri
import app.pocketfoundry.core.game.FactorioDownload
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.background
import app.pocketfoundry.ui.kit.Arrow
import app.pocketfoundry.ui.kit.BUTTON_HEIGHT
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.FullScreenActivity
import app.pocketfoundry.ui.kit.MATCH
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.button
import app.pocketfoundry.ui.kit.capped
import app.pocketfoundry.ui.kit.column
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.onBack
import app.pocketfoundry.ui.kit.openLink
import app.pocketfoundry.ui.kit.row

/** factorio.com's own login page, Steam's sign-in through it included: the session it leaves is FactorioDownload's. */
class SignInActivity : FullScreenActivity() {
    private lateinit var web: WebView
    private var done = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = try {
            WebView(this)
        } catch (e: RuntimeException) {
            Log.w(TAG, "No WebView to sign in with", e)
            Toast.makeText(this, "This phone's WebView is missing or updating, so factorio.com's sign-in can't open: " +
                "tap Import file and pick Factorio's Linux arm64 .tar.xz instead.", Toast.LENGTH_LONG).show()
            return finish()
        }
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.builtInZoomControls = true
        web.settings.displayZoomControls = false
        // At the site's own size, Steam's button is a scroll away from the form.
        web.setInitialScale((resources.displayMetrics.density * 70).toInt())
        web.setDownloadListener { _, _, _, _, _ -> }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                return when {
                    !request.isForMainFrame -> false
                    signedIn(url) -> true.also { finishSignedIn() }
                    allowed(url) -> false
                    else -> true.also {
                        if (url.scheme in listOf("http", "https") && request.hasGesture()) openLink(url.toString())
                    }
                }
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (signedIn(url.toUri())) finishSignedIn()
            }

            override fun onPageFinished(view: WebView, url: String) {
                val page = url.toUri()
                if (!allowed(page, HOSTS.take(1))) return
                // On a phone held sideways the site's banner fills the page, with the form and Steam's button below it.
                if (page.path == "/login")
                    view.evaluateJavascript("document.querySelector('form[action=\"/login\"]')?.closest('.panel')?.scrollIntoView()", null)
                // Steam's sign-in comes back without the login page's next: the site lands wherever it likes.
                else cookies()?.let { cookies ->
                    background("sign-in", { FactorioDownload.signedIn(cookies) }) { if (it.getOrDefault(false)) finishSignedIn() }
                }
            }
        }
        val note = "Sign in to download your Factorio. Pocket Foundry is in no way sanctioned by or associated with " +
            "Wube Software, and clears this sign-in after the download."
        val root = FrameLayout(this).apply {
            setBackgroundColor(Factorio.BODY)
            add(column(context) {
                add(row(context) {
                    add(button(context, "Back", Tone.RED, Arrow.LEFT, size = 15f) { finish() }, height = BUTTON_HEIGHT)
                    add(label(context, note, 13f, Factorio.MUTED).capped(2), 0, weight = 1f, start = 12)
                }, start = 8, top = 6, end = 8, bottom = 6)
                add(web, MATCH, 0, weight = 1f)
            })
        }
        // Full screen, Android leaves the keyboard over the page: the password field would be under it.
        root.setOnApplyWindowInsetsListener { view, insets ->
            val cutout = insets.displayCutout
            val keyboard = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.ime()).bottom else 0
            view.setPadding(cutout?.safeInsetLeft ?: 0, cutout?.safeInsetTop ?: 0, cutout?.safeInsetRight ?: 0,
                maxOf(keyboard, cutout?.safeInsetBottom ?: 0))
            insets
        }
        setContentView(root)
        onBack { web.canGoBack().also { if (it) web.goBack() } }
        if (savedInstanceState == null) {
            signOut()
            web.loadUrl(FactorioDownload.SIGN_IN)
        } else web.restoreState(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onDestroy() {
        if (::web.isInitialized) {
            if (isFinishing) {
                web.clearCache(true)
                if (!done) signOut()
            }
            web.destroy()
        }
        super.onDestroy()
    }

    private fun finishSignedIn() {
        if (done) return
        done = true
        CookieManager.getInstance().flush()
        setResult(RESULT_OK)
        finish()
    }

    companion object {
        private val HOSTS = listOf("factorio.com", "steamcommunity.com", "steampowered.com")

        private fun allowed(url: Uri, hosts: List<String> = HOSTS) = url.scheme == "https" &&
            hosts.any { url.host == it || url.host.orEmpty().endsWith(".$it") }

        private fun signedIn(url: Uri) = allowed(url, HOSTS.take(1)) && url.path == FactorioDownload.SIGNED_IN

        fun cookies(): String? = CookieManager.getInstance().getCookie(FactorioDownload.SITE)

        /** Steam's sign-in too: no one else's, nor this player's, waits in the app for the next download. */
        fun signOut() {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
        }
    }
}
