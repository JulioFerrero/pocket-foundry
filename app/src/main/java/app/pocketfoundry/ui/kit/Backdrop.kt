package app.pocketfoundry.ui.kit

import androidx.core.graphics.scale
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PorterDuff
import android.widget.ImageView
import app.pocketfoundry.core.saves.Saves
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.background
import java.io.File

class Backdrop(context: Context, dim: Int = DIM, private val soft: Boolean = false) {
    private val paths = Paths(context)
    private var showing: String? = null

    val view = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        setColorFilter(dim, PorterDuff.Mode.SRC_ATOP)
    }

    fun load() = background("backdrop", { Saves.newest(paths) }) { newest ->
        val save = newest.getOrNull()
        val key = save?.let(Saves::previewKey) ?: GRASS
        if (key == showing) return@background
        showing = key
        background("backdrop", { picture(save) }) { picture -> if (showing == key) view.setImageBitmap(picture.getOrNull()) }
    }

    private fun picture(save: File?): Bitmap? {
        val picture = save?.let { Saves.preview(it, SAMPLE_SIZE) } ?: grass()
        return if (soft && picture != null) soften(picture) else picture
    }

    private fun grass(): Bitmap? =
        BitmapFactory.decodeFile(File(paths.baseGraphics, GRASS).path, BitmapFactory.Options().apply { inSampleSize = SAMPLE_SIZE })

    private fun soften(picture: Bitmap): Bitmap {
        val w = SOFT_WIDTH
        val h = maxOf(1, picture.height * w / picture.width)
        val pixels = IntArray(w * h)
        val blurredRows = IntArray(w * h)
        picture.scale(w, h).getPixels(pixels, 0, w, 0, 0, w, h)
        repeat(BLUR_PASSES) {
            for (row in 0 until h) blurLine(pixels, blurredRows, row * w, 1, w)
            for (column in 0 until w) blurLine(blurredRows, pixels, column, w, h)
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun blurLine(src: IntArray, dst: IntArray, start: Int, step: Int, length: Int) {
        for (i in 0 until length) {
            var r = 0; var g = 0; var b = 0; var n = 0
            for (k in maxOf(0, i - BLUR_RADIUS)..minOf(length - 1, i + BLUR_RADIUS)) {
                val p = src[start + k * step]
                r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF; n++
            }
            dst[start + i * step] = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
        }
    }

    private companion object {
        const val DIM = 0x66000000
        // grass-1.png is a 4096-pixel-wide sheet, and the save's picture is 1920 × 1080.
        const val SAMPLE_SIZE = 2
        const val GRASS = "terrain/grass-1.png"
        const val SOFT_WIDTH = 160
        const val BLUR_RADIUS = 2
        const val BLUR_PASSES = 2
    }
}
