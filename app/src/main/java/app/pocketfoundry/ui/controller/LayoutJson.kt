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

    fun putCommon(json: JSONObject, layout: PadLayout): JSONObject {
        json.put("opacity", layout.opacity.toDouble()).put("hidden", layout.hidden)
        layout.counter?.let { json.put("counter", JSONArray(listOf(it.x.toDouble(), it.y.toDouble()))) }
        if (layout.counterScale != 1f) json.put("counterScale", layout.counterScale.toDouble())
        return json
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

    fun readSets(json: JSONObject, sets: Map<String, MutableList<Control>>, gestures: GestureSends): () -> Unit {
        val each = json.optJSONObject("sets") ?: JSONObject()
        val reads = sets.mapNotNull { (key, controls) -> each.optJSONObject(key)?.let { read(it, controls) } }
        val gesturesRead = gestures.read(json.optJSONObject("gestures"))
        return {
            reads.forEach { it() }
            gesturesRead()
        }
    }

    fun read(json: JSONObject, controls: MutableList<Control>): () -> Unit {
        val own = json.optJSONArray("own")?.objects().orEmpty().map { o ->
            Keys.own(o.getString("id"), o.getJSONArray("codes").ints(), o.optDouble("units", 1.0).toFloat(),
                     o.optString("shows").ifEmpty { null })
        }
        val all = controls.filterNot { it.own } + own
        val removed = json.optJSONArray("removed")?.strings()?.toSet().orEmpty()
        val added = json.optJSONArray("added")?.strings()?.toSet().orEmpty()
        val placed = json.optJSONObject("controls") ?: JSONObject()
        val placements = all.associateWith { c ->
            placed.optJSONArray(c.id)?.let { a ->
                require(a.length() == 3) { "${c.id} has ${a.length()} numbers" }
                a.floats()
            }
        }
        val latch = json.optJSONObject("latch") ?: JSONObject()
        val long = json.optJSONObject("long") ?: JSONObject()
        val drawer = json.optJSONObject("drawer") ?: JSONObject()
        val codes = json.optJSONObject("codes") ?: JSONObject()
        val sent = all.associateWith { c -> codes.optJSONArray(c.id)?.ints() }
        val units = json.optJSONObject("units") ?: JSONObject()
        val shows = json.optJSONObject("shows") ?: JSONObject()
        return {
            controls.removeAll { it.own }
            controls += own
            for ((c, placement) in placements) {
                c.resetPlacement()
                if (c.id in removed) c.shown = false
                if (c.id in added) c.shown = true
                c.latch = latch.optBoolean(c.id, c.defaultLatch)
                c.longPressMs = long.optInt(c.id, 0)
                if (drawer.has(c.id)) c.drawer = drawer.getString(c.id).ifEmpty { null }
                sent[c]?.let { c.codes = it }
                if (units.has(c.id)) c.units = units.getDouble(c.id).toFloat()
                if (shows.has(c.id)) c.shows = shows.getString(c.id).ifEmpty { null }
                placement?.let { (x, y, scale) ->
                    c.x = x
                    c.y = y
                    c.scale = scale
                }
            }
        }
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
}
