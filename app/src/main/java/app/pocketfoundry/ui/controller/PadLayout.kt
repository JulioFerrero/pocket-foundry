package app.pocketfoundry.ui.controller

import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import app.pocketfoundry.core.controller.SavedLayout
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.core.system.floats
import app.pocketfoundry.ui.kit.dp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

class PadLayout(private val context: Context, val keysMode: Boolean = false) {
    private val prefs = context.getSharedPreferences(SavedLayout.PREFS, Context.MODE_PRIVATE)

    private val sets = LinkedHashMap<String, MutableList<Control>>()
    private val ownTitles = LinkedHashMap<String, String>()
    var set = if (keysMode) KeySets.GAME else KeySets.PAD
        private set
    val allControls: List<Control> get() = sets.getValue(set)
    val setKeys get() = sets.keys.toList()

    init {
        if (keysMode) KeySets.BUILT_IN.keys.forEach { sets[it] = keys(it) }
        else sets[KeySets.PAD] = defaultControls().toMutableList()
    }
    var shownControls = emptyList<Control>()
        private set
    var drawerKeys = emptyList<Control>()
        private set
    var openDrawer: Control? = null
        private set
    var keyOut: KeyOut? = null
    val gestures = GestureSends()
    /** One set's Shift and another's are the same key. */
    private val latched = HashSet<String>()
    val drawerPanel = RectF()
    /** See-through keycaps show the game's ground on them. */
    private val defaultOpacity = if (keysMode) 1f else DEFAULT_OPACITY
    var opacity = defaultOpacity
        private set
    var hidden = false
    var counter: PointF? = null
    var counterScale = 1f

    var width = 0
        private set
    var height = 0
        private set
    var frame = 0f
        private set
    private val frameWidth get() = frame * FRAME_ASPECT

    fun resize(width: Int, height: Int) {
        this.width = width
        this.height = height
        frame = minOf(height.toFloat(), width / FRAME_ASPECT, context.dp(FRAME_MAX_DP))
        placeDrawer()
        writeSnapshot()
    }

    fun refreshShown() {
        shownControls = allControls.filter { it.shown && !it.inDrawer }
        if (openDrawer?.let { it !in shownControls } == true) openDrawer = null
        drawerKeys = openDrawer?.let { open -> allControls.filter { it.shown && it.drawer == open.id } }.orEmpty()
        placeDrawer()
    }

    private fun keys(set: String) = Keys.controls(set, trackpad = Settings(context).touch == Settings.BOX).toMutableList()

    fun switchTo(target: String) {
        if (target == set || target !in sets) return
        set = target
        openDrawer = null
        refreshShown()
        onSwitch?.invoke(target)
    }

    var onSwitch: ((String) -> Unit)? = null

    fun toggleDrawer(drawer: Control) = if (openDrawer === drawer) closeDrawer() else showDrawer(drawer)

    fun showDrawer(drawer: Control) {
        openDrawer = drawer
        refreshShown()
    }

    fun closeDrawer() {
        openDrawer = null
        drawerKeys = emptyList()
    }

    fun title(set: String) = KeySets.BUILT_IN[set] ?: ownTitles[set] ?: set

    fun isOwnSet(set: String) = set in ownTitles

    fun label(c: Control) = if (c.kind == Kind.Key && c.codes.isEmpty()) c.shows?.let(::title).orEmpty() else c.label

    fun captioned(c: Control) =
        c.name.isNotEmpty() && (c.name != label(c) || c.kind == Kind.Key && KeyNames.sign(c.codes) != null)

    val keypad get() = drawerKeys.none(::captioned)

    fun newSet(): String {
        val n = (ownTitles.keys.mapNotNull { it.removePrefix(KeySets.OWN).toIntOrNull() }.maxOrNull() ?: 0) + 1
        val key = KeySets.OWN + n
        ownTitles[key] = "Set ${KeySets.BUILT_IN.size + n}"
        sets[key] = keys(key)
        switchTo(key)
        // Esc would open Factorio's menu too.
        addOwn(IntArray(0), 2f, KeySets.GAME).apply {
            x = Keys.BACK_X
            y = Keys.TOP_Y
        }
        return key
    }

    fun rename(set: String, title: String) {
        if (set in ownTitles && title.isNotBlank()) ownTitles[set] = title.trim()
    }

    fun removeSet(gone: String) {
        if (gone !in ownTitles) return
        if (set == gone) switchTo(KeySets.GAME)
        sets.remove(gone)
        ownTitles.remove(gone)
        for (controls in sets.values) {
            controls.removeAll { it.own && it.codes.isEmpty() && it.shows == gone }
            controls.filter { it.shows == gone }.forEach { it.shows = null }
        }
        refreshShown()
    }

    fun addOwn(codes: IntArray, units: Float = 1f, shows: String? = null): Control {
        val n = sets.values.flatten().mapNotNull { if (it.own) it.id.removePrefix(OWN_KEY).toIntOrNull() else null }
            .maxOrNull() ?: 0
        val key = Keys.own(OWN_KEY + (n + 1), codes, units, shows)
        sets.getValue(set) += key
        refreshShown()
        return key
    }

    fun remove(c: Control) {
        if (c.own) sets.getValue(set).remove(c) else c.shown = false
        refreshShown()
    }

    fun isLatched(c: Control) = c.latch && c.id in latched

    fun toggleLatched(c: Control): Boolean = if (latched.remove(c.id)) false else latched.add(c.id)

    fun releaseKeys() {
        latched.clear()
        keyOut?.releaseAll()
    }

    fun drawerKeyAt(x: Float, y: Float): Control? {
        if (openDrawer == null) return null
        val r = drawerKeyRadius()
        for (i in drawerKeys.indices) {
            drawerCentre(i, point)
            if (hypot(x - point.x, y - point.y) <= r * DRAWER_REACH) return drawerKeys[i]
        }
        return null
    }

    fun drawerKeyRadius() = frame * DRAWER_KEY / 2

    fun drawerCentre(index: Int, out: PointF) {
        val r = drawerKeyRadius()
        val columns = drawerColumns()
        val pad = r * drawerPad()
        out.set(drawerPanel.left + pad + (index % columns + 0.5f) * r * cellWidth(),
                drawerPanel.top + pad + (index / columns) * r * cellHeight() + if (keypad) r * KEYPAD_PITCH / 2 else r)
    }

    private fun cellWidth() = if (keypad) KEYPAD_PITCH else DRAWER_CELL_WIDTH
    private fun cellHeight() = if (keypad) KEYPAD_PITCH else DRAWER_CELL_HEIGHT
    private fun drawerPad() = if (keypad) 0f else DRAWER_PAD

    private fun drawerColumns() = drawerKeys.size.coerceIn(1, (openDrawer?.kind as? Kind.Drawer)?.columns ?: 1)

    private fun placeDrawer() {
        val drawer = openDrawer ?: return
        val r = drawerKeyRadius()
        val columns = drawerColumns()
        val rows = ceil(drawerKeys.size / columns.toFloat()).toInt().coerceAtLeast(1)
        val pad = r * drawerPad()
        val w = columns * r * cellWidth() + 2 * pad
        val h = rows * r * cellHeight() + 2 * pad
        val left = (if (keysMode) cx(drawer) + halfWidth(drawer) - w else cx(drawer) - w / 2)
            .coerceIn(0f, maxOf(0f, width - w))
        val gap = r * 0.3f
        val top = if (cy(drawer) < height / 2f) cy(drawer) + radius(drawer) + gap else cy(drawer) - radius(drawer) - gap - h
        drawerPanel.set(left, top, left + w, top + h)
    }

    // A layout made on another screen (a foldable, open or shut) may reach past this one.
    fun cx(c: Control) = onScreen(frameLeft(c) + c.x * frameWidth, halfWidth(c), width)
    fun cy(c: Control) = onScreen(frameTop(c) + c.y * frame, radius(c), height)
    fun radius(c: Control) = c.size * c.scale * frame / 2
    fun halfWidth(c: Control) = radius(c) * c.units
    private fun frameLeft(c: Control) = (width - frameWidth) * c.anchor.across
    private fun frameTop(c: Control) = (height - frame) * c.anchor.down
    private fun onScreen(at: Float, half: Float, size: Int) = at.coerceIn(minOf(half, size / 2f), maxOf(size - half, size / 2f))

    fun moveCentre(c: Control, x: Float, y: Float) {
        c.x = (onScreen(x, halfWidth(c), width) - frameLeft(c)) / frameWidth
        c.y = (onScreen(y, radius(c), height) - frameTop(c)) / frame
    }

    fun controlAt(x: Float, y: Float): Control? {
        for (i in shownControls.lastIndex downTo 0) {
            val c = shownControls[i]
            val r = radius(c)
            val dx = abs(x - cx(c))
            val dy = abs(y - cy(c))
            val hit = if (c.units > 1.01f) dx <= (c.units + PILL_REACH_MORE) * r && dy <= PILL_REACH_Y * r
                      else hypot(dx, dy) <= r * c.kind.reach
            if (hit) return c
        }
        return null
    }

    fun reset() {
        sets.getValue(set).removeAll { it.own }
        allControls.forEach { it.resetPlacement() }
        refreshShown()
        opacity = defaultOpacity
        counter = null
        counterScale = 1f
    }

    fun nextOpacity() {
        val i = OPACITIES.indexOfFirst { it >= opacity - 0.01f }
        opacity = OPACITIES[(i + 1) % OPACITIES.size]
    }

    fun load() {
        if (!keysMode) moveOldLayout()
        val saved = prefs.getString(if (keysMode) KEYS_KEY else LAYOUT_KEY, null) ?: return refreshShown()
        try {
            val json = JSONObject(saved)
            val apply = if (keysMode) {
                val each = json.optJSONObject("sets") ?: JSONObject()
                val own = json.optJSONArray("own sets") ?: JSONArray()
                val titles = (0 until own.length()).map { own.getJSONObject(it) }
                    .associate { it.getString("key") to it.getString("title") }
                require(titles.keys.all { it.startsWith(KeySets.OWN) }) { "own sets: ${titles.keys}" }
                val lists = sets.keys.associateWith { sets.getValue(it) } +
                    titles.keys.associateWith(::keys)
                val reads = lists.map { (key, controls) -> each.optJSONObject(key)?.let { LayoutJson.read(it, controls) } }
                val gestureRead = gestures.read(json.optJSONObject("gestures"))
                ({
                    for (gone in ownTitles.keys - titles.keys) sets.remove(gone)
                    ownTitles.clear()
                    for ((key, title) in titles) {
                        ownTitles[key] = title
                        sets[key] = lists.getValue(key)
                    }
                    if (set !in sets) set = KeySets.GAME
                    reads.forEach { it?.invoke() }
                    gestureRead()
                })
            } else LayoutJson.read(json, sets.getValue(KeySets.PAD))
            opacity = json.optDouble("opacity", defaultOpacity.toDouble()).toFloat()
            hidden = json.optBoolean("hidden", false)
            counter = json.optJSONArray("counter")?.floats()?.takeIf { it.size == 2 }?.let { PointF(it[0], it[1]) }
            counterScale = json.optDouble("counterScale", 1.0).toFloat()
            apply()
        } catch (e: Exception) {
            Log.w(TAG, "The saved controller layout is unreadable: $saved", e)
        }
        refreshShown()
    }

    private fun moveOldLayout() {
        val old = prefs.getString(OLD_LAYOUT_KEY, null) ?: return
        if (!prefs.contains(LAYOUT_KEY)) try {
            val json = JSONObject(old)
            val carried = JSONObject().put("opacity", json.optDouble("opacity", DEFAULT_OPACITY.toDouble()))
                .put("hidden", json.optBoolean("hidden", false)).put("controls", JSONObject())
            prefs.edit().putString(LAYOUT_KEY, carried.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "The old controller layout is unreadable: $old", e)
        }
        prefs.edit().remove(OLD_LAYOUT_KEY).apply()
    }

    fun save() {
        val json = if (keysMode) {
            val each = JSONObject()
            for ((key, controls) in sets) LayoutJson.write(controls).takeIf { it.length() > 0 }?.let { each.put(key, it) }
            val own = JSONArray(ownTitles.map { (key, title) -> JSONObject().put("key", key).put("title", title) })
            JSONObject().put("sets", each).apply {
                if (own.length() > 0) put("own sets", own)
                gestures.write()?.let { put("gestures", it) }
            }
        } else LayoutJson.write(allControls).apply { if (!has("controls")) put("controls", JSONObject()) }
        json.put("opacity", opacity.toDouble()).put("hidden", hidden)
        counter?.let { json.put("counter", JSONArray(listOf(it.x.toDouble(), it.y.toDouble()))) }
        if (counterScale != 1f) json.put("counterScale", counterScale.toDouble())
        prefs.edit().putString(if (keysMode) KEYS_KEY else LAYOUT_KEY, json.toString()).apply()
        writeSnapshot()
    }

    private fun writeSnapshot() {
        if (width == 0 || frame == 0f) return
        val pixels = { c: Control ->
            intArrayOf(cx(c).roundToInt(), cy(c).roundToInt(), (2 * halfWidth(c)).roundToInt(), (2 * radius(c)).roundToInt())
        }
        val json = if (keysMode) {
            val each = JSONObject()
            for ((key, controls) in sets) each.put(key, LayoutJson.snapshot(controls, pixels).put("title", title(key)))
            val sends = JSONObject()
            for (gesture in Gesture.entries) sends.put(gesture.id, KeyNames.label(gestures[gesture]))
            JSONObject().put("sets", each).put("gestures", sends)
        } else LayoutJson.snapshot(allControls, pixels)
        json.put("screen", JSONArray(listOf(width, height))).put("frame", frame.roundToInt())
            .put("opacity", opacity.toDouble()).put("hidden", hidden)
        counter?.let { json.put("counter", JSONArray(listOf(it.x.toDouble(), it.y.toDouble()))) }
        if (counterScale != 1f) json.put("counterScale", counterScale.toDouble())
        prefs.edit().putString(if (keysMode) SavedLayout.SNAPSHOT_KEYS else SavedLayout.SNAPSHOT_PAD, json.toString())
            .apply()
    }

    private companion object {
        const val LAYOUT_KEY = SavedLayout.PAD
        const val KEYS_KEY = SavedLayout.KEYS
        const val OWN_KEY = "k"
        const val OLD_LAYOUT_KEY = "layout-hybrid"
        const val DEFAULT_OPACITY = 0.8f
        val OPACITIES = floatArrayOf(0f, 0.1f, 0.35f, 0.55f, 0.8f, 1f)
        const val PILL_REACH_MORE = 0.2f
        const val PILL_REACH_Y = 1.25f
        /** The phone the layout was made on, sideways: 845 × 384 dp. */
        const val FRAME_ASPECT = 2.2f
        /** A tablet's controls would be bigger than a phone's. */
        const val FRAME_MAX_DP = 480f
        const val DRAWER_KEY = 0.115f
        const val DRAWER_CELL_WIDTH = 2.9f
        const val DRAWER_CELL_HEIGHT = 3.1f
        const val DRAWER_PAD = 0.5f
        const val KEYPAD_PITCH = 2.12f
        const val DRAWER_REACH = 1.2f
    }
    private val point = PointF()
}
