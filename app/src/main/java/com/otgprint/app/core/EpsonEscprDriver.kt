package com.otgprint.app.core

import java.io.OutputStream
import java.util.Calendar

/**
 * Epson inkjets that speak ESC/P-R (the EcoTank L-series and most other home Epsons).
 * The phone sends plain RGB rows at 360 dpi and the printer does the ink mixing itself.
 */
object EpsonEscprDriver : PrinterDriver {
    override val id = "epson-escpr"
    override val name = "Epson inkjet (ESC/P-R)"
    override val papers = listOf(Papers.A4, Papers.LETTER, Papers.LEGAL, Papers.PHOTO_4X6)
    override val supportsColor = true

    // Sheets come out printed side up with the first sheet at the bottom. Turned over as one
    // stack, the first sheet is in front again and feeds first.
    override val flipSteps = listOf(
        "Wait until the last sheet has come out.",
        "Pick up the whole stack and turn it over, so the printed side faces away from you. Keep the sheets in the same order.",
        "Put the stack in the paper feeder at the back with the blank side facing you and the top of the page pointing down.",
    )
    override val secondSideReversed = false

    override val careActions = listOf(
        CareAction(
            "nozzle-check", "Nozzle check",
            "Prints a small test pattern on one sheet of plain paper. Broken or missing lines mean the print head needs cleaning.",
            "Print test pattern", null, EscprStream.nozzleCheck(),
        ),
        CareAction(
            "clean-head", "Clean the print head",
            "The printer flushes ink through the head. It takes a minute or two and uses some ink.",
            "Clean head",
            "Cleaning uses ink. Do it only when the nozzle check shows gaps, and do not switch the printer off while it runs.",
            EscprStream.cleanHead(),
        ),
    )

    private const val DPI = 360
    private const val MARGIN = 42 // 3 mm, the standard bordered layout
    private const val BAND_ROWS = 128

    private val paperPixels = mapOf(
        "a4" to (2976 to 4209), "letter" to (3060 to 3960), "legal" to (3060 to 5040), "4x6" to (1440 to 2160),
    )

    override fun match(device: DeviceInfo): Int {
        val epson = device.vendorId == 0x04B8 || device.maker.uppercase().contains("EPSON")
        if (!epson) return 0
        return if (device.commands.uppercase().contains("ESCPR")) 100 else 50
    }

    /** The grid is the printable area only; the printer adds the 3 mm border itself. */
    override fun rasterSpec(paper: Paper): RasterSpec {
        val (w, h) = paperPixels[paper.id] ?: paperPixels.getValue("a4")
        return RasterSpec(w - 2 * MARGIN, h - 2 * MARGIN, DPI, insetX = 0, insetY = 0)
    }

    override fun print(pages: PageProvider, options: PrintOptions, out: OutputStream, control: JobControl) {
        val (paperW, paperH) = paperPixels[options.paper.id] ?: paperPixels.getValue("a4")
        val spec = rasterSpec(options.paper)
        val total = pages.pageCount * options.copies
        EscprStream.startJob(out, paperW, paperH, MARGIN, spec.width, spec.height, options.color, Calendar.getInstance())
        var sheet = 0
        var pageOpen = false
        val rows = IntArray(spec.width * BAND_ROWS)
        val line = EscprStream.LineWriter(spec.width, options.color)
        try {
            for (copy in 0 until options.copies) {
                for (p in 0 until pages.pageCount) {
                    control.checkCancelled()
                    control.progress(sheet, total, 0f)
                    val page = pages.open(p, spec)
                    EscprStream.startPage(out, pagesLeft = total - sheet - 1)
                    pageOpen = true
                    var y = 0
                    while (y < spec.height) {
                        control.checkCancelled()
                        val n = minOf(BAND_ROWS, spec.height - y)
                        page.readRows(y, n, rows)
                        for (r in 0 until n) line.write(out, rows, r * spec.width, y + r)
                        y += n
                        out.flush()
                        control.progress(sheet, total, y.toFloat() / spec.height)
                    }
                    EscprStream.endPage(out)
                    pageOpen = false
                    out.flush()
                    sheet++
                }
            }
        } catch (e: PrintCancelledException) {
            // Cancelling only happens between whole rows, so the sheet can be ejected and the
            // job closed properly instead of leaving the printer waiting for more.
            if (pageOpen) EscprStream.endPage(out)
            EscprStream.endJob(out)
            out.flush()
            throw e
        }
        EscprStream.endJob(out)
        out.flush()
    }
}

/** The byte-level ESC/P-R job, laid out the way Epson's own Linux driver writes it. */
object EscprStream {
    private val EXIT_PACKET_MODE = byteArrayOf(
        0x00, 0x00, 0x00, 0x1B, 0x01, 0x40, 0x45, 0x4A, 0x4C, 0x20,
        0x31, 0x32, 0x38, 0x34, 0x2E, 0x34, 0x0A, 0x40, 0x45, 0x4A,
        0x4C, 0x20, 0x20, 0x20, 0x20, 0x20, 0x0A,
    )
    private val INIT = byteArrayOf(0x1B, 0x40)
    private val ENTER_REMOTE = byteArrayOf(0x1B, 0x28, 0x52, 0x08, 0x00, 0x00) + ascii("REMOTE1")
    private val EXIT_REMOTE = byteArrayOf(0x1B, 0x00, 0x00, 0x00)
    private val ENTER_ESCPR = byteArrayOf(0x1B, 0x28, 0x52, 0x06, 0x00, 0x00) + ascii("ESCPR")

    private fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII)

    /** Leaves any job mode, runs remote-mode [commands], and ejects a sheet if one was fed. */
    private fun maintenance(commands: ByteArray): ByteArray =
        EXIT_PACKET_MODE + INIT + INIT + ENTER_REMOTE + commands + EXIT_REMOTE +
            byteArrayOf(0x1B, 0x00, 0x0C, 0x1B, 0x00, 0x1B, 0x00)

    // VI: version query that newer models expect first. NC: nozzle check, the newer pattern and then the classic one.
    fun nozzleCheck(): ByteArray = maintenance(
        ascii("VI") + byteArrayOf(0x02, 0x00, 0x00, 0x00) +
            ascii("NC") + byteArrayOf(0x02, 0x00, 0x00, 0x10) + ascii("NC") + byteArrayOf(0x02, 0x00, 0x00, 0x00)
    )

    // CH: clean all heads.
    fun cleanHead(): ByteArray = maintenance(ascii("CH") + byteArrayOf(0x02, 0x00, 0x00, 0x00))

    fun startJob(
        out: OutputStream, paperW: Int, paperH: Int, margin: Int, printW: Int, printH: Int,
        color: Boolean, now: Calendar,
    ) {
        out.write(EXIT_PACKET_MODE)
        out.write(INIT)
        out.write(ENTER_REMOTE)
        // TI: the phone's clock.
        val year = now.get(Calendar.YEAR)
        out.write(ascii("TI"))
        out.write(byteArrayOf(0x08, 0x00, 0x00, (year ushr 8).toByte(), year.toByte(),
            (now.get(Calendar.MONTH) + 1).toByte(), now.get(Calendar.DAY_OF_MONTH).toByte(),
            now.get(Calendar.HOUR_OF_DAY).toByte(), now.get(Calendar.MINUTE).toByte(),
            now.get(Calendar.SECOND).toByte()))
        // JS: job start. JH: job header. HD. PP: paper path, FF = let the printer choose.
        out.write(ascii("JS")); out.write(byteArrayOf(0x04, 0x00, 0x00, 0x00, 0x00, 0x00))
        out.write(ascii("JH")); out.write(byteArrayOf(0x0E, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00))
        out.write(ascii("ESCPRLib"))
        out.write(ascii("HD")); out.write(byteArrayOf(0x03, 0x00, 0x00, 0x03, 0x04))
        out.write(ascii("PP")); out.write(byteArrayOf(0x03, 0x00, 0x00, 0x01, 0xFF.toByte()))
        out.write(EXIT_REMOTE)
        out.write(ENTER_ESCPR)

        // Quality: plain paper, normal quality, colour or mono, no tone changes, full RGB, no palette.
        command(out, 'q', "setq", byteArrayOf(0x00, 0x01, if (color) 0x00 else 0x01, 0, 0, 0, 0x00, 0, 0))

        // Job: sheet size, top and left margin, printable size, 360 dpi, default print direction.
        val job = ByteArray(22)
        be32(job, 0, paperW); be32(job, 4, paperH)
        be16(job, 8, margin); be16(job, 10, margin)
        be32(job, 12, printW); be32(job, 16, printH)
        job[20] = 0x00; job[21] = 0x00
        command(out, 'j', "setj", job)
    }

    fun startPage(out: OutputStream, pagesLeft: Int) {
        command(out, 'p', "sttp", ByteArray(0))
        command(out, 'p', "setn", byteArrayOf(pagesLeft.coerceIn(0, 2).toByte()))
    }

    fun endPage(out: OutputStream) = command(out, 'p', "endp", byteArrayOf(0x00))

    fun endJob(out: OutputStream) {
        command(out, 'j', "endj", ByteArray(0))
        out.write(INIT)
        out.write(ENTER_REMOTE)
        out.write(ascii("JE")); out.write(byteArrayOf(0x01, 0x00, 0x00))
        out.write(EXIT_REMOTE)
    }

    private fun command(out: OutputStream, cls: Char, name: String, params: ByteArray) {
        out.write(0x1B); out.write(cls.code)
        le32(out, params.size)
        out.write(ascii(name))
        out.write(params)
    }

    private fun le32(out: OutputStream, v: Int) {
        out.write(v); out.write(v ushr 8); out.write(v ushr 16); out.write(v ushr 24)
    }

    private fun be32(b: ByteArray, o: Int, v: Int) {
        b[o] = (v ushr 24).toByte(); b[o + 1] = (v ushr 16).toByte(); b[o + 2] = (v ushr 8).toByte(); b[o + 3] = v.toByte()
    }

    private fun be16(b: ByteArray, o: Int, v: Int) {
        b[o] = (v ushr 8).toByte(); b[o + 1] = v.toByte()
    }

    /** Sends one row of pixels. Rows that are completely white are simply not sent. */
    class LineWriter(private val width: Int, private val color: Boolean) {
        private val rgb = ByteArray(width * 3)
        private val packed = ByteArray(width * 3 + 16)
        private val header = ByteArray(17)

        init {
            header[0] = 0x1B; header[1] = 'd'.code.toByte()
            header[6] = 'd'.code.toByte(); header[7] = 's'.code.toByte()
            header[8] = 'n'.code.toByte(); header[9] = 'd'.code.toByte()
        }

        fun write(out: OutputStream, argb: IntArray, off: Int, y: Int) {
            var blank = true
            var o = 0
            for (x in 0 until width) {
                val p = argb[off + x]
                var r = (p ushr 16) and 0xFF
                var g = (p ushr 8) and 0xFF
                var b = p and 0xFF
                if (!color) {
                    val grey = (r * 77 + g * 150 + b * 29) ushr 8
                    r = grey; g = grey; b = grey
                }
                if (blank && (r and g and b) != 0xFF) blank = false
                rgb[o++] = r.toByte(); rgb[o++] = g.toByte(); rgb[o++] = b.toByte()
            }
            if (blank) return

            var size = rle(rgb, width, packed)
            val compressed = size >= 0
            if (!compressed) size = width * 3
            val params = 7 + size
            header[2] = params.toByte(); header[3] = (params ushr 8).toByte()
            header[4] = (params ushr 16).toByte(); header[5] = (params ushr 24).toByte()
            header[10] = 0; header[11] = 0                               // left edge
            header[12] = (y ushr 8).toByte(); header[13] = y.toByte()   // row
            header[14] = if (compressed) 1 else 0
            header[15] = (size ushr 8).toByte(); header[16] = size.toByte()
            out.write(header)
            out.write(if (compressed) packed else rgb, 0, size)
        }

        /**
         * Run-length packing, one count byte per run of whole pixels: 0..0x7F copies that many + 1
         * pixels as they are, 0x80..0xFF repeats the next pixel 257 - n times.
         * Returns the packed size, or -1 when packing would make the row longer.
         */
        private fun rle(src: ByteArray, pixels: Int, dst: ByteArray): Int {
            val limit = pixels * 3
            var s = 0      // pixel index
            var d = 0
            while (s < pixels) {
                if (s + 1 < pixels && same(src, s, s + 1)) {
                    var rep = 2
                    while (s + rep < pixels && rep < 0x81 && same(src, s + rep - 1, s + rep)) rep++
                    if (d + 4 > limit) return -1
                    dst[d++] = (0xFF - rep + 2).toByte()
                    dst[d++] = src[s * 3]; dst[d++] = src[s * 3 + 1]; dst[d++] = src[s * 3 + 2]
                    s += rep
                } else {
                    var n = 1
                    while (s + n + 1 < pixels && n < 0x80 && !same(src, s + n, s + n + 1)) n++
                    if (d + 1 + n * 3 > limit) return -1
                    dst[d++] = (n - 1).toByte()
                    System.arraycopy(src, s * 3, dst, d, n * 3)
                    d += n * 3
                    s += n
                }
            }
            return d
        }

        private fun same(b: ByteArray, i: Int, j: Int): Boolean {
            val a = i * 3
            val c = j * 3
            return b[a] == b[c] && b[a + 1] == b[c + 1] && b[a + 2] == b[c + 2]
        }
    }
}
