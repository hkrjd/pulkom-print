package com.otgprint.app.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import java.io.File
import java.io.IOException
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Reads pictures and applies a [PhotoEdit] to them. Call off the main thread. */
object PhotoEditor {
    const val FULL_PIXELS = 12_000_000L

    /** The picture the right way up (cameras store "turned" as a note, not in the pixels), at most [maxPixels] big. */
    fun load(file: File, maxPixels: Long): Bitmap {
        val path = file.path
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0) throw IOException("This picture could not be read.")
        var sample = 1
        while (bounds.outWidth.toLong() * bounds.outHeight / (sample.toLong() * sample) > maxPixels) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeFile(path, opts) ?: throw IOException("This picture could not be read.")
        val degrees = when (runCatching {
            ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 1
            ExifInterface.ORIENTATION_ROTATE_180 -> 2
            ExifInterface.ORIENTATION_ROTATE_270 -> 3
            else -> 0
        }
        return turned(bmp, degrees, recycle = true)
    }

    /** [bmp] after [quarters] quarter turns clockwise. */
    fun turned(bmp: Bitmap, quarters: Int, recycle: Boolean = false): Bitmap {
        val q = ((quarters % 4) + 4) % 4
        if (q == 0) return bmp
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(90f * q) }, true)
        if (recycle && out !== bmp) bmp.recycle()
        return out
    }

    /** Where a sheet of paper seems to lie in the photo, or the whole photo if none stands out. */
    fun detectPage(bmp: Bitmap): List<Float> {
        val scale = 160f / maxOf(bmp.width, bmp.height)
        val w = (bmp.width * scale).roundToInt().coerceAtLeast(8)
        val h = (bmp.height * scale).roundToInt().coerceAtLeast(8)
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== bmp) small.recycle()
        return PageDetector.detect(IntArray(px.size) { grey(px[it]) }, w, h) ?: PhotoEdit.FULL
    }

    /** Black and white-paper levels for the part of [bmp] inside [quad]. */
    fun levels(bmp: Bitmap, quad: List<Float>): Pair<Int, Int> {
        val xs = quad.filterIndexed { i, _ -> i % 2 == 0 }
        val ys = quad.filterIndexed { i, _ -> i % 2 == 1 }
        // Stay a little inside the corners so the table around the page is not counted.
        val l = ((xs.min() * 0.9f + xs.max() * 0.1f) * bmp.width).toInt().coerceIn(0, bmp.width - 1)
        val r = ((xs.min() * 0.1f + xs.max() * 0.9f) * bmp.width).toInt().coerceIn(l + 1, bmp.width)
        val t = ((ys.min() * 0.9f + ys.max() * 0.1f) * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        val b = ((ys.min() * 0.1f + ys.max() * 0.9f) * bmp.height).toInt().coerceIn(t + 1, bmp.height)
        val step = maxOf(1, maxOf(r - l, b - t) / 200)
        val hist = IntArray(256)
        var y = t
        while (y < b) {
            var x = l
            while (x < r) { hist[grey(bmp.getPixel(x, y))]++; x += step }
            y += step
        }
        return Tone.levels(hist)
    }

    private fun grey(c: Int) = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000

    /** Applies [edit] to [original] and saves the result to [out] as a JPEG. */
    fun render(original: File, edit: PhotoEdit, out: File) {
        val src = turned(load(original, FULL_PIXELS), edit.rotation, recycle = true)
        try {
            val p = FloatArray(8) { edit.quad[it] * if (it % 2 == 0) src.width else src.height }
            fun side(a: Int, b: Int) = hypot(p[2 * a] - p[2 * b], p[2 * a + 1] - p[2 * b + 1])
            val w = ((side(0, 1) + side(3, 2)) / 2f).roundToInt().coerceAtLeast(8)
            val h = ((side(0, 3) + side(1, 2)) / 2f).roundToInt().coerceAtLeast(8)
            val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(result)
            canvas.drawColor(Color.WHITE)
            val m = Matrix()
            m.setPolyToPoly(p, 0, floatArrayOf(0f, 0f, w.toFloat(), 0f, w.toFloat(), h.toFloat(), 0f, h.toFloat()), 0, 4)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            val levels = if (edit.document) levels(src, edit.quad) else null
            paint.colorFilter = ColorMatrixColorFilter(ColorMatrix(Tone.matrix(edit.brightness, levels)))
            canvas.drawBitmap(src, m, paint)
            out.outputStream().use { result.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            result.recycle()
        } finally {
            src.recycle()
        }
    }
}
