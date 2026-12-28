package com.otgprint.app.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.otgprint.app.core.PageProvider
import com.otgprint.app.core.PageRaster
import com.otgprint.app.core.RasterSpec
import java.io.Closeable
import java.io.File
import java.io.IOException

enum class Fit { FIT, FILL }

/** One file the user picked: a PDF with its pages, or a single picture. */
class Source internal constructor(
    val name: String,
    internal val file: File,
    private val fd: ParcelFileDescriptor?,
    internal val pdf: PdfRenderer?,
    /** For an edited picture: the picture as it was picked, and what was done to it. */
    val original: File = file,
    val edit: PhotoEdit? = null,
    /** Set for a ready-made sheet: it prints at exactly this width, never scaled to fit. */
    internal val realWidthMm: Double? = null,
) {
    /** A picture the user can crop, turn and brighten. */
    val editable: Boolean get() = pdf == null && realWidthMm == null

    val pageCount: Int = pdf?.pageCount ?: 1
    val isPdf: Boolean get() = pdf != null

    @Volatile
    internal var closed = false

    internal fun close() {
        if (closed) return
        closed = true
        runCatching { pdf?.close() }
        runCatching { fd?.close() }
        file.delete()
        original.delete()
    }
}

/**
 * The thing being printed: one or more PDFs and pictures, one after the other. Changing the
 * list of files gives a new object that shares the files with the old one.
 */
class PrintDocument private constructor(val sources: List<Source>) : Closeable {
    private val refs: List<Pair<Source, Int>> = sources.flatMap { s -> (0 until s.pageCount).map { s to it } }
    val pageCount: Int = refs.size
    val title: String = if (sources.size == 1) sources[0].name else "${sources.size} files"

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** The same files with [more] added at the end. */
    fun plus(more: List<Source>) = PrintDocument(sources + more)

    /** The same files with the one at [from] moved to [to]. */
    fun moved(from: Int, to: Int): PrintDocument {
        val list = sources.toMutableList()
        list.add(to, list.removeAt(from))
        return PrintDocument(list)
    }

    /** The same files with the picture [old] swapped for its newly edited version [new]. */
    fun replaced(old: Source, new: Source): PrintDocument {
        synchronized(lock) {
            if (imageSource === old) {
                image?.recycle()
                image = null
                imageSource = null
            }
            // The untouched picture lives on in the new version; only the old result goes.
            old.closed = true
            if (old.file != old.original) old.file.delete()
        }
        return PrintDocument(sources.map { if (it === old) new else it })
    }

    /** The same files without [source], which is let go. Null when nothing is left. */
    fun without(source: Source): PrintDocument? {
        synchronized(lock) { release(source) }
        val rest = sources - source
        return if (rest.isEmpty()) null else PrintDocument(rest)
    }

    /** One raster per side of a sheet, [perSheet] pages to a side. */
    fun provider(sides: List<Side>, perSheet: Int, fit: Fit): PageProvider = object : PageProvider {
        override val pageCount = sides.size
        override fun open(index: Int, spec: RasterSpec): PageRaster = Raster(sides[index], perSheet, spec, fit)
    }

    /** A small picture of how [side] will sit on the sheet. */
    fun preview(side: Side, perSheet: Int, spec: RasterSpec, fit: Fit, targetWidth: Int): Bitmap {
        val k = targetWidth.toFloat() / spec.width
        val small = RasterSpec(
            targetWidth, (spec.height * k).toInt().coerceAtLeast(1), (spec.dpi * k).toInt().coerceAtLeast(1),
            (spec.insetX * k).toInt(), (spec.insetY * k).toInt(),
        )
        val bmp = Bitmap.createBitmap(small.width, small.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        synchronized(lock) { draw(side, perSheet, small, fit, bmp, 0) }
        return bmp
    }

    private inner class Raster(val side: Side, val perSheet: Int, val spec: RasterSpec, val fit: Fit) : PageRaster {
        override val width = spec.width
        override val height = spec.height
        private var band: Bitmap? = null

        override fun readRows(y: Int, count: Int, dst: IntArray) {
            synchronized(lock) {
                var b = band
                if (b == null || b.height != count) {
                    b?.recycle()
                    b = Bitmap.createBitmap(width, count, Bitmap.Config.ARGB_8888)
                    band = b
                }
                b.eraseColor(Color.WHITE)
                draw(side, perSheet, spec, fit, b, y)
                b.getPixels(dst, 0, width, 0, 0, width, count)
                if (y + count >= height) {
                    b.recycle()
                    band = null
                }
            }
        }
    }

    /** Draws the rows of the laid-out side that start at [top] into [target]. */
    private fun draw(side: Side, perSheet: Int, spec: RasterSpec, fit: Fit, target: Bitmap, top: Int) {
        val cells = cells(spec, perSheet)
        side.pages.forEachIndexed { i, page ->
            if (i < cells.size) drawPage(page, cells[i], side.turned, spec, fit, target, top, alone = perSheet <= 1)
        }
    }

    private fun drawPage(
        page: Int, cell: RectF, turned: Boolean, spec: RasterSpec, fit: Fit, target: Bitmap, top: Int, alone: Boolean,
    ) {
        val (source, pageInSource) = refs[page]
        if (source.closed) throw IOException("The document was closed")
        val w = spec.width.toFloat()
        val h = spec.height.toFloat()
        // A ready-made sheet keeps its real size: it is centred on the paper and nothing is fitted.
        val realWidth = source.realWidthMm?.takeIf { alone }
        val area = when {
            realWidth != null -> RectF(0f, 0f, w, h)
            turned -> RectF(w - cell.right, h - cell.bottom, w - cell.left, h - cell.top)
            else -> cell
        }
        val clip = Rect(
            Math.round(area.left), Math.round(area.top) - top, Math.round(area.right), Math.round(area.bottom) - top,
        )
        if (!clip.intersect(0, 0, target.width, target.height)) return

        fun place(sw: Float, sh: Float): Matrix {
            val m = if (realWidth != null) {
                val scale = (realWidth / 25.4 * spec.dpi / sw).toFloat()
                Matrix().apply { postScale(scale, scale); postTranslate((w - sw * scale) / 2f, (h - sh * scale) / 2f) }
            } else layout(sw, sh, cell, fit)
            if (turned) m.postRotate(180f, w / 2f, h / 2f)
            m.postTranslate(0f, -top.toFloat())
            return m
        }

        val pdf = source.pdf
        if (pdf != null) {
            val p = pdf.openPage(pageInSource)
            try {
                p.render(target, clip, place(p.width.toFloat(), p.height.toFloat()), PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
            } finally {
                p.close()
            }
        } else {
            val src = loadImage(source)
            val canvas = Canvas(target)
            canvas.clipRect(clip)
            canvas.drawBitmap(src, place(src.width.toFloat(), src.height.toFloat()), paint)
        }
    }

    /** Closes every file. Only for a document that is being thrown away whole. */
    override fun close() {
        synchronized(lock) { sources.forEach(::release) }
    }

    companion object {
        // PdfRenderer allows one open page at a time, and the preview and the print job share it.
        private val lock = Any()
        private var imageSource: Source? = null
        private var image: Bitmap? = null

        private fun release(source: Source) {
            if (imageSource === source) {
                image?.recycle()
                image = null
                imageSource = null
            }
            source.close()
        }

        /**
         * The boxes the pages of one side go into. Two pages share the sheet along its long edge,
         * so upright pages lie sideways and read like an open book; four make a 2 x 2 grid.
         */
        internal fun cells(spec: RasterSpec, perSheet: Int): List<RectF> {
            val box = RectF(
                spec.insetX.toFloat(), spec.insetY.toFloat(),
                (spec.width - spec.insetX).toFloat(), (spec.height - spec.insetY).toFloat(),
            )
            val gap = spec.dpi / 12f // about 2 mm between neighbours
            val midX = box.centerX()
            val midY = box.centerY()
            return when (perSheet) {
                2 -> if (box.height() >= box.width()) listOf(
                    RectF(box.left, box.top, box.right, midY - gap / 2), RectF(box.left, midY + gap / 2, box.right, box.bottom),
                ) else listOf(
                    RectF(box.left, box.top, midX - gap / 2, box.bottom), RectF(midX + gap / 2, box.top, box.right, box.bottom),
                )
                4 -> listOf(
                    RectF(box.left, box.top, midX - gap / 2, midY - gap / 2), RectF(midX + gap / 2, box.top, box.right, midY - gap / 2),
                    RectF(box.left, midY + gap / 2, midX - gap / 2, box.bottom), RectF(midX + gap / 2, midY + gap / 2, box.right, box.bottom),
                )
                else -> listOf(box)
            }
        }

        /** Centres the page in [box], turning it sideways when that uses the space better. */
        private fun layout(sw: Float, sh: Float, box: RectF, fit: Fit): Matrix {
            val boxW = box.width()
            val boxH = box.height()
            val rotate = sw != sh && (sw > sh) != (boxW > boxH)
            val w = if (rotate) sh else sw
            val h = if (rotate) sw else sh
            val scale = if (fit == Fit.FILL) maxOf(boxW / w, boxH / h) else minOf(boxW / w, boxH / h)
            val m = Matrix()
            if (rotate) {
                m.postRotate(90f)
                m.postTranslate(sh, 0f)
            }
            m.postScale(scale, scale)
            m.postTranslate(box.left + (boxW - w * scale) / 2f, box.top + (boxH - h * scale) / 2f)
            return m
        }

        private fun loadImage(source: Source): Bitmap {
            image?.let { if (imageSource === source) return it }
            image?.recycle()
            image = null
            imageSource = null
            val bmp = PhotoEditor.load(source.file, PhotoEditor.FULL_PIXELS)
            image = bmp
            imageSource = source
            return bmp
        }

        /** A document made of files that are already in the app's cache. */
        fun of(sources: List<Source>) = PrintDocument(sources)

        /** A picture that is already in the app's cache. */
        fun picture(name: String, file: File, original: File = file, edit: PhotoEdit? = null, realWidthMm: Double? = null) =
            Source(name, file, null, null, original, edit, realWidthMm)

        /** Opens what was picked or shared as a new document. Call off the main thread. */
        @Throws(IOException::class)
        fun open(context: Context, uris: List<Uri>, mimeHint: String?) = PrintDocument(openSources(context, uris, mimeHint))

        /**
         * Copies each file into the app's own cache (other apps only lend their files for a short
         * while) and opens it. If one of them cannot be opened, none are kept.
         */
        @Throws(IOException::class)
        fun openSources(context: Context, uris: List<Uri>, mimeHint: String?): List<Source> {
            if (uris.isEmpty()) throw IOException("Nothing to print.")
            val dir = File(context.cacheDir, "print").apply { mkdirs() }
            val stamp = System.nanoTime()
            val opened = ArrayList<Source>()
            try {
                uris.forEachIndexed { i, uri -> opened.add(openOne(context, uri, mimeHint, File(dir, "doc_${stamp}_$i"))) }
            } catch (e: Throwable) {
                opened.forEach { it.close() }
                throw e
            }
            return opened
        }

        private fun openOne(context: Context, uri: Uri, mimeHint: String?, file: File): Source {
            val resolver = context.contentResolver
            val name = displayName(context, uri)
            val mime = resolver.getType(uri) ?: mimeHint.orEmpty()
            val isPdf = mime == "application/pdf" || name.endsWith(".pdf", ignoreCase = true)
            val input = resolver.openInputStream(uri) ?: throw IOException("$name could not be opened.")
            input.use { src -> file.outputStream().use { src.copyTo(it) } }
            if (!isPdf) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                if (bounds.outWidth <= 0) {
                    file.delete()
                    throw IOException("$name is not a PDF or a picture this app can print.")
                }
                return Source(name, file, null, null)
            }
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try {
                PdfRenderer(fd)
            } catch (e: SecurityException) {
                fd.close(); file.delete()
                throw IOException("$name is password-protected. Remove the password first.")
            } catch (e: Exception) {
                fd.close(); file.delete()
                throw IOException("$name could not be opened (it may be damaged).")
            }
            if (renderer.pageCount == 0) {
                renderer.close(); fd.close(); file.delete()
                throw IOException("$name has no pages.")
            }
            return Source(name, file, fd, renderer)
        }

        /** Removes leftovers from earlier runs. */
        fun clearCache(context: Context) {
            File(context.cacheDir, "print").listFiles()?.forEach { it.delete() }
        }

        private fun displayName(context: Context, uri: Uri): String {
            val fromProvider = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
            return fromProvider ?: uri.lastPathSegment ?: "Document"
        }
    }
}

/** Reads "1-3, 5" style page lists. Returns zero-based page numbers, or null if the text is wrong. */
fun parsePages(text: String, pageCount: Int): List<Int>? {
    val t = text.trim()
    if (t.isEmpty()) return (0 until pageCount).toList()
    val result = ArrayList<Int>()
    for (part in t.split(',')) {
        val p = part.trim()
        if (p.isEmpty()) continue
        val range = p.split('-').map { it.trim() }
        val from = range[0].toIntOrNull() ?: return null
        val to = (if (range.size == 2) range[1].toIntOrNull() else if (range.size == 1) from else null) ?: return null
        if (from < 1 || to < from || to > pageCount) return null
        for (i in from..to) result.add(i - 1)
    }
    return result.ifEmpty { null }
}
