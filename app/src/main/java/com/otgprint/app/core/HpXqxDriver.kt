package com.otgprint.app.core

import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * HP LaserJet M1005 MFP and its close relatives. These printers have no page language of their
 * own: the phone has to send finished 600 dpi black-and-white pages, JBIG-compressed, wrapped in
 * HP's "XQX" stream.
 */
object HpXqxDriver : PrinterDriver {
    override val id = "hp-xqx"
    override val name = "HP LaserJet M1005 (XQX)"
    override val papers = listOf(Papers.A4, Papers.LETTER, Papers.LEGAL, Papers.A5)
    override val supportsColor = false
    override val hasTonerOptions = true

    // Sheets come out printed side down with the first sheet at the bottom, and the tray prints
    // on the side facing up, so the stack goes back as it is and feeds last sheet first.
    override val flipSteps = listOf(
        "Wait until the last sheet has come out.",
        "Lift the whole stack off the top of the printer. Keep the sheets in the same order.",
        "Put the stack in the paper tray with the printed side facing down and the top of the page going into the printer first.",
    )
    override val secondSideReversed = true

    private const val DPI = 600
    private const val BAND_ROWS = 256

    // Windows DEVMODE paper numbers, which is what the printer wants to be told.
    private val paperCodes = mapOf("letter" to 1, "legal" to 5, "a4" to 9, "a5" to 11)
    private val paperPixels = mapOf(
        "letter" to (5100 to 6600), "legal" to (5100 to 8400), "a4" to (4960 to 7016), "a5" to (3496 to 4960),
    )

    override fun match(device: DeviceInfo): Int {
        val model = device.model.uppercase()
        val hp = device.vendorId == 0x03F0 || device.maker.uppercase().startsWith("HEWLETT") ||
            device.maker.uppercase() == "HP"
        if (!hp) return 0
        // The MFP models keep their firmware; the plain P10xx ones need it uploaded first.
        return if (listOf("M1005", "M1120", "M1319").any { model.contains(it) }) 100 else 0
    }

    override fun rasterSpec(paper: Paper): RasterSpec {
        val (w, h) = paperPixels[paper.id] ?: paperPixels.getValue("a4")
        // About 4.2 mm on every side that the laser cannot reach.
        return RasterSpec(w, h, DPI, insetX = 100, insetY = 100)
    }

    override fun print(pages: PageProvider, options: PrintOptions, out: OutputStream, control: JobControl) {
        val spec = rasterSpec(options.paper)
        val paperCode = paperCodes[options.paper.id] ?: 9
        val stamp = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date())
        XqxStream.startDoc(out, stamp, options.density.coerceIn(1, 5), options.tonerSave)
        try {
            for (p in 0 until pages.pageCount) {
                control.checkCancelled()
                control.progress(p, pages.pageCount, 0f)
                val bits = rasterize(pages.open(p, spec), options.photo) { done ->
                    control.checkCancelled()
                    control.progress(p, pages.pageCount, done * 0.6f)
                }
                val jbig = Jbig1Encoder(bits.paddedWidth, bits.height).encode(bits.data, bits.stride)
                control.checkCancelled()
                control.progress(p, pages.pageCount, 0.8f)
                XqxStream.page(out, jbig, bits.realWidth, options.copies, paperCode, DPI, options.tonerSave)
                out.flush()
                control.progress(p, pages.pageCount, 1f)
            }
        } catch (e: PrintCancelledException) {
            // A page is only ever sent whole, so the job can be closed cleanly right here.
            XqxStream.endDoc(out)
            out.flush()
            throw e
        }
        XqxStream.endDoc(out)
        out.flush()
    }

    class Bits(val data: ByteArray, val stride: Int, val realWidth: Int, val paddedWidth: Int, val height: Int)

    /** Turns the colour page into 1 bit per pixel, with a halftone screen for the greys. */
    fun rasterize(page: PageRaster, photo: Boolean, onBand: (Float) -> Unit = {}): Bits {
        val w = page.width
        val h = page.height
        val padded = (w + 127) and 127.inv()
        val stride = padded / 8
        val data = ByteArray(stride * h)
        val rows = IntArray(w * BAND_ROWS)
        var y = 0
        while (y < h) {
            val n = minOf(BAND_ROWS, h - y)
            page.readRows(y, n, rows)
            for (r in 0 until n) Halftone.packRow(rows, r * w, w, y + r, photo, data, (y + r) * stride)
            y += n
            onBand(y.toFloat() / h)
        }
        return Bits(data, stride, w, padded, h)
    }
}

/** The XQX container: a PJL wrapper, then big-endian records of (type, item count) plus items. */
object XqxStream {
    private const val START_DOC = 1
    private const val END_DOC = 2
    private const val START_PAGE = 3
    private const val END_PAGE = 4
    private const val START_PLANE = 5
    private const val END_PLANE = 6
    private const val JBIG = 7

    private const val I_DUPLEX = 0x10000002
    private const val I_MEDIATYPE = 0x20000000
    private const val I_PAPER = 0x20000001
    private const val I_COPIES = 0x20000005
    private const val I_SOURCE = 0x20000006
    private const val I_RES_X = 0x20000008
    private const val I_RES_Y = 0x20000009
    private const val I_BPP = 0x2000000a
    private const val I_RASTER_X = 0x2000000d
    private const val I_RASTER_Y = 0x2000000e
    private const val I_VIDEO_X = 0x2000000f
    private const val I_VIDEO_Y = 0x20000010
    private const val I_ECONOMODE = 0x20000011
    private const val I_BIH = 0x40000002
    private const val I_END = 0x80000001.toInt()
    private const val I_SIZE = 0x80000000.toInt()

    private const val SOURCE_AUTO = 7
    private const val MEDIA_PLAIN = 1
    private const val CHUNK = 65536
    private const val UEL = "\u001b%-12345X"

    fun startDoc(out: OutputStream, dateTime: String, density: Int = 3, economode: Boolean = false) {
        val pjl = UEL + "@PJL JOB\n" +
            "@PJL SET JAMRECOVERY=OFF\n" +
            "@PJL SET DENSITY=$density\n" +
            "@PJL SET ECONOMODE=${if (economode) "ON" else "OFF"}\n" +
            "@PJL SET RET=MEDIUM\n" +
            "@PJL INFO STATUS\n" +
            "@PJL USTATUS DEVICE = ON\n" +
            "@PJL USTATUS JOB = ON\n" +
            "@PJL USTATUS PAGE = ON\n" +
            "@PJL USTATUS TIMED = 30\n" +
            "@PJL SET JOBATTR=\"JobAttr4=$dateTime\""
        out.write(pjl.toByteArray(Charsets.US_ASCII))
        out.write(0)
        out.write(UEL.toByteArray(Charsets.US_ASCII))
        out.write(",XQX".toByteArray(Charsets.US_ASCII))

        record(out, START_DOC, 7)
        item(out, I_SIZE, 84)
        item(out, 0x10000005, 1)
        item(out, 0x10000001, 0)
        item(out, I_DUPLEX, 0)
        item(out, 0x10000000, 0)
        item(out, 0x10000003, 1)
        item(out, I_END, 0xdeadbeef.toInt())
    }

    /** [jbig] is one page as produced by [Jbig1Encoder]: the 20-byte header, then the data. */
    fun page(
        out: OutputStream, jbig: ByteArray, realWidth: Int, copies: Int, paperCode: Int, dpi: Int,
        economode: Boolean = false,
    ) {
        require(jbig.size > 20)
        val w = be32(jbig, 4)
        val h = be32(jbig, 8)

        record(out, START_PAGE, 15)
        item(out, I_SIZE, 180)
        item(out, I_COPIES, copies)
        item(out, I_SOURCE, SOURCE_AUTO)
        item(out, I_MEDIATYPE, MEDIA_PLAIN)
        item(out, 0x20000007, 1)
        item(out, I_RES_X, dpi)
        item(out, I_RES_Y, dpi)
        item(out, I_RASTER_X, w)
        item(out, I_RASTER_Y, h)
        item(out, I_BPP, 1)
        item(out, I_VIDEO_X, realWidth)
        item(out, I_VIDEO_Y, h)
        item(out, I_ECONOMODE, if (economode) 1 else 0)
        item(out, I_PAPER, paperCode)
        item(out, I_END, 0xdeadbeef.toInt())

        // The printer wants the compressed page in pieces of exactly 64 KB (the last one shorter).
        var pos = 20
        var first = true
        while (pos < jbig.size) {
            val n = minOf(CHUNK, jbig.size - pos)
            record(out, START_PLANE, 4)
            item(out, I_SIZE, if (first) 64 else 48)
            item(out, 0x40000000, 0)
            if (first) {
                word(out, I_BIH); word(out, 20); out.write(jbig, 0, 20)
            } else {
                item(out, 0x40000003, 1)
            }
            item(out, I_END, 0xdeadbeef.toInt())
            record(out, JBIG, n)
            out.write(jbig, pos, n)
            record(out, END_PLANE, 0)
            pos += n
            first = false
        }
        record(out, END_PAGE, 0)
    }

    fun endDoc(out: OutputStream) {
        record(out, END_DOC, 0)
        out.write((UEL + "@PJL EOJ\n" + UEL).toByteArray(Charsets.US_ASCII))
    }

    private fun record(out: OutputStream, type: Int, items: Int) {
        word(out, type); word(out, items)
    }

    private fun item(out: OutputStream, type: Int, value: Int) {
        word(out, type); word(out, 4); word(out, value)
    }

    private fun word(out: OutputStream, v: Int) {
        out.write(v ushr 24); out.write(v ushr 16); out.write(v ushr 8); out.write(v)
    }

    private fun be32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
}

/** Greys for a printer that only has black: a 45-degree clustered-dot screen, as laser printers like. */
object Halftone {
    private val SCREEN = intArrayOf(
        24, 10, 12, 26, 35, 47, 49, 37,
        8, 0, 2, 14, 45, 59, 61, 51,
        22, 6, 4, 16, 43, 57, 63, 53,
        30, 20, 18, 28, 33, 41, 55, 39,
        34, 46, 48, 36, 25, 11, 13, 27,
        44, 58, 60, 50, 9, 1, 3, 15,
        42, 56, 62, 52, 23, 7, 5, 17,
        32, 40, 54, 38, 31, 21, 19, 29,
    )

    // Thresholds run 2..254, so pure white is never printed and pure black always is.
    private val THRESHOLD = IntArray(64) { 2 + SCREEN[it] * 4 }

    // Text mode pushes near-black to black and near-white to white, so letters stay solid,
    // while light grey shading (table headers and the like) still prints.
    private val TEXT_CURVE = IntArray(256) { ((it - 48) * 255 / 184).coerceIn(0, 255) }

    /** Packs [width] ARGB pixels from [src] at [srcOff] into bits at [dst]/[dstOff]; 1 = black. */
    fun packRow(src: IntArray, srcOff: Int, width: Int, y: Int, photo: Boolean, dst: ByteArray, dstOff: Int) {
        val rowBase = (y and 7) * 8
        var acc = 0
        var x = 0
        while (x < width) {
            val p = src[srcOff + x]
            var g = if (p == -1) 255 else
                (((p ushr 16) and 0xFF) * 77 + ((p ushr 8) and 0xFF) * 150 + (p and 0xFF) * 29) ushr 8
            if (!photo) g = TEXT_CURVE[g]
            acc = acc shl 1
            if (g < THRESHOLD[rowBase + (x and 7)]) acc = acc or 1
            x++
            if ((x and 7) == 0) {
                dst[dstOff + (x ushr 3) - 1] = acc.toByte()
                acc = 0
            }
        }
        if ((x and 7) != 0) dst[dstOff + (x ushr 3)] = (acc shl (8 - (x and 7))).toByte()
    }
}
