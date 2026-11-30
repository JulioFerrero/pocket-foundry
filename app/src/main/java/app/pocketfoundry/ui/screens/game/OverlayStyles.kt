package app.pocketfoundry.ui.screens.game

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.pocketfoundry.core.game.FrameRate
import app.pocketfoundry.core.stats.Stat
import app.pocketfoundry.core.stats.StatsSampler.Row
import app.pocketfoundry.core.system.Settings
import app.pocketfoundry.ui.kit.Factorio
import app.pocketfoundry.ui.kit.Tone
import kotlin.math.ceil

internal class OverlayPaints(context: Context) {
    var unit = 1f
        private set
    val number = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Factorio.font(context, 700) }
    val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Factorio.MUTED
        typeface = Factorio.font(context, 600)
    }
    val detail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Factorio.FAINT
        typeface = Factorio.font(context, 600)
        textAlign = Paint.Align.LEFT
    }
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    val speed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Factorio.MUTED
        typeface = Factorio.font(context, 600)
        textAlign = Paint.Align.CENTER
    }
    val guide = Paint().apply { color = GUIDE }
    val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PANEL }
    val path = Path()
    val box = RectF()

    fun sizeTo(unit: Float) {
        this.unit = unit
        line.strokeWidth = 1.5f * unit
        guide.strokeWidth = unit
        speed.textSize = SPEED_SP * unit
    }

    fun speedsWidth(row: Row): Float {
        if (row.stat != Stat.CLOCK) return 0f
        val clusters = (row.groups?.maxOrNull() ?: return 0f) + 1
        return clusters * (speed.measureText("0.0/0.0") + 6 * unit)
    }

    fun tint(worrying: Boolean) {
        number.color = if (worrying) Tone.ORANGE.light else Factorio.TEXT
        line.color = if (worrying) Tone.ORANGE.face else Tone.GREEN.light
        bar.color = line.color
    }

    fun shadow(on: Boolean) {
        for (paint in listOf(number, label, detail)) {
            if (on) paint.setShadowLayer(2.5f * unit, 0f, unit, SHADOW) else paint.clearShadowLayer()
        }
    }

    fun numberWidth(stat: Stat, @Suppress("UNUSED_PARAMETER") text: String) =
        WIDEST.getValue(stat).maxOf { number.measureText(it) }

    fun detailWidth(row: Row) = if (row.stat == Stat.RAM) DETAILS.maxOf { detail.measureText(it) } else 0f

    fun barsWidth(row: Row, each: Float): Float {
        val count = row.bars?.size ?: row.groups?.size ?: return 0f
        return count * each + (count - 1) * unit + clusters(row) * CLUSTER_GAP_DP * unit
    }

    fun clusters(row: Row): Int {
        val groups = row.groups ?: return 0
        return (1 until groups.size).count { groups[it] != groups[it - 1] }
    }

    companion object {
        const val PANEL = 0xB0000000.toInt()
        const val GUIDE = 0x40FFFFFF
        const val SHADOW = 0xE0000000.toInt()
        const val CLUSTER_GAP_DP = 3f
        const val SPEED_SP = 8f
        const val SPEEDS_DP = 10f
        private val WIDEST = mapOf(Stat.FPS to listOf("000"), Stat.FRAME to listOf("000"), Stat.CPU to listOf("100%"),
                                   Stat.CORES to listOf("100%"), Stat.CLOCK to listOf("0.0"),
                                   Stat.RAM to listOf("0.0G", "000M"), Stat.GPU to listOf("100%"), Stat.TEMP to listOf("00"))
        private val DETAILS = listOf("0.0G free", "000M free")
    }
}

internal fun Row.text() = value?.let(stat::number) ?: "—"

internal fun OverlayPaints.drawGraph(canvas: Canvas, row: Row, left: Float, top: Float, right: Float, bottom: Float) {
    canvas.drawLine(left, bottom, right, bottom, guide)
    val bars = row.bars
    val groups = row.groups
    if (row.stat == Stat.CLOCK && groups != null) return drawClusters(canvas, row, groups, left, top, right, bottom)
    if (bars != null) {
        val each = (right - left - barsWidth(row, 0f)) / bars.size
        var x = left
        bars.forEachIndexed { i, value ->
            if (i > 0) x += unit + if (row.groups?.let { it[i] != it[i - 1] } == true) OverlayPaints.CLUSTER_GAP_DP * unit else 0f
            box.set(x, bottom - maxOf((bottom - top) * value.coerceIn(0f, 1f), unit), x + each, bottom)
            canvas.drawRect(box, bar)
            x += each
        }
        return
    }
    val history = row.history
    if (history.size < 2) return
    val step = (right - left) / (FrameRate.SAMPLES - 1)
    val start = right - step * (history.size - 1)
    path.rewind()
    history.forEachIndexed { i, value ->
        val x = start + i * step
        val y = bottom - (bottom - top) * (value / row.top).coerceIn(0f, 1f)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    canvas.drawPath(path, line)
}

private fun OverlayPaints.drawClusters(canvas: Canvas, row: Row, groups: IntArray, left: Float, top: Float, right: Float,
                                       bottom: Float, speedsBaseline: Float? = null) {
    val clusters = groups.maxOrNull()?.plus(1) ?: return
    val block = (right - left) / clusters
    for (cluster in 0 until clusters) {
        val members = groups.indices.filter { groups[it] == cluster }
        val blockLeft = left + cluster * block + OverlayPaints.CLUSTER_GAP_DP * unit / 2
        val blockRight = left + (cluster + 1) * block - OverlayPaints.CLUSTER_GAP_DP * unit / 2
        val each = (blockRight - blockLeft - (members.size - 1) * unit) / members.size
        members.forEachIndexed { i, core ->
            val x = blockLeft + i * (each + unit)
            val value = row.bars?.getOrNull(core) ?: 0f
            box.set(x, bottom - maxOf((bottom - top) * value.coerceIn(0f, 1f), unit), x + each, bottom)
            canvas.drawRect(box, bar)
        }
        val speeds = row.clusters?.getOrNull(cluster)
        if (speedsBaseline != null && speeds != null) {
            canvas.drawText("${ghz(speeds.ghz)}/${ghz(speeds.maxGhz)}", (blockLeft + blockRight) / 2, speedsBaseline, speed)
        }
    }
}

internal fun OverlayPaints.drawClock(canvas: Canvas, row: Row, left: Float, top: Float, right: Float, bottom: Float) {
    val groups = row.groups ?: return
    canvas.drawLine(left, bottom, right, bottom, guide)
    drawClusters(canvas, row, groups, left, top, right, bottom, bottom + OverlayPaints.SPEEDS_DP * unit - 2 * unit)
}

private fun ghz(value: Float) = String.format(java.util.Locale.ROOT, "%.1f", value)

private fun OverlayPaints.drawInline(canvas: Canvas, row: Row, x: Float, baseline: Float, height: Float): Float {
    val u = unit
    tint(row.worrying)
    val numbers = numberWidth(row.stat, row.text())
    canvas.drawText(row.text(), x + numbers, baseline, number)
    canvas.drawText(row.stat.label, x + numbers + 3 * u, baseline, label)
    val after = x + numbers + 3 * u + label.measureText(row.stat.label)
    row.detail?.let { canvas.drawText(it, after + 4 * u, baseline, detail) }
    if (row.stat == Stat.CORES || row.stat == Stat.CLOCK) {
        val left = after + 4 * u
        drawGraph(canvas, row, left, baseline - height, left + barsWidth(row, INLINE_BAR_DP * u), baseline)
    }
    return inlineWidth(row)
}

private fun OverlayPaints.inlineWidth(row: Row): Float {
    val u = unit
    var width = numberWidth(row.stat, row.text()) + 3 * u + label.measureText(row.stat.label)
    detailWidth(row).takeIf { it > 0f }?.let { width += 4 * u + it }
    if (row.stat == Stat.CORES || row.stat == Stat.CLOCK) width += 4 * u + barsWidth(row, INLINE_BAR_DP * u)
    return width
}

private const val INLINE_BAR_DP = 3.5f

internal enum class OverlayStyle {
    PANEL {
        override fun width(rows: List<Row>, p: OverlayPaints): Int {
            if (rows.size <= 1 && rows.none { it.stat == Stat.CLOCK }) return (WIDTH_DP * p.unit).toInt()
            sizeText(p)
            val (_, graphLeft) = columns(rows, p)
            val graph = maxOf(GRAPH_DP * p.unit, rows.maxOf { p.speedsWidth(it) })
            return ceil(maxOf(WIDTH_DP * p.unit, graphLeft + graph + 6 * p.unit)).toInt()
        }

        override fun height(rows: List<Row>, p: OverlayPaints) =
            if (rows.size <= 1 && rows.none { it.stat == Stat.CLOCK }) (HEIGHT_DP * p.unit).toInt()
            else ceil((PAD_DP * 2 + rows.sumOf { rowHeight(it).toDouble() }) * p.unit).toInt()

        private fun rowHeight(row: Row) = ROW_DP + if (row.stat == Stat.CLOCK) OverlayPaints.SPEEDS_DP else 0f

        override fun draw(canvas: Canvas, rows: List<Row>, w: Float, h: Float, p: OverlayPaints) {
            val u = p.unit
            p.box.set(0f, 0f, w, h)
            canvas.drawRoundRect(p.box, 4 * u, 4 * u, p.panel)
            if (rows.size == 1 && rows[0].stat != Stat.CLOCK) return drawOne(canvas, rows[0], w, h, p)
            sizeText(p)
            val (numberRight, graphLeft) = columns(rows, p)
            val labelLeft = numberRight + 4 * u
            val detailLeft = labelLeft + rows.maxOf { p.label.measureText(it.stat.label) } + 5 * u
            var top = PAD_DP * u
            for (row in rows) {
                p.tint(row.worrying)
                val baseline = top + ROW_DP * u * 0.70f
                canvas.drawText(row.text(), numberRight, baseline, p.number)
                canvas.drawText(row.stat.label, labelLeft, baseline, p.label)
                row.detail?.let { canvas.drawText(it, detailLeft, baseline, p.detail) }
                if (row.stat == Stat.CLOCK) p.drawClock(canvas, row, graphLeft, top + 4 * u, w - 6 * u, top + ROW_DP * u - 4 * u)
                else p.drawGraph(canvas, row, graphLeft, top + 4 * u, w - 6 * u, top + ROW_DP * u - 4 * u)
                top += rowHeight(row) * u
            }
        }

        private fun sizeText(p: OverlayPaints) {
            p.number.textSize = 15 * p.unit
            p.label.textSize = 10 * p.unit
            p.detail.textSize = 10 * p.unit
            p.label.textAlign = Paint.Align.LEFT
            p.number.textAlign = Paint.Align.RIGHT
        }

        private fun columns(rows: List<Row>, p: OverlayPaints): Pair<Float, Float> {
            val u = p.unit
            val numberRight = 6 * u + rows.maxOf { p.numberWidth(it.stat, it.text()) }
            val labels = rows.maxOf { p.label.measureText(it.stat.label) }
            val details = rows.maxOf { row -> p.detailWidth(row).let { if (it > 0f) it + 5 * u else 0f } }
            return numberRight to numberRight + 4 * u + labels + details + 6 * u
        }

        private fun drawOne(canvas: Canvas, row: Row, w: Float, h: Float, p: OverlayPaints) {
            val u = p.unit
            val pad = 6 * u
            p.number.textSize = 17 * u
            p.label.textSize = 10 * u
            p.detail.textSize = 9 * u
            p.number.textAlign = Paint.Align.RIGHT
            p.label.textAlign = Paint.Align.RIGHT
            p.tint(row.worrying)
            val text = row.text()
            val right = pad + maxOf(p.numberWidth(row.stat, text), p.label.measureText(row.stat.label))
            canvas.drawText(text, right, h / 2 + p.number.textSize * 0.2f, p.number)
            canvas.drawText(row.stat.label, right, h - pad * 0.6f, p.label)
            val detail = row.detail
            if (detail != null) {
                p.detail.textAlign = Paint.Align.RIGHT
                canvas.drawText(detail, w - pad, pad + p.detail.textSize * 0.8f, p.detail)
                p.detail.textAlign = Paint.Align.LEFT
            }
            p.drawGraph(canvas, row, right + pad, if (detail != null) pad + p.detail.textSize + 2 * u else pad, w - pad, h - pad)
        }
    },

    STRIP {
        override fun width(rows: List<Row>, p: OverlayPaints): Int {
            sizeText(p)
            return ceil(rows.sumOf { p.inlineWidth(it).toDouble() } + (rows.size - 1).coerceAtLeast(0) * GAP_DP * p.unit +
                        2 * SIDE_DP * p.unit).toInt()
        }

        override fun height(rows: List<Row>, p: OverlayPaints) = (STRIP_DP * p.unit).toInt()

        override fun draw(canvas: Canvas, rows: List<Row>, w: Float, h: Float, p: OverlayPaints) {
            val u = p.unit
            p.box.set(0f, 0f, w, h)
            canvas.drawRoundRect(p.box, h / 2, h / 2, p.panel)
            sizeText(p)
            val baseline = h / 2 + p.number.textSize * 0.36f
            var x = SIDE_DP * u
            rows.forEachIndexed { i, row ->
                if (i > 0) {
                    val divider = x - GAP_DP * u / 2
                    canvas.drawLine(divider, h * 0.28f, divider, h * 0.72f, p.guide)
                }
                x += p.drawInline(canvas, row, x, baseline, p.number.textSize * 0.75f) + GAP_DP * u
            }
        }

        private fun sizeText(p: OverlayPaints) {
            p.number.textSize = 13 * p.unit
            p.label.textSize = 10 * p.unit
            p.detail.textSize = 10 * p.unit
            p.number.textAlign = Paint.Align.RIGHT
            p.label.textAlign = Paint.Align.LEFT
        }
    },

    MINIMAL {
        override fun width(rows: List<Row>, p: OverlayPaints): Int {
            sizeText(p)
            val columns = columns(rows, p)
            return ceil(columns.sum() + (columns.size - 1) * GAP_DP * p.unit + 6 * p.unit).toInt()
        }

        override fun height(rows: List<Row>, p: OverlayPaints) =
            ceil(((rows.size + 1) / 2) * LINE_DP * p.unit + 4 * p.unit).toInt()

        override fun draw(canvas: Canvas, rows: List<Row>, w: Float, h: Float, p: OverlayPaints) {
            val u = p.unit
            sizeText(p)
            p.shadow(true)
            val columns = columns(rows, p)
            rows.forEachIndexed { i, row ->
                val x = 3 * u + (if (i % 2 == 1) columns[0] + GAP_DP * u else 0f)
                val baseline = (i / 2) * LINE_DP * u + LINE_DP * u * 0.78f
                p.drawInline(canvas, row, x, baseline, p.number.textSize * 0.75f)
            }
            p.shadow(false)
        }

        private fun sizeText(p: OverlayPaints) {
            p.number.textSize = 14 * p.unit
            p.label.textSize = 10 * p.unit
            p.detail.textSize = 10 * p.unit
            p.number.textAlign = Paint.Align.RIGHT
            p.label.textAlign = Paint.Align.LEFT
        }

        private fun columns(rows: List<Row>, p: OverlayPaints): List<Float> =
            (0 until minOf(2, rows.size)).map { column ->
                rows.filterIndexed { i, _ -> i % 2 == column }.maxOf { p.inlineWidth(it) }
            }
    },

    GRAPHS {
        override fun width(rows: List<Row>, p: OverlayPaints) =
            ceil((CARD_W_DP * minOf(2, rows.size) + if (rows.size > 1) GAP_DP / 2 else 0f) * p.unit).toInt()

        override fun height(rows: List<Row>, p: OverlayPaints): Int {
            val lines = (rows.size + 1) / 2
            return ceil((CARD_H_DP * lines + (lines - 1).coerceAtLeast(0) * GAP_DP / 2) * p.unit).toInt()
        }

        override fun draw(canvas: Canvas, rows: List<Row>, w: Float, h: Float, p: OverlayPaints) {
            val u = p.unit
            p.number.textSize = 14 * u
            p.label.textSize = 10 * u
            p.detail.textSize = 9 * u
            p.number.textAlign = Paint.Align.RIGHT
            p.label.textAlign = Paint.Align.LEFT
            rows.forEachIndexed { i, row ->
                val left = (i % 2) * (CARD_W_DP + GAP_DP / 2) * u
                val top = (i / 2) * (CARD_H_DP + GAP_DP / 2) * u
                val right = left + CARD_W_DP * u
                val bottom = top + CARD_H_DP * u
                p.box.set(left, top, right, bottom)
                canvas.drawRoundRect(p.box, 5 * u, 5 * u, p.panel)
                p.tint(row.worrying)
                canvas.drawText(row.stat.label, left + 6 * u, top + 14 * u, p.label)
                canvas.drawText(row.text(), right - 6 * u, top + 16 * u, p.number)
                row.detail?.let { canvas.drawText(it, left + 6 * u, top + 26 * u, p.detail) }
                val graphTop = top + (if (row.detail != null) 29 else 21) * u
                if (row.stat == Stat.CLOCK) p.drawClock(canvas, row, left + 6 * u, graphTop, right - 6 * u,
                                                        bottom - (4 + OverlayPaints.SPEEDS_DP) * u)
                else p.drawGraph(canvas, row, left + 6 * u, graphTop, right - 6 * u, bottom - 6 * u)
            }
        }
    };

    abstract fun width(rows: List<Row>, p: OverlayPaints): Int
    abstract fun height(rows: List<Row>, p: OverlayPaints): Int

    abstract fun draw(canvas: Canvas, rows: List<Row>, w: Float, h: Float, p: OverlayPaints)

    companion object {
        fun of(id: String) = when (id) {
            Settings.STRIP -> STRIP
            Settings.MINIMAL -> MINIMAL
            Settings.GRAPHS -> GRAPHS
            else -> PANEL
        }

        const val WIDTH_DP = 132f
        const val HEIGHT_DP = 36f
        private const val PAD_DP = 4f
        private const val ROW_DP = 24f
        private const val GRAPH_DP = 48f
        private const val STRIP_DP = 24f
        private const val SIDE_DP = 10f
        private const val GAP_DP = 12f
        private const val LINE_DP = 19f
        private const val CARD_W_DP = 94f
        private const val CARD_H_DP = 48f
    }
}
