package app.pocketfoundry.ui.controller

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import android.view.View
import app.pocketfoundry.core.controller.Input
import app.pocketfoundry.core.controller.VirtualPad
import app.pocketfoundry.core.controller.VirtualPad.Source.SCREEN
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.mainHandler
import app.pocketfoundry.ui.kit.GuiSheet
import app.pocketfoundry.ui.kit.GuiSprites
import kotlin.math.abs

@SuppressLint("ViewConstructor")
class ControllerView(activity: Activity, private val input: Input, private val counter: Movable,
                     private val onSprites: (SpriteSet?) -> Unit = {}) : View(activity) {
    private val layout = PadLayout(activity, keysMode = input == Input.KEYS)
    private val painter = PadPainter(activity, layout)
    private val toolbar = Toolbar(layout, painter) { editor.active }
    private val editor: LayoutEditor = LayoutEditor(layout, painter, toolbar, counter, ::haptic)
    private val panels = if (input == Input.KEYS) {
        KeyPanels(activity, layout, painter) {
            layout.refreshShown()
            invalidate()
        }.also { editor.panels = it }
    } else null
    private val vibrator = activity.getSystemService(Vibrator::class.java)
    private val settings = Settings(activity)
    private val pressed = arrayOfNulls<Control>(POINTER_IDS)
    private val counterBox = RectF()

    val windowOpen get() = layout.set == KeySets.WINDOW
    val panelOpen get() = panels?.open == true
    var onSetShown: ((String) -> Unit)?
        get() = layout.onSwitch
        set(value) { layout.onSwitch = value }
    var onKeyboard: () -> Unit = {}
    var onEditorDone: (() -> Unit)? = null

    var keyOut: KeyOut?
        get() = layout.keyOut
        set(value) { layout.keyOut = value }

    val gestureOut = object : GestureOut {
        override fun sends(gesture: Gesture) = layout.gestures[gesture]
        override fun press(codes: IntArray) { layout.keyOut?.press(codes) }
        override fun release(codes: IntArray) { layout.keyOut?.release(codes) }
        override fun heldButtons() = layout.keyOut?.heldButtons() ?: IntArray(0)

        override fun tap(codes: IntArray) {
            val out = layout.keyOut ?: return
            out.press(codes)
            out.release(codes)
            // Esc closes what Factorio had open.
            if (!codes.contentEquals(ESC)) return
            layout.closeDrawer()
            layout.switchTo(KeySets.GAME)
            invalidate()
        }
    }

    var padInHand = false
        set(value) {
            if (field == value) return
            field = value
            if (stepAside) releaseAll() else invalidate()
        }

    // Factorio in its keyboard mode doesn't take a controller.
    private val stepAside get() = (input == Input.KEYBOARD || input == Input.PAD && padInHand) && !editor.active
    private val controlsShown get() = !stepAside && !layout.hidden

    init {
        reload()
    }

    fun closePanel() {
        panels?.close()
    }

    fun reload() {
        layout.load()
        counter.moveTo(layout.counter, layout.counterScale)
        invalidate()
    }

    fun startEditing() {
        layout.closeDrawer()
        releaseAll()
        layout.hidden = false
        editor.active = true
        invalidate()
    }

    fun trackpadBoxAt(x: Float, y: Float): Boolean {
        if (!controlsShown || editor.active) return false
        if (layout.controlAt(x, y)?.kind is Kind.Trackpad) return true
        if (settings.touch != Settings.Touch.BOX) return false
        val pad = layout.shownControls.firstOrNull { it.kind.isRightStick } ?: return false
        // The pad is wider than the stick it stands for.
        val r = layout.radius(pad)
        val onPad = abs(x - layout.cx(pad)) <= r * Kind.Trackpad.HALF_WIDTH && abs(y - layout.cy(pad)) <= r
        val over = layout.controlAt(x, y)
        return onPad && (over == null || over === pad)
    }

    fun pointerDown(id: Int, x: Float, y: Float): Boolean {
        when {
            toolbar.press(id, tools(), x, y, controlsShown) -> {}
            !controlsShown -> return false
            editor.active -> editor.down(id, x, y)
            else -> {
                val inDrawer = layout.drawerKeyAt(x, y)
                if (inDrawer != null) return press(id, inDrawer, x, y)
                val control = layout.controlAt(x, y)
                if (layout.openDrawer != null) {
                    val onPanel = layout.drawerPanel.contains(x, y)
                    if (!onPanel) layout.closeDrawer()
                    if (onPanel || control == null || control.kind is Kind.Drawer) {
                        invalidate()
                        return true
                    }
                }
                return press(id, control ?: return false, x, y)
            }
        }
        invalidate()
        return true
    }

    private fun press(id: Int, control: Control, x: Float, y: Float): Boolean {
        pressed[id] = control
        if (control.press(id, x, y, layout)) haptic(if (control.kind is Kind.Dpad) TICK else CLICK)
        if (control.waiting) {
            mainHandler.removeCallbacksAndMessages(control)
            mainHandler.postAtTime({ longPressed(control) }, control, SystemClock.uptimeMillis() + control.longPressMs)
            invalidate()
            return true
        }
        acted(control)
        invalidate()
        return true
    }

    private fun longPressed(control: Control) {
        if (!control.longPressed()) return
        haptic(CLICK)
        acted(control)
        invalidate()
    }

    private fun acted(control: Control) {
        when (val k = control.kind) {
            is Kind.Drawer -> layout.toggleDrawer(control)
            is Kind.ToolKey -> {
                layout.closeDrawer()
                use(k.tool)
            }
            Kind.Key -> control.shows?.let { layout.switchTo(KeySets.next(layout.set, it)) }
            else -> {}
        }
    }

    fun pointerMove(id: Int, x: Float, y: Float) {
        if (editor.active) {
            if (editor.move(id, x, y)) invalidate()
            return
        }
        val control = pressed[id] ?: return
        if (control.pointers[0] != id || !control.kind.follows) return
        if (control.follow(x, y, layout)) haptic(TICK)
        invalidate()
    }

    fun pointerUp(id: Int) {
        val tool = toolbar.lift(id)
        if (tool != null) return use(tool)
        editor.up(id)
        if (editor.active) invalidate()
        val control = pressed[id] ?: return
        pressed[id] = null
        if (control.lift(id)) invalidate()
    }

    fun releaseAll() {
        toolbar.releaseAll()
        editor.releaseAll()
        // Fingers may be on keys of a set no longer shown.
        for (c in pressed) c?.let { it.pointers.clear(); it.release() }
        pressed.fill(null)
        layout.shownControls.forEach { it.pointers.clear(); it.release() }
        layout.drawerKeys.forEach { it.pointers.clear(); it.release() }
        layout.releaseKeys()
        VirtualPad.release(SCREEN)
        invalidate()
    }

    private fun use(tool: Tool) {
        haptic(CLICK)
        when (tool) {
            Tool.ADJUST -> startEditing()
            Tool.KEYBOARD -> onKeyboard()
            Tool.HIDE -> { releaseAll(); layout.hidden = true; layout.save() }
            Tool.SHOW -> { layout.hidden = false; layout.save() }
            else -> {
                editor.use(tool)
                if (!editor.active) {
                    panels?.close()
                    onEditorDone?.invoke()
                }
            }
        }
        invalidate()
    }

    fun finishEditing() {
        if (editor.active) use(Tool.DONE)
    }

    private fun tools() = when {
        editor.active -> if (input == Input.KEYS) Toolbar.EDITING_KEYS else Toolbar.EDITING
        input == Input.KEYBOARD -> Toolbar.NONE
        // A real controller still needs the phone's keyboard, for typing names.
        padInHand -> Toolbar.PAD_IN_HAND
        layout.hidden -> Toolbar.HIDDEN
        else -> Toolbar.NONE
    }

    override fun onDraw(canvas: Canvas) {
        val tools = tools()
        if (tools.isEmpty() && !controlsShown) return
        val sheet = GuiSprites.get(context)
        painter.box = settings.touch == Settings.Touch.BOX
        if (editor.active) canvas.drawColor(EDITOR_SHADE)
        takeSprites()
        val now = SystemClock.uptimeMillis()
        var moving = false
        if (controlsShown) {
            if (drawShownControls(canvas, sheet, now)) moving = true
            if (painter.drawDrawer(canvas, sheet, editor.selected, now) == Drawn.MOVING) moving = true
        }
        if (editor.active) editor.drawSets(canvas)
        if (editor.counterSelected) drawCounterSelection(canvas)
        if (tools.isNotEmpty() && toolbar.draw(canvas, sheet, tools, editor.adding, now) == Drawn.MOVING) moving = true
        if (moving) postInvalidateOnAnimation()
        if (editor.adding) editor.drawAddList(canvas, sheet, now)
    }

    private fun takeSprites() {
        val sprites = ControlSprites.get(context, layout.frame, ::invalidate)
        if (sprites === painter.sprites.sprites) return
        painter.sprites.sprites = sprites
        onSprites(sprites)
    }

    // The view's own alpha would fade the editor's and the drawer's panels too.
    private fun drawShownControls(canvas: Canvas, sheet: GuiSheet?, now: Long): Boolean {
        val opacity = if (editor.active) maxOf(layout.opacity, EDITING_OPACITY) else layout.opacity
        if (opacity >= 1f) return drawControls(canvas, sheet, now) { true }
        val layer = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (opacity * 255).toInt())
        val fadedMoving = drawControls(canvas, sheet, now) { it.kind !is Kind.Drawer }
        canvas.restoreToCount(layer)
        val drawersMoving = drawControls(canvas, sheet, now) { it.kind is Kind.Drawer }
        return fadedMoving || drawersMoving
    }

    private inline fun drawControls(canvas: Canvas, sheet: GuiSheet?, now: Long, which: (Control) -> Boolean): Boolean {
        val controls = layout.shownControls
        var moving = false
        // An iterator would be allocated every frame.
        for (i in controls.indices) {
            val c = controls[i]
            if (which(c) && painter.draw(canvas, sheet, c, c === editor.selected, now) == Drawn.MOVING) moving = true
        }
        return moving
    }

    private fun drawCounterSelection(canvas: Canvas) {
        counter.bounds(counterBox)
        if (!counterBox.isEmpty) painter.drawSelection(canvas, counterBox)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layout.resize(w, h)

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        painter.sprites.sprites = null
        onSprites(null)
        ControlSprites.release()
    }

    // Termux:X11's activity lives through a display size change, which changes the density but maybe not the size.
    override fun onConfigurationChanged(newConfig: Configuration) = layout.resize(width, height)

    private fun haptic(effect: VibrationEffect) {
        if (settings.vibration) vibrator?.vibrate(effect)
    }

    companion object {
        private const val EDITING_OPACITY = 0.35f
        /** Android numbers a gesture's fingers 0 to 31. */
        const val POINTER_IDS = 32
        // One would be made with every touch.
        val TICK: VibrationEffect = VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
        val CLICK: VibrationEffect = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
        private const val EDITOR_SHADE = 0x55000000
        private val ESC = intArrayOf(KeyEvent.KEYCODE_ESCAPE)
    }
}
