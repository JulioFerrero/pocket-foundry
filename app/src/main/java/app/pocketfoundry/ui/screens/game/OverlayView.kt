package app.pocketfoundry.ui.screens.game

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.RoundedCorner
import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.withTranslation
import app.pocketfoundry.core.game.FrameRate
import app.pocketfoundry.core.stats.Stat
import app.pocketfoundry.core.stats.StatsSampler
import app.pocketfoundry.core.stats.StatsSource
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.ui.controller.Movable
import app.pocketfoundry.ui.controller.Spot
import app.pocketfoundry.ui.controller.Sprite
import app.pocketfoundry.ui.controller.SpriteSet
import app.pocketfoundry.ui.kit.shown
import kotlin.math.ceil
import kotlin.math.roundToInt

// Rounded corners and cutouts hid one drawn into the game's corner.
@SuppressLint("ViewConstructor")
class OverlayView(context: Context, private val sampler: StatsSource) : View(context), Movable {
    private val density = resources.displayMetrics.density
    var border = 0
    private var spot: Spot? = null
    private val paints = OverlayPaints(context)
    private var look = OverlayStyle.PANEL
    private var rows: List<StatsSampler.Row> = emptyList()
    private var scale = 0f
    private var boxWidth = 0
    private var boxHeight = 0
    private var padLeft = 0
    private var padTop = 0
    private var padRight = 0
    private var padBottom = 0
    private val bitmap = Paint(Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()
    private val graph = RectF()

    var anchored = true
    var style = Settings.Overlay.PANEL
        set(value) {
            field = value
            look = OverlayStyle.of(value)
            resize()
        }
    var stats: List<Stat>
        get() = sampler.stats
        set(value) {
            rows = synchronized(sampler) {
                sampler.stats = value
                sampler.rows()
            }
            resize()
        }
    var aside = false
        set(value) {
            field = value
            invalidate()
        }
    var keys = false
        set(value) {
            field = value
            invalidate()
        }
    var sprites: SpriteSet? = null
        set(value) {
            field = value
            invalidate()
        }
    @Volatile private var sampling: Handler? = null
    // Reading /proc takes a few milliseconds a tick, on the thread that also takes the game's touches.
    private val tick = object : Runnable {
        override fun run() {
            val next = synchronized(sampler) {
                sampler.tick(System.nanoTime())
                sampler.rows()
            }
            post {
                rows = next
                resize()
            }
            sampling?.postDelayed(this, FrameRate.TICK_MS)
        }
    }

    init {
        isClickable = false
        isFocusable = false
        rows = sampler.rows()
        sizeTo(1f)
    }

    private fun sizeTo(scale: Float) {
        if (scale == this.scale) return
        this.scale = scale
        paints.sizeTo(density * scale)
        resize()
    }

    private fun resize() {
        val unit = paints.unit
        val width = look.width(rows, paints).coerceAtLeast(1)
        val height = look.height(rows, paints).coerceAtLeast(1)
        padLeft = (EDGE_DP * unit).roundToInt()
        padTop = padLeft
        padRight = (SHADOW_RIGHT_DP * unit).roundToInt()
        padBottom = (SHADOW_BOTTOM_DP * unit).roundToInt()
        if (width != boxWidth || height != boxHeight) {
            boxWidth = width
            boxHeight = height
            requestLayout()
            post(::place)
        }
        invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) startSampling() else stopSampling()
    }

    override fun onDetachedFromWindow() {
        stopSampling()
        super.onDetachedFromWindow()
    }

    private fun startSampling() {
        if (sampling != null) return
        val thread = HandlerThread("pocketfoundry-overlay").apply { start() }
        sampling = Handler(thread.looper).apply { post(tick) }
    }

    private fun stopSampling() {
        val handler = sampling ?: return
        sampling = null
        handler.removeCallbacks(tick)
        handler.looper.quitSafely()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(boxWidth + padLeft + padRight, boxHeight + padTop + padBottom)

    override fun bounds(out: RectF) {
        if (isShown && width > 0 && !aside) {
            out.set(left.toFloat() + padLeft, top.toFloat() + padTop, 0f, 0f)
            out.right = out.left + boxWidth
            out.bottom = out.top + boxHeight
        } else out.setEmpty()
    }

    override fun moveTo(spot: Spot?, scale: Float) {
        this.spot = spot
        sizeTo(scale)
        place()
    }

    fun show(settings: Settings, border: Int) {
        this.border = border
        shown = settings.overlayStyle != Settings.Overlay.OFF
        if (!shown) return
        style = settings.overlayStyle
        stats = settings.overlayStats
        post(::place)
    }

    fun fit(maxWidth: Int, maxHeight: Int) {
        paints.sizeTo(density)
        val width = look.width(rows, paints) + (EDGE_DP + SHADOW_RIGHT_DP) * density
        val height = look.height(rows, paints) + (EDGE_DP + SHADOW_BOTTOM_DP) * density
        scale = 0f
        sizeTo(minOf(1f, maxWidth / width, maxHeight / height))
    }

    fun place() {
        if (!anchored) return
        val params = layoutParams as? FrameLayout.LayoutParams ?: return
        val screen = parent as? View ?: return
        val spot = spot
        val wide = boxWidth + padLeft + padRight
        val tall = boxHeight + padTop + padBottom
        val boxLeft = if (spot == null) corner(start = true).toFloat() else spot.x * screen.width
        val boxTop = if (spot == null) corner(start = false).toFloat() else spot.y * screen.height
        val left = fit(boxLeft - padLeft, screen.width - wide)
        val top = fit(boxTop - padTop, screen.height - tall)
        if (params.leftMargin == left && params.topMargin == top) return
        params.leftMargin = left
        params.topMargin = top
        layoutParams = params
    }

    private fun fit(at: Float, most: Int) = at.roundToInt().coerceIn(0, maxOf(0, most))

    private fun corner(start: Boolean): Int {
        val insets = rootWindowInsets
        val radius = if (Build.VERSION.SDK_INT >= 31)
            insets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0 else 0
        // A box at d from both edges clears a corner of radius r once d >= r(1 - 1/sqrt 2).
        val clear = ceil(radius * 0.3).toInt()
        val cutout = insets?.displayCutout?.let { if (start) it.safeInsetLeft else it.safeInsetTop } ?: 0
        return maxOf(clear, cutout, border) + (MARGIN_DP * density).roundToInt()
    }

    override fun onDraw(canvas: Canvas) {
        if (aside || rows.isEmpty()) return
        canvas.withTranslation(padLeft.toFloat(), padTop.toFloat()) {
            val suffix = if (keys) "-k" else ""
            val rendered = if (look == OverlayStyle.PANEL && rows.size == 1) sprites?.getOrLoad("fps-panel$suffix") else null
            if (rendered != null) drawRendered(canvas, rows[0], rendered, sprites?.getOrLoad("fps-glass$suffix"))
            else look.draw(canvas, rows, boxWidth.toFloat(), boxHeight.toFloat(), paints)
        }
    }

    private fun drawRendered(canvas: Canvas, row: StatsSampler.Row, panel: Sprite, glass: Sprite?) {
        val w = boxWidth.toFloat()
        val h = boxHeight.toFloat()
        val k = h / panel.controlH
        box.set(w / 2 - panel.cx * k, h / 2 - panel.cy * k, 0f, 0f)
        box.right = box.left + panel.frameW * k
        box.bottom = box.top + panel.frameH * k
        canvas.drawBitmap(panel.bitmap, null, box, bitmap)
        val q = panel.ratio * k
        val text = panel.extra.getJSONObject("text")
        val screen = panel.extra.getJSONObject("display")
        val area = panel.extra.getJSONObject("graph")
        paints.number.textSize = text.getDouble("numberSize").toFloat() * q
        paints.label.textSize = text.getDouble("unitSize").toFloat() * q
        paints.number.textAlign = Paint.Align.RIGHT
        paints.label.textAlign = Paint.Align.RIGHT
        paints.tint(row.worrying)
        val inset = (area.getDouble("y") - screen.getDouble("y")).toFloat() * q
        val displayLeft = box.left + screen.getDouble("x").toFloat() * q
        val displayRight = displayLeft + screen.getDouble("w").toFloat() * q
        val digits = row.text()
        val right = displayLeft + inset + maxOf(paints.numberWidth(row.stat), paints.label.measureText(row.stat.label))
        canvas.drawText(digits, right, box.top + text.getDouble("numberBaseline").toFloat() * q, paints.number)
        canvas.drawText(row.stat.label, right, box.top + text.getDouble("unitBaseline").toFloat() * q, paints.label)
        graph.set(right + inset, box.top + area.getDouble("y").toFloat() * q, displayRight - inset, 0f)
        graph.bottom = graph.top + area.getDouble("h").toFloat() * q
        row.detail?.let { detail ->
            paints.detail.textSize = paints.label.textSize * 0.9f
            paints.detail.textAlign = Paint.Align.RIGHT
            canvas.drawText(detail, graph.right, graph.top + paints.detail.textSize * 0.8f, paints.detail)
            paints.detail.textAlign = Paint.Align.LEFT
            graph.top += paints.detail.textSize + paints.unit
        }
        paints.drawGraph(canvas, row, graph.left, graph.top, graph.right, graph.bottom)
        if (glass != null) canvas.drawBitmap(glass.bitmap, null, box, bitmap)
    }

    private companion object {
        const val MARGIN_DP = 6
        const val EDGE_DP = 1
        const val SHADOW_RIGHT_DP = 5
        const val SHADOW_BOTTOM_DP = 7
    }
}
