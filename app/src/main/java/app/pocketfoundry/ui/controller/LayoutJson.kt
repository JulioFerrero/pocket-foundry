package app.pocketfoundry.ui.controller

import app.pocketfoundry.core.controller.SavedLayout.Snapshot
import app.pocketfoundry.core.controller.SavedLayout.SnapshotControl
import app.pocketfoundry.core.system.floats
import app.pocketfoundry.core.system.ints
import app.pocketfoundry.core.system.objects
import app.pocketfoundry.core.system.strings
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** The defaults can change after a layout is saved. */
internal object LayoutJson {
    // 0.9.1 reads the pad's "controls" with getJSONObject: a phone going back to it would find the layout unreadable.
    fun writePad(controls: List<Control>): JSONObject =
        write(controls).apply { if (!has("controls")) put("controls", JSONObject()) }

    fun writeSets(sets: Map<String, List<Control>>, ownTitles: Map<String, String>, gestures: GestureSends): JSONObject {
        val each = JSONObject()
        for ((key, controls) in sets) write(controls).takeIf { it.length() > 0 }?.let { each.put(key, it) }
        val own = JSONArray(ownTitles.map { (key, title) -> JSONObject().put("key", key).put("title", title) })
        val json = JSONObject().put("sets", each)
        if (own.length() > 0) json.put("own sets", own)
        gestures.write()?.let { json.put("gestures", it) }
        return json
    }

    class Look(val opacity: Float, val hidden: Boolean, val counter: Spot?, val counterScale: Float)

    fun putLook(json: JSONObject, look: Look): JSONObject {
        json.put(Snapshot.OPACITY, look.opacity.toDouble()).put(Snapshot.HIDDEN, look.hidden)
        look.counter?.let { json.put(COUNTER, JSONArray(listOf(it.x.toDouble(), it.y.toDouble()))) }
        if (look.counterScale != 1f) json.put(COUNTER_SCALE, look.counterScale.toDouble())
        return json
    }

    fun readLook(json: JSONObject, defaultOpacity: Float) = Look(
        json.optDouble(Snapshot.OPACITY, defaultOpacity.toDouble()).toFloat(),
        json.optBoolean(Snapshot.HIDDEN, false),
        json.optJSONArray(COUNTER)?.floats()?.takeIf { it.size == 2 }?.let { Spot(it[0], it[1]) },
        json.optDouble(COUNTER_SCALE, 1.0).toFloat(),
    )

    fun keepPlacesBefore099(saved: JSONObject): JSONObject? {
        val edited = EDITS.any { key -> saved.optJSONObject(key)?.let { it.length() > 0 } ?: ((saved.optJSONArray(key)?.length() ?: 0) > 0) }
        if (!edited) return null
        val kept = JSONObject(saved.toString())
        val controls = kept.optJSONObject("controls") ?: JSONObject().also { kept.put("controls", it) }
        for (c in defaultControls()) {
            val (x, y, size) = PLACES_BEFORE_099[c.id] ?: continue
            val own = controls.optJSONArray(c.id)
            controls.put(c.id, JSONArray(listOf(own?.getDouble(0) ?: x, own?.getDouble(1) ?: y,
                                                (own?.getDouble(2) ?: 1.0) * size / c.size)))
        }
        return kept
    }

    fun keepKeysBefore099(saved: JSONObject): JSONObject? {
        val each = saved.optJSONObject("sets") ?: JSONObject()
        val ownSets = saved.optJSONArray("own sets")?.objects().orEmpty().map { it.optString("key") }
        if (ownSets.isEmpty() && each.keys().asSequence().none { key -> each.optJSONObject(key)?.let { it.length() > 0 } == true }) return null
        val kept = JSONObject(saved.toString())
        val sets = kept.optJSONObject("sets") ?: JSONObject().also { kept.put("sets", it) }
        for ((key, places) in KEYS_BEFORE_099 + ownSets.associateWith { OWN_SET_BEFORE_099 }) {
            val set = sets.optJSONObject(key) ?: JSONObject().also { sets.put(key, it) }
            val controls = set.optJSONObject("controls") ?: JSONObject().also { set.put("controls", it) }
            for ((id, place) in places) {
                if (!controls.has(id)) controls.put(id, JSONArray(listOf(place.first, place.second, 1.0)))
            }
        }
        val game = sets.getJSONObject(KeySets.GAME)
        val added = game.optJSONArray("added")?.strings().orEmpty()
        val removed = game.optJSONArray("removed") ?: JSONArray().also { game.put("removed", it) }
        for (id in SHOWN_SINCE_099) if (id !in added) removed.put(id)
        if ("c" in added) {
            val drawers = game.optJSONObject("drawer") ?: JSONObject().also { game.put("drawer", it) }
            if (!drawers.has("c")) drawers.put("c", "")
        }
        return kept
    }

    fun write(controls: List<Control>): JSONObject {
        val json = JSONObject()
        val own = JSONArray()
        for (c in controls.filter { it.own }) {
            own.put(JSONObject().put("id", c.id).put("codes", JSONArray(c.codes.toList())).put("units", c.units.toDouble())
                        .apply { c.shows?.let { put("shows", it) } })
        }
        if (own.length() > 0) json.put("own", own)
        val placed = JSONObject()
        for (c in controls) {
            if (c.x != c.defaultX || c.y != c.defaultY || c.scale != 1f) {
                placed.put(c.id, JSONArray(listOf(c.x.toDouble(), c.y.toDouble(), c.scale.toDouble())))
            }
        }
        if (placed.length() > 0) json.put("controls", placed)
        val removed = controls.filter { it.defaultShown && !it.shown }.map { it.id }
        if (removed.isNotEmpty()) json.put("removed", JSONArray(removed))
        val added = controls.filter { !it.defaultShown && it.shown }.map { it.id }
        if (added.isNotEmpty()) json.put("added", JSONArray(added))
        changes(controls, { it.latch }, { it.defaultLatch })?.let { json.put("latch", it) }
        changes(controls.filter { it.longPressMs > 0 }) { it.longPressMs }?.let { json.put("long", it) }
        changes(controls.filter { it.drawer != it.defaultDrawer }) { it.drawer.orEmpty() }?.let { json.put("drawer", it) }
        val catalog = controls.filter { !it.own }
        changes(catalog.filter { !it.codes.contentEquals(it.defaultCodes) }) { JSONArray(it.codes.toList()) }
            ?.let { json.put("codes", it) }
        changes(catalog.filter { it.units != it.defaultUnits }) { it.units.toDouble() }?.let { json.put("units", it) }
        changes(catalog.filter { it.shows != it.defaultShows }) { it.shows.orEmpty() }?.let { json.put("shows", it) }
        return json
    }

    fun putScreen(json: JSONObject, layout: PadLayout): JSONObject =
        json.put(Snapshot.SCREEN, JSONArray(listOf(layout.width, layout.height))).put(Snapshot.FRAME, layout.frame.roundToInt())

    fun snapshotSets(sets: Map<String, List<Control>>, title: (String) -> String, gestures: GestureSends,
                     pixels: (Control) -> IntArray): JSONObject {
        val each = JSONObject()
        for ((key, controls) in sets) each.put(key, snapshot(controls, pixels).put(Snapshot.TITLE, title(key)))
        val sends = JSONObject()
        for (gesture in Gesture.entries) sends.put(gesture.id, KeyNames.label(gestures[gesture]))
        return JSONObject().put(Snapshot.SETS, each).put(Snapshot.GESTURES, sends)
    }

    fun snapshot(controls: List<Control>, pixels: (Control) -> IntArray): JSONObject {
        val shown = JSONArray()
        for (c in controls.filter { it.shown }) {
            val o = JSONObject().put(SnapshotControl.ID, c.id).put(SnapshotControl.NAME, c.name)
                .put(SnapshotControl.X, fraction(c.x)).put(SnapshotControl.Y, fraction(c.y))
                .put(SnapshotControl.SIZE, fraction(c.size * c.scale))
            if (c.units != 1f) o.put(SnapshotControl.UNITS, c.units.toDouble())
            if (c.inDrawer) o.put(SnapshotControl.DRAWER, c.drawer) else o.put(SnapshotControl.PX, JSONArray(pixels(c).toList()))
            if (c.kind is Kind.Key && c.codes.isNotEmpty()) o.put(SnapshotControl.SENDS, c.label)
            c.shows?.let { o.put(SnapshotControl.SHOWS, it) }
            if (c.latch) o.put(SnapshotControl.LATCH, true)
            if (c.longPressMs > 0) o.put(SnapshotControl.LONG_PRESS_MS, c.longPressMs)
            shown.put(o)
        }
        return JSONObject().put(Snapshot.CONTROLS, shown)
            .put(Snapshot.REMOVED, JSONArray(controls.filter { it.defaultShown && !it.shown }.map { it.id }))
    }

    private fun fraction(value: Float) = (value * 10_000).roundToInt() / 10_000.0

    fun readOwnTitles(json: JSONObject): Map<String, String> {
        val titles = json.optJSONArray("own sets")?.objects().orEmpty()
            .associate { it.getString("key") to it.getString("title") }
        require(titles.keys.all { it.startsWith(KeySets.OWN) }) { "own sets: ${titles.keys}" }
        return titles
    }

    /** A bad value throws here, before any set changes; the step returned puts the layout in place. */
    fun readSets(json: JSONObject, sets: MutableMap<String, MutableList<Control>>, ownTitles: MutableMap<String, String>,
                 gestures: GestureSends, catalog: (String) -> MutableList<Control>): () -> Unit {
        val titles = readOwnTitles(json)
        val lists = KeySets.BUILT_IN.keys.associateWith(sets::getValue) + titles.keys.associateWith(catalog)
        val each = json.optJSONObject("sets") ?: JSONObject()
        val reads = lists.map { (key, controls) -> read(each.optJSONObject(key) ?: JSONObject(), controls) }
        val gesturesRead = gestures.read(json.optJSONObject("gestures"))
        return {
            sets.clear()
            sets.putAll(lists)
            ownTitles.clear()
            ownTitles.putAll(titles)
            reads.forEach { it() }
            gesturesRead()
        }
    }

    /** A bad value throws here, before any control changes; the step returned puts the layout in place. */
    fun read(json: JSONObject, controls: MutableList<Control>): () -> Unit {
        // Before 0.9.6 the player's keys were added again at every game start, and saved so.
        val own = json.optJSONArray("own")?.objects().orEmpty().distinctBy { it.getString("id") }.map { o ->
            Keys.own(o.getString("id"), o.getJSONArray("codes").ints(), o.optDouble("units", 1.0).toFloat(),
                     o.optString("shows").ifEmpty { null })
        }
        val all = controls.filterNot { it.own } + own
        val removed = json.optJSONArray("removed")?.strings()?.toSet().orEmpty()
        val added = json.optJSONArray("added")?.strings()?.toSet().orEmpty()
        val placements = json.byControl(all, "controls") { id ->
            optJSONArray(id)?.let { a ->
                require(a.length() == 3) { "$id has ${a.length()} numbers" }
                a.floats()
            }
        }
        val latch = json.byControl(all, "latch") { optBoolean(it) }
        val long = json.byControl(all, "long") { optInt(it) }
        val drawers = json.byControl(all, "drawer") { optString(it).ifEmpty { null } }
        val sent = json.byControl(all, "codes") { optJSONArray(it)?.ints() }
        val units = json.byControl(all, "units") { getDouble(it).toFloat() }
        val shows = json.byControl(all, "shows") { optString(it).ifEmpty { null } }
        return {
            controls.removeAll { it.own }
            controls += own
            for (c in all) {
                c.resetPlacement()
                if (c.id in removed) c.shown = false
                if (c.id in added) c.shown = true
                latch[c]?.let { c.latch = it }
                long[c]?.let { c.longPressMs = it }
                if (c in drawers) c.drawer = drawers[c]
                sent[c]?.let { c.codes = it }
                units[c]?.let { c.units = it }
                if (c in shows) c.shows = shows[c]
                placements[c]?.let { (x, y, scale) ->
                    c.x = x
                    c.y = y
                    c.scale = scale
                }
            }
        }
    }

    private fun <T> JSONObject.byControl(controls: List<Control>, key: String, value: JSONObject.(String) -> T): Map<Control, T> {
        val saved = optJSONObject(key) ?: return emptyMap()
        return controls.filter { saved.has(it.id) }.associateWith { saved.value(it.id) }
    }

    private fun changes(controls: List<Control>, now: (Control) -> Boolean, default: (Control) -> Boolean): JSONObject? {
        val json = JSONObject()
        for (c in controls) if (now(c) != default(c)) json.put(c.id, now(c))
        return json.takeIf { it.length() > 0 }
    }

    private fun changes(controls: List<Control>, value: (Control) -> Any): JSONObject? {
        val json = JSONObject()
        for (c in controls) json.put(c.id, value(c))
        return json.takeIf { it.length() > 0 }
    }

    private val EDITS = listOf("controls", "removed", "added", "drawer", "latch", "long")
    private val PLACES_BEFORE_099 = mapOf(
        "LS" to Triple(0.10, 0.70, 0.28), "DPAD" to Triple(0.245, 0.88, 0.20), "RS" to Triple(0.64, 0.74, 0.24),
        "Y" to Triple(0.885, 0.635, 0.122), "A" to Triple(0.885, 0.895, 0.122),
        "X" to Triple(0.827, 0.765, 0.122), "B" to Triple(0.943, 0.765, 0.122),
        "LB" to Triple(0.075, 0.42, 0.10), "LT" to Triple(0.17, 0.42, 0.085),
        "RB" to Triple(0.83, 0.42, 0.085), "RT" to Triple(0.925, 0.42, 0.10),
    )
    private val MAP_BEFORE_099 = mapOf(
        "esc" to (0.2399 to 0.0799), "m" to (0.2999 to 0.0799), "t" to (0.3598 to 0.0799), "more" to (0.4198 to 0.0799),
    )
    private val OWN_SET_BEFORE_099 = mapOf("more" to (0.4198 to 0.0799))
    private val KEYS_BEFORE_099 = mapOf(
        KeySets.GAME to MAP_BEFORE_099 + mapOf("123" to (0.4797 to 0.0799), "trackpad" to (0.6921 to 0.41),
                                               "mouse-middle" to (0.5 to 0.5)),
        KeySets.MAP to MAP_BEFORE_099,
    )
    private val SHOWN_SINCE_099 = listOf("tab", "vehicle", "c", "mouse-middle")
    private const val COUNTER = "counter"
    private const val COUNTER_SCALE = "counterScale"
}
