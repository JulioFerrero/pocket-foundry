package app.pocketfoundry.ui.controller

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.mainHandler
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class Sprite(
    val bitmap: Bitmap,
    val frames: Int,
    val frameW: Int,
    val frameH: Int,
    val cx: Float,
    val cy: Float,
    val controlW: Float,
    val controlH: Float,
    val ratio: Float,
    val press: IntArray,
    val release: IntArray,
    val held: Int,
    val fps: Int,
    val base: String?,
    val extra: JSONObject,
)

class SpriteSet internal constructor(internal val sprites: HashMap<String, Sprite>, val toolbar: JSONObject?,
                                     private val later: (String) -> Unit) {
    operator fun get(name: String): Sprite? = sprites[name] ?: null.also { later(name) }
}

/** As hardware bitmaps they're 84 MB of the GPU's memory at 1440. */
object ControlSprites {
    private const val DIR = "controls"
    private const val STEP = 0.05f
    private const val DESIGN_FRAME = 1440f
    // The pad's players never see Mouse & keys' keycaps, but for the dark 1u cap: the pad's More and the keys in it.
    private val LATER = setOf("dpad-up-left", "dpad-up-right", "dpad-down-left", "dpad-down-right",
                              "tool-add", "tool-remove", "tool-smaller", "tool-bigger", "tool-opacity", "tool-reset",
                              "tool-done", "tool-show", "tool-touch", "tool-adjust", "tool-hide", "stick-knob-r",
                              "stick-knob-k", "stick-base-k", "trackpad-k", "fps-panel-k", "fps-glass-k") +
        SpritePainter.CAPS.flatten() - SpritePainter.CAPS[0][0]

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var loaded: SpriteSet? = null
    private var loadedScale = 0f
    private var wantedScale = 0f
    private var generation = 0
    private var entries: JSONObject? = null
    private val loading = HashSet<String>()
    private var ready: () -> Unit = {}

    fun get(context: Context, frame: Float, ready: () -> Unit): SpriteSet? {
        this.ready = ready
        if (frame <= 0f) return loaded
        val scale = scaleFor(frame)
        if (scale != loadedScale && scale != wantedScale) {
            wantedScale = scale
            val app = context.applicationContext
            val made = ++generation
            worker.execute {
                val result = runCatching {
                    val json = app.assets.open("$DIR/sprites.json").bufferedReader().use { JSONObject(it.readText()) }
                    val all = json.getJSONObject("sprites")
                    val sprites = HashMap<String, Sprite>()
                    for (name in all.keys()) if (name !in LATER) sprites[name] = decode(app, all.getJSONObject(name), scale)
                    Triple(json, all, sprites)
                }.onFailure { Log.w(TAG, "controls: sprites not loaded", it) }.getOrNull()
                mainHandler.post {
                    if (made != generation || result == null) return@post result?.third?.values.orEmpty().forEach { it.bitmap.recycle() }
                    val (json, all, sprites) = result
                    loaded?.let { old -> recycleLater(old) }
                    entries = all
                    loading.clear()
                    loaded = SpriteSet(sprites, json.optJSONObject("toolbar")) { more(app, it, scale, made) }
                    loadedScale = scale
                    this.ready()
                }
            }
        }
        return loaded
    }

    fun release() {
        ready = {}
        val gone = loaded ?: return
        loaded = null
        loadedScale = 0f
        wantedScale = 0f
        generation++
        loading.clear()
        recycleLater(gone)
    }

    /** A frame already drawn may still show [set]'s pictures. */
    private fun recycleLater(set: SpriteSet) =
        mainHandler.postDelayed({ set.sprites.values.forEach { it.bitmap.recycle() } }, RECYCLE_DELAY_MS)

    private fun more(context: Context, name: String, scale: Float, made: Int) {
        val entry = entries?.optJSONObject(name) ?: return
        if (made != generation || !loading.add(name)) return
        worker.execute {
            val sprite = runCatching { decode(context, entry, scale) }
                .onFailure { Log.w(TAG, "controls: $name not loaded", it) }.getOrNull()
            mainHandler.post {
                val set = loaded
                if (made != generation || set == null || sprite == null) return@post sprite?.bitmap?.recycle() ?: Unit
                set.sprites[name] = sprite
                ready()
            }
        }
    }

    private fun scaleFor(frame: Float): Float {
        val wanted = (frame / DESIGN_FRAME).coerceAtMost(1f)
        return (wanted / STEP).roundToInt().coerceAtLeast(1) * STEP
    }

    private fun decode(context: Context, entry: JSONObject, scale: Float): Sprite {
        val source = context.assets.open("$DIR/" + entry.getString("file")).use { BitmapFactory.decodeStream(it) }
        val frames = entry.optInt("frames", 1)
        val sourceW = if (frames > 1) entry.getInt("frameW") else entry.getInt("w")
        val sourceH = if (frames > 1) entry.getInt("frameH") else entry.getInt("h")
        val w = (sourceW * scale).roundToInt().coerceAtLeast(1)
        val h = (sourceH * scale).roundToInt().coerceAtLeast(1)
        // Shrunk as one strip, the frames wouldn't stay whole pixels wide.
        val sized = if (w == sourceW && h == sourceH) source else {
            Bitmap.createBitmap(w * frames, h, Bitmap.Config.ARGB_8888).also { out ->
                val canvas = Canvas(out)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                for (f in 0 until frames) {
                    canvas.drawBitmap(source, Rect(f * sourceW, 0, (f + 1) * sourceW, sourceH),
                                      Rect(f * w, 0, (f + 1) * w, h), paint)
                }
                source.recycle()
            }
        }
        val bitmap = sized.copy(Bitmap.Config.HARDWARE, false)?.also { sized.recycle() } ?: sized
        val ratio = w.toFloat() / sourceW
        return Sprite(
            bitmap, frames, w, h,
            entry.optDouble("cx", 0.0).toFloat() * ratio, entry.optDouble("cy", 0.0).toFloat() * ratio,
            entry.optDouble("controlW", sourceW.toDouble()).toFloat() * ratio,
            entry.optDouble("controlH", sourceH.toDouble()).toFloat() * ratio, ratio,
            entry.optJSONArray("press").ints(), entry.optJSONArray("release").ints(),
            entry.optInt("held", 0), entry.optInt("fps", 60), entry.optString("base").ifEmpty { null }, entry,
        )
    }

    private fun JSONArray?.ints() = if (this == null) IntArray(0) else IntArray(length()) { getInt(it) }

    private const val RECYCLE_DELAY_MS = 1000L
}
