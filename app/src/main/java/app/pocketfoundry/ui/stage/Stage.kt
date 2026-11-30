package app.pocketfoundry.ui.stage

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.View
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.background
import kotlin.math.floor
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
class Stage(context: Context, private val paths: Paths) : View(context), Choreographer.FrameCallback {
    enum class Scene { WELCOME, IMPORT, FACTORY }

    private class Fade(var from: Float, var to: Float, var at: Long) {
        fun value(now: Long) = mix(from, to, eased(at, now))
        fun moving(now: Long) = now - at < FADE_MS

        fun retarget(target: Float, now: Long) {
            from = value(now)
            to = target
            at = now
        }
    }

    private class Layer(val drawing: Drawing, dim: Float, saturate: Float, val shownAt: Long) {
        val dim = Fade(dim, dim, shownAt)
        val saturate = Fade(saturate, saturate, shownAt)
        var hiddenAt = -1L
        val hidden get() = hiddenAt >= 0
        fun fading(now: Long) = now - shownAt < FADE_MS || hidden || dim.moving(now) || saturate.moving(now)
        fun alpha(now: Long) = eased(shownAt, now) * if (hidden) 1 - eased(hiddenAt, now) else 1f
    }

    private class Wanted(val scene: Scene, val dim: Float, val saturate: Float)

    private val welcome = Blueprint(welcome = true)
    private val importing = Blueprint(welcome = false)
    private var factory: Drawing? = null
    private var loadingFactory = false
    private val layers = ArrayList<Layer>()
    private var wanted: Wanted? = null
    private var running = false
    private var released = false
    private var lastTick = -1L
    private val layerPaint = Paint()
    private val saturations = arrayOfNulls<ColorFilter>(SATURATION_STEPS)

    init {
        setBackgroundColor(BACKGROUND)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun show(scene: Scene, dim: Float = 1f, saturate: Float = 1f) {
        wanted = Wanted(scene, dim, saturate)
        val drawing = when (scene) {
            Scene.WELCOME -> welcome
            Scene.IMPORT -> importing
            Scene.FACTORY -> factory ?: return loadFactory()
        }
        val now = SystemClock.uptimeMillis()
        val top = layers.lastOrNull()?.takeIf { !it.hidden }
        if (top?.drawing === drawing) {
            if (top.dim.to != dim || top.saturate.to != saturate) {
                top.dim.retarget(dim, now)
                top.saturate.retarget(saturate, now)
            }
            return
        }
        top?.hiddenAt = now
        layers.removeAll { it.drawing === drawing }
        layers += Layer(drawing, dim, saturate, now)
        if (drawing.born < 0) drawing.born = now
        invalidate()
    }

    fun progress(value: Int) {
        importing.percent = value
    }

    fun pause() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    fun resume() {
        if (running) return
        running = true
        lastTick = -1
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun release() {
        released = true
        pause()
        factory?.release()
        layers.clear()
    }

    private fun loadFactory() {
        if (loadingFactory) return
        loadingFactory = true
        background("stage", { Factory(paths.baseGraphics) }) { result ->
            val loaded = result.onFailure { Log.w(TAG, "The factory can't be drawn: $it") }.getOrNull()
            if (released) {
                loaded?.release()
                return@background
            }
            // No game, or a game version that moved the sprites.
            factory = loaded ?: welcome
            wanted?.let { if (it.scene == Scene.FACTORY) show(it.scene, it.dim, it.saturate) }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        resume()
    }

    override fun onDetachedFromWindow() {
        pause()
        super.onDetachedFromWindow()
    }

    // An iterator would be allocated every frame.
    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val now = SystemClock.uptimeMillis()
        var fading = false
        var fps = 0
        for (n in layers.lastIndex downTo 0) {
            val layer = layers[n]
            if (layer.hidden && now - layer.hiddenAt > FADE_MS) {
                layers.removeAt(n)
                continue
            }
            if (layer.fading(now)) fading = true
            fps = maxOf(fps, layer.drawing.fps)
        }
        val tick = now * fps / 1000
        if (fading || (fps > 0 && tick != lastTick)) invalidate()
        lastTick = tick
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        for (n in layers.indices) {
            val layer = layers[n]
            val alpha = layer.alpha(now)
            if (alpha <= 0f) continue
            val saturation = saturation(layer.saturate.value(now))
            val apart = alpha < 1f || saturation != null
            if (apart) {
                layerPaint.alpha = (alpha * 255).toInt()
                layerPaint.colorFilter = saturation
                canvas.saveLayer(null, layerPaint)
            }
            layer.drawing.draw(canvas, width, height, (now - layer.drawing.born) / 1000.0)
            val dim = layer.dim.value(now)
            if (dim < 1f) canvas.drawColor(((1 - dim) * 255).toInt() shl 24)
            if (apart) canvas.restore()
        }
    }

    private fun saturation(value: Float): ColorFilter? {
        val step = (value * SATURATION_STEPS).roundToInt().coerceAtLeast(0)
        if (step >= SATURATION_STEPS) return null
        return saturations[step] ?: ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(step / SATURATION_STEPS.toFloat()) })
            .also { saturations[step] = it }
    }

    companion object {
        const val BACKGROUND = 0xFF091726.toInt()
        private const val FADE_MS = 800L
        private const val SATURATION_STEPS = 32

        private fun eased(since: Long, now: Long) = easeOut((now - since) / FADE_MS.toFloat())
    }
}

abstract class Drawing {
    var born = -1L
    abstract val fps: Int
    abstract fun draw(canvas: Canvas, width: Int, height: Int, time: Double)
    open fun release() {}

    protected fun cover(canvas: Canvas, width: Int, height: Int, w: Float, h: Float) {
        val scale = maxOf(width / w, height / h)
        canvas.translate((width - w * scale) / 2, (height - h * scale) / 2)
        canvas.scale(scale, scale)
    }
}

/** x % 1 leaves a negative x negative. */
internal fun frac(x: Double) = x - floor(x)

internal fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

internal fun easeOut(x: Float): Float {
    val rest = 1 - x.coerceIn(0f, 1f)
    return 1 - rest * rest
}

internal fun smooth(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}

internal fun elliptical(cx: Float, cy: Float, rx: Float, ry: Float, colors: IntArray, stops: FloatArray?) =
    RadialGradient(cx, cy, rx, colors, stops, Shader.TileMode.CLAMP).apply {
        setLocalMatrix(Matrix().apply { setScale(1f, ry / rx, cx, cy) })
    }
