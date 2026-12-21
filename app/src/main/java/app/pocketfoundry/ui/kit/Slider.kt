package app.pocketfoundry.ui.kit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.widget.SeekBar
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor", "AppCompatCustomView")
class Slider(context: Context, private val range: IntRange, private val step: Int, name: String,
             private val onChange: (Int) -> Unit) : SeekBar(context) {
    var value: Int
        get() = range.first + progress * step
        set(value) {
            progress = ((value.coerceIn(range) - range.first) / step.toFloat()).roundToInt()
        }

    init {
        max = (range.last - range.first) / step
        keyProgressIncrement = 1
        background = null
        contentDescription = name
        progressDrawable = TrackDrawable(context)
        thumb = ThumbDrawable(context)
        splitTrack = false
        val half = context.dpi(THUMB_WIDTH) / 2
        thumbOffset = half
        setPadding(half, 0, half, 0)
        setOnSeekBarChangeListener(object : OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) stateDescription = "$value%"
                if (fromUser) onChange(value)
            }

            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
    }

    private class ThumbDrawable(context: Context) : ButtonDrawable(context, Tone.GREY) {
        private val wide = context.dpi(THUMB_WIDTH)
        private val tall = context.dpi(THUMB_HEIGHT)

        override fun getIntrinsicWidth() = wide
        override fun getIntrinsicHeight() = tall
    }

    private class TrackDrawable(context: Context) : PlainDrawable() {
        private val half = context.dp(TRACK_HEIGHT) / 2
        private val corner = context.dp(2f)
        private val edge = context.dp(1.5f)
        private val groove = RectF()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onLevelChange(level: Int): Boolean {
            invalidateSelf()
            return true
        }

        override fun draw(canvas: Canvas) {
            val middle = bounds.exactCenterY()
            groove.set(bounds.left.toFloat(), middle - half, bounds.right.toFloat(), middle + half)
            paint.color = Factorio.INSET_DARK
            canvas.drawRoundRect(groove, corner, corner, paint)
            groove.inset(edge, edge)
            groove.right = groove.left + groove.width() * level / FULL_LEVEL
            paint.color = Factorio.BAR
            canvas.drawRoundRect(groove, corner, corner, paint)
        }
    }

    private companion object {
        const val THUMB_WIDTH = 24
        const val THUMB_HEIGHT = 32
        const val TRACK_HEIGHT = 9f
        const val FULL_LEVEL = 10_000f
    }
}
