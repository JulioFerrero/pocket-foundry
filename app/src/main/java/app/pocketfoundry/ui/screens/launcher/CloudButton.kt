package app.pocketfoundry.ui.screens.launcher

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import androidx.core.graphics.drawable.toDrawable
import androidx.core.graphics.withRotation
import app.pocketfoundry.core.steam.SteamSync
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Frame
import app.pocketfoundry.ui.kit.Tone
import app.pocketfoundry.ui.kit.add
import app.pocketfoundry.ui.kit.column
import app.pocketfoundry.ui.kit.label
import app.pocketfoundry.ui.kit.pad
import app.pocketfoundry.ui.kit.row
import app.pocketfoundry.ui.kit.shown
import app.pocketfoundry.ui.kit.stack
import app.pocketfoundry.ui.screens.saves.CloudMark
import app.pocketfoundry.ui.screens.saves.cloudLook

class CloudButton(context: Context, onClick: () -> Unit) {
    private val icon = CloudIcon(context)
    private val words = label(context, "", 13f, Factorio.MUTED, 600)
    private val face = row(context) {
        pad(horizontal = 10, vertical = 6)
        gravity = Gravity.CENTER_VERTICAL
        add(icon, 40, 32)
        add(column(context, gap = 3) {
            add(label(context, "Steam Cloud", 15f, Factorio.HEADING, 600))
            add(words)
        }, start = 10)
    }.apply {
        background = RippleDrawable(ColorStateList.valueOf(Factorio.INSET_LIGHT), null, Color.WHITE.toDrawable())
        isFocusable = true
        setOnClickListener { onClick() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
    }
    val view: View = stack(context, Frame.PANEL, padding = 4) { add(face) }

    fun update(shown: Boolean, idle: Boolean) {
        view.shown = shown
        face.isEnabled = idle
        val look = cloudLook(SteamSync.status)
        icon.mark = look.mark
        words.text = look.words
        words.setTextColor(colour(look.mark))
        face.contentDescription = "Steam Cloud: ${look.words}"
    }
}

private fun colour(mark: CloudMark) = when (mark) {
    CloudMark.NONE -> Factorio.MUTED
    CloudMark.WORKING -> Factorio.LINK
    CloudMark.DONE -> Tone.GREEN.light
    CloudMark.NEEDS_YOU -> Factorio.BAR
    CloudMark.WRONG -> Factorio.ERROR
}

private class CloudIcon(context: Context) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.BLACK
    }
    private val cloud = Path()
    private val sign = Path()
    private val ring = RectF()
    private var badgeX = 0f
    private var badgeY = 0f
    private var radius = 0f

    var mark = CloudMark.NONE
        set(value) {
            if (field == value) return
            field = value
            shapeSign()
            invalidate()
        }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val u = minOf(w / 40f, h / 32f)
        cloud.rewind()
        cloud.addCircle(11 * u, 19 * u, 8 * u, Path.Direction.CW)
        cloud.addCircle(19 * u, 12 * u, 10 * u, Path.Direction.CW)
        cloud.addCircle(28 * u, 18 * u, 8 * u, Path.Direction.CW)
        cloud.addRect(11 * u, 17 * u, 28 * u, 27 * u, Path.Direction.CW)
        radius = 8.5f * u
        badgeX = 30.5f * u
        badgeY = 22.5f * u
        line.strokeWidth = 2.4f * u
        shapeSign()
    }

    private fun shapeSign() {
        val r = radius
        val x = badgeX
        val y = badgeY
        sign.rewind()
        when (mark) {
            CloudMark.DONE -> {
                sign.moveTo(x - r * 0.42f, y + r * 0.04f); sign.lineTo(x - r * 0.1f, y + r * 0.36f); sign.lineTo(x + r * 0.45f, y - r * 0.32f)
            }
            CloudMark.NEEDS_YOU -> {
                sign.moveTo(x, y - r * 0.5f); sign.lineTo(x, y + r * 0.08f); sign.moveTo(x, y + r * 0.48f); sign.lineTo(x, y + r * 0.5f)
            }
            CloudMark.WRONG -> {
                sign.moveTo(x - r * 0.34f, y - r * 0.34f); sign.lineTo(x + r * 0.34f, y + r * 0.34f)
                sign.moveTo(x + r * 0.34f, y - r * 0.34f); sign.lineTo(x - r * 0.34f, y + r * 0.34f)
            }
            CloudMark.NONE, CloudMark.WORKING -> {}
        }
        ring.set(x - r * 0.5f, y - r * 0.5f, x + r * 0.5f, y + r * 0.5f)
    }

    override fun onDraw(canvas: Canvas) {
        fill.color = Factorio.TEXT
        canvas.drawPath(cloud, fill)
        if (mark == CloudMark.NONE) return
        fill.color = Factorio.PANEL
        canvas.drawCircle(badgeX, badgeY, radius * 1.22f, fill)
        fill.color = colour(mark)
        canvas.drawCircle(badgeX, badgeY, radius, fill)
        if (mark != CloudMark.WORKING) return canvas.drawPath(sign, line)
        val turn = SystemClock.uptimeMillis() % TURN_MS * 360f / TURN_MS
        canvas.withRotation(turn, badgeX, badgeY) { drawArc(ring, 0f, 250f, false, line) }
        postInvalidateOnAnimation()
    }

    private companion object {
        const val TURN_MS = 1100L
    }
}
