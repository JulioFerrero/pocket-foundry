package app.pocketfoundry.ui.kit

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.core.net.toUri
import kotlin.math.roundToInt

// At the game's scale the screens were too big for a phone, with room for little text.
const val UI_SCALE = 0.85f

open class FullScreenActivity(private val scaled: Boolean = true) : ComponentActivity() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        if (scaled) applyOverrideConfiguration(Configuration().apply {
            fontScale = 0f   // the default, 1, would override the player's font size
            densityDpi = (base.resources.configuration.densityDpi * UI_SCALE).roundToInt()
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Otherwise the strip beside the camera cutout shows the theme's own background.
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    override fun onResume() {
        super.onResume()
        immersive()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }
}

/** Configuration.screenWidthDp keeps Android's unscaled dp. */
val Context.screenWidthDp: Int get() = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt()

fun Context.dp(value: Float) = value * resources.displayMetrics.density

fun Context.dpi(value: Int) = (value * resources.displayMetrics.density).roundToInt()

fun Activity.immersive() {
    if (Build.VERSION.SDK_INT < 30) {
        @Suppress("DEPRECATION")
        window.decorView.run {
            systemUiVisibility = systemUiVisibility or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        }
        return
    }
    window.insetsController?.apply {
        hide(WindowInsets.Type.systemBars())
        systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}

fun View.padForCutout() = setOnApplyWindowInsetsListener { view, insets ->
    val cutout = insets.displayCutout
    view.setPadding(cutout?.safeInsetLeft ?: 0, cutout?.safeInsetTop ?: 0, cutout?.safeInsetRight ?: 0, cutout?.safeInsetBottom ?: 0)
    insets
}

fun Context.copy(label: String, text: String) =
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))

/** The phone's browser, for a link another app also claims; null if there is none to ask for. */
fun Context.browser(): String? {
    val web = Intent(Intent.ACTION_VIEW, "https://example.com".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    val browsers = packageManager.queryIntentActivities(web, 0).map { it.activityInfo.packageName }
    val chosen = packageManager.resolveActivity(web, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    return chosen?.takeIf { it in browsers } ?: browsers.firstOrNull()
}

/** Some handhelds and TVs have no browser, and the crash would take a running game's display with it. */
fun Context.openLink(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (e: ActivityNotFoundException) {
        copy(url, url)
        Toast.makeText(this, "No browser to open it in. The link is copied.", Toast.LENGTH_LONG).show()
    }
}

fun ComponentActivity.onBack(handled: () -> Boolean) {
    onBackPressedDispatcher.addCallback(this) {
        if (handled()) return@addCallback
        isEnabled = false
        onBackPressedDispatcher.onBackPressed()
        isEnabled = true
    }
}
