package com.otgprint.app.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.otgprint.app.core.Paper
import java.io.File
import kotlin.math.roundToInt

/** A photo size people print several of on one sheet. */
class PhotoSize(val label: String, val widthMm: Double, val heightMm: Double)

/** Whole sheets made up of pictures at their real size: passport photos, both sides of an ID card. */
object SheetLayouts {
    val photoSizes = listOf(
        PhotoSize("35 × 45 mm", 35.0, 45.0),
        PhotoSize("2 × 2 inch", 50.8, 50.8),
        PhotoSize("25 × 35 mm", 25.0, 35.0),
    )

    const val CARD_WIDTH_MM = 85.6
    const val CARD_HEIGHT_MM = 54.0

    private const val DPI = 300
    private const val MARGIN_MM = 8.0
    private const val GAP_MM = 3.0

    private fun px(mm: Double) = (mm * DPI / 25.4).roundToInt()

    private fun columns(size: PhotoSize, paper: Paper) =
        ((paper.widthMm - 2 * MARGIN_MM + GAP_MM) / (size.widthMm + GAP_MM)).toInt()

    private fun rows(size: PhotoSize, paper: Paper) =
        ((paper.heightMm - 2 * MARGIN_MM + GAP_MM) / (size.heightMm + GAP_MM)).toInt()

    /** How many photos of [size] fit on one sheet of [paper]. */
    fun capacity(size: PhotoSize, paper: Paper): Int = columns(size, paper) * rows(size, paper)

    private fun sheet(paper: Paper) =
        Bitmap.createBitmap(px(paper.widthMm), px(paper.heightMm), Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE) }

    private val picture = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val cutLine = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1f; color = Color.rgb(150, 150, 150) }

    private fun save(sheet: Bitmap, out: File) {
        out.outputStream().use { sheet.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        sheet.recycle()
    }

    /** [count] copies of [photo] at [size], from the top left, with thin lines to cut along. */
    fun photos(photo: File, size: PhotoSize, count: Int, paper: Paper, out: File) {
        val src = PhotoEditor.load(photo, 4_000_000)
        val sheet = sheet(paper)
        val canvas = Canvas(sheet)
        val cols = columns(size, paper).coerceAtLeast(1)
        val n = count.coerceIn(1, capacity(size, paper).coerceAtLeast(1))
        val w = px(size.widthMm)
        val h = px(size.heightMm)
        val used = minOf(n, cols)
        // Each row is centred across the sheet.
        val left = (sheet.width - (used * w + (used - 1) * px(GAP_MM))) / 2
        for (i in 0 until n) {
            val x = left + (i % cols) * (w + px(GAP_MM))
            val y = px(MARGIN_MM) + (i / cols) * (h + px(GAP_MM))
            val box = RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
            canvas.drawBitmap(src, null, box, picture)
            canvas.drawRect(box, cutLine)
        }
        src.recycle()
        save(sheet, out)
    }

    /** The front of a card and, below it, its back, both at real card size. */
    fun idCard(front: File, back: File?, paper: Paper, out: File) {
        val sheet = sheet(paper)
        val canvas = Canvas(sheet)
        val w = px(CARD_WIDTH_MM)
        val h = px(CARD_HEIGHT_MM)
        val x = (sheet.width - w) / 2
        var y = px(MARGIN_MM + 12.0)
        for (file in listOfNotNull(front, back)) {
            val src = PhotoEditor.load(file, 4_000_000)
            // A card photographed upright is laid on its side so it fills the card shape.
            val flat = if (src.height > src.width) PhotoEditor.turned(src, 1, recycle = true) else src
            val box = RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
            canvas.drawBitmap(flat, null, box, picture)
            canvas.drawRect(box, cutLine)
            flat.recycle()
            y += h + px(12.0)
        }
        save(sheet, out)
    }
}
