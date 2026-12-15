package app.pocketfoundry.ui.kit

import androidx.core.graphics.drawable.toDrawable
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.InputType
import android.text.TextUtils
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.exp
import kotlin.math.roundToInt

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

const val BUTTON_HEIGHT = 44
const val SMALL_HEIGHT = 34

var View.shown: Boolean
    get() = visibility == View.VISIBLE
    set(value) { visibility = if (value) View.VISIBLE else View.GONE }

abstract class PlainDrawable : Drawable() {
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

enum class Frame(val fill: Int, val sprites: (GuiSheet) -> NineSlice) {
    PANEL(Factorio.PANEL, GuiSheet::frame),
    DEEP(Factorio.INSET_DARK, GuiSheet::deepFrame),
    SHALLOW(Factorio.INSET_LIGHT, GuiSheet::shallowFrame),
}

private const val FRAME_BORDER = 4

private class FramedDrawable(context: Context, private val frame: Frame) : PlainDrawable() {
    private val app = context.applicationContext
    private val corner = context.dp(GuiSheet.CORNER)
    private val border = context.dp(FRAME_BORDER.toFloat())
    private val depth = context.dp(6f)
    private val sprite = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val whole = RectF()
    private val inner = RectF()
    private var shade: LinearGradient? = null

    override fun onBoundsChange(bounds: Rect) {
        whole.set(bounds)
        inner.set(bounds.left + border, bounds.top + border, bounds.right - border, bounds.bottom - border)
        if (frame != Frame.PANEL) shade = LinearGradient(0f, inner.top, 0f, inner.top + depth, 0x99000000.toInt(), 0, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val sheet = GuiSprites.get(app)
        if (sheet != null) return frame.sprites(sheet).draw(canvas, whole, corner, sprite)
        paint.shader = null
        paint.color = Factorio.FRAME
        canvas.drawRect(bounds, paint)
        paint.color = frame.fill
        canvas.drawRect(inner, paint)
        if (frame == Frame.PANEL) {
            paint.color = 0x12FFFFFF
            canvas.drawRect(inner.left, inner.top, inner.right, inner.top + depth / 3, paint)
        } else {
            paint.shader = shade
            canvas.drawRect(inner.left, inner.top, inner.right, inner.top + depth, paint)
        }
    }
}

private const val HINT = 0xFF8A8580.toInt()

private fun Context.px(dp: Int) = if (dp > 0) dpi(dp) else dp

// In a row inside a frame, a call with an argument this lacks would fall through to the frame's FrameLayout.add.
fun <V : View> LinearLayout.add(view: V, width: Int = if (orientation == LinearLayout.VERTICAL) MATCH else WRAP, height: Int = WRAP,
                                gravity: Int = -1, weight: Float = 0f, start: Int = 0, top: Int = 0, end: Int = 0, bottom: Int = 0): V {
    val params = LinearLayout.LayoutParams(context.px(width), context.px(height), weight)
    params.gravity = gravity
    params.setMargins(context.dpi(start), context.dpi(top), context.dpi(end), context.dpi(bottom))
    return view.also { addView(it, params) }
}

fun <V : View> FrameLayout.add(view: V, width: Int = MATCH, height: Int = MATCH, gravity: Int = -1,
                               start: Int = 0, top: Int = 0, end: Int = 0, bottom: Int = 0): V {
    val params = FrameLayout.LayoutParams(context.px(width), context.px(height), gravity)
    params.setMargins(context.dpi(start), context.dpi(top), context.dpi(end), context.dpi(bottom))
    return view.also { addView(it, params) }
}

fun LinearLayout.spacer() = add(View(context), 0, 0, weight = 1f)

@SuppressLint("ViewConstructor")
class Fitting(context: Context, gap: Int = 0) : ViewGroup(context) {
    private val gapPx = context.dpi(gap)

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        for (i in 0 until childCount) {
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                                  MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }
        val wanted = (0 until childCount).sumOf { getChildAt(it).measuredHeight } + gapPx * maxOf(0, childCount - 1)
        setMeasuredDimension(width, resolveSize(wanted, heightSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var y = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val fits = y + child.measuredHeight <= height
            if (fits) child.layout(0, y, width, y + child.measuredHeight) else child.layout(0, 0, 0, 0)
            y += child.measuredHeight + gapPx
        }
    }
}

@SuppressLint("ViewConstructor")
class MaxWidth(context: Context, max: Int) : FrameLayout(context) {
    private val maxPx = context.dpi(max)

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val size = MeasureSpec.getSize(widthSpec)
        super.onMeasure(if (size > maxPx) MeasureSpec.makeMeasureSpec(maxPx, MeasureSpec.EXACTLY) else widthSpec,
                        heightSpec)
    }
}

fun row(context: Context, gravity: Int = Gravity.CENTER_VERTICAL, build: LinearLayout.() -> Unit) = LinearLayout(context).apply {
    this.gravity = gravity
    build()
}

fun column(context: Context, gap: Int = 0, build: LinearLayout.() -> Unit = {}) = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    dividerDrawable = GradientDrawable().apply { setSize(0, context.dpi(gap)) }
    build()
}

fun View.pad(horizontal: Int, vertical: Int = horizontal) =
    setPadding(context.dpi(horizontal), context.dpi(vertical), context.dpi(horizontal), context.dpi(vertical))

fun stack(context: Context, frame: Frame, padding: Int = 0, gap: Int = 0, build: LinearLayout.() -> Unit = {}) = column(context, gap) {
    background = FramedDrawable(context, frame)
    val inset = context.dpi(FRAME_BORDER) + context.dpi(padding)
    setPadding(inset, inset, inset, inset)
    build()
}

fun panel(context: Context, title: View, build: LinearLayout.() -> Unit = {}) = stack(context, Frame.PANEL, padding = 8, gap = 10) {
    add(title)
    build()
}

fun panel(context: Context, title: CharSequence, build: LinearLayout.() -> Unit = {}) = panel(context, heading(context, title), build)

fun LinearLayout.message(headline: CharSequence, body: CharSequence?, vararg extra: View) =
    add(stack(context, Frame.SHALLOW, padding = 12, gap = 6) {
        add(label(context, headline, 16f, weight = 600))
        if (body != null) add(label(context, body, 14f, Factorio.MUTED))
        for (view in extra) add(view)
    })

fun buttonBar(context: Context, back: CharSequence, onBack: () -> Unit, vararg actions: View) = row(context) {
    add(button(context, back, Tone.RED, Arrow.LEFT, onClick = onBack), height = BUTTON_HEIGHT)
    spacer()
    actions.forEachIndexed { i, action -> add(action, height = BUTTON_HEIGHT, start = if (i > 0) 4 else 0) }
}

fun groove(context: Context) = View(context).apply {
    background = LayerDrawable(arrayOf(0x10FFFFFF.toDrawable(), Factorio.FRAME.toDrawable())).apply {
        setLayerInsetBottom(1, context.dpi(1))
    }
}

private class BarView(context: Context) : View(context) {
    var fraction = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            if (field < shown) shown = field
            invalidate()
        }
    var sweeping = false
        set(value) { field = value; invalidate() }
    // Progress comes in whole percents, a second apart on a download: the bar glides between them.
    private var shown = 0f
    private var drawnAt = 0L
    private val paint = Paint()

    private fun track(canvas: Canvas) {
        paint.color = 0xFF141314.toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.color = 0xE6000000.toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), context.dp(2f), paint)
    }

    private fun fill(canvas: Canvas, from: Float, to: Float) {
        if (to <= from) return
        val h = height.toFloat()
        val edge = context.dp(3f)
        paint.color = Factorio.BAR
        canvas.drawRect(from, 0f, to, h, paint)
        paint.color = 0xFFF9CF91.toInt()
        canvas.drawRect(from, 0f, to, edge, paint)
        paint.color = 0xFF7A4A10.toInt()
        canvas.drawRect(from, h - edge, to, h, paint)
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        if (sweeping) {
            val w = width.toFloat()
            val at = (now % SWEEP) / SWEEP.toFloat() * 1.4f - 0.4f
            track(canvas)
            fill(canvas, maxOf(0f, at * w), minOf(w, (at + 0.4f) * w))
            postInvalidateOnAnimation()
            return
        }
        val elapsed = (now - drawnAt).coerceIn(0L, 100L) / 1000f
        drawnAt = now
        shown += (fraction - shown) * (1 - exp(-elapsed / 0.3f))
        if (fraction - shown > 0.0005f) postInvalidateOnAnimation() else shown = fraction
        track(canvas)
        fill(canvas, 0f, width * shown)
    }

    private companion object {
        const val SWEEP = 1600L
    }
}

class Progress(context: Context) {
    val text = label(context, "", 15f).capped(1)
    private val percent = label(context, "0%", 18f, Factorio.HEADING, 600)
    private val bar = BarView(context)

    val view = stack(context, Frame.DEEP, padding = 12, gap = 10) {
        add(row(context) {
            add(text, width = 0, weight = 1f)
            add(percent, start = 16)
        })
        add(bar, height = 14)
    }

    fun show(text: CharSequence, done: Float) {
        this.text.text = text
        percent.text = "${(done * 100).roundToInt()}%"
        percent.shown = true
        bar.sweeping = false
        bar.fraction = done
    }

    /** For a wait of no known length. */
    fun busy(text: CharSequence) {
        this.text.text = text
        // Hidden, it would take its height from the row.
        percent.visibility = View.INVISIBLE
        bar.fraction = 0f
        bar.sweeping = true
    }
}

fun label(context: Context, text: CharSequence = "", size: Float = 15f, color: Int = Factorio.TEXT, weight: Int = 400) =
    TextView(context).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        typeface = Factorio.font(context, weight)
        includeFontPadding = false
    }

fun textField(context: Context, hint: CharSequence? = null, size: Float = 14f, lines: Int = 1) = EditText(context).apply {
    this.hint = hint
    textSize = size
    setTextColor(Factorio.TEXT)
    setHintTextColor(HINT)
    background = null
    pad(horizontal = 8, vertical = 6)
    if (lines > 1) {
        minLines = lines
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    } else {
        isSingleLine = true
        // Some phones type password fields on a secure keyboard that can't paste.
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
}

fun heading(context: Context, text: CharSequence, size: Float = 22f) = label(context, text, size, Factorio.HEADING, 600)

fun <T : TextView> T.capped(lines: Int): T = apply {
    maxLines = lines
    ellipsize = TextUtils.TruncateAt.END
}

fun statusLine(context: Context, text: CharSequence = "") = label(context, text, 14f, Factorio.MUTED).capped(2)

fun TextView.say(text: CharSequence, error: Boolean = false) {
    this.text = text
    setTextColor(if (error) Factorio.ERROR else Factorio.MUTED)
    shown = true
}

fun link(context: Context, text: CharSequence, url: String, size: Float = 14f) = label(context, text, size, Factorio.LINK).apply {
    paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
    setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Tone.GREY.glow, Factorio.LINK)))
    setOnClickListener { context.openLink(url) }
}

fun withNote(text: CharSequence, note: CharSequence, color: Int = Factorio.NOTE_ON_GREY, sizeSp: Int = 13, gap: String = "  "): CharSequence =
    SpannableStringBuilder(text).apply {
        val start = length
        append(gap).append(note)
        setSpan(ForegroundColorSpan(color), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(AbsoluteSizeSpan(sizeSp, true), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

fun scrollPane(content: View) = ScrollView(content.context).apply {
    isFillViewport = true
    keepScrollBar()
    addView(content)
}

fun ScrollView.keepScrollBar() {
    isScrollbarFadingEnabled = false
    scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
    setPadding(paddingLeft, paddingTop, context.dpi(10), paddingBottom)
    scrollBarSize = context.dpi(4)
    verticalScrollbarThumbDrawable = GradientDrawable().apply {
        setColor(Factorio.FAINT)
        cornerRadius = context.dpi(2).toFloat()
    }
}
