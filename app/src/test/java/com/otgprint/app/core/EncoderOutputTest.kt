package com.otgprint.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Calendar

/**
 * Writes print jobs for fixed test pictures into build/test-out, so they can be checked against
 * the reference Linux drivers (foo2xqx / xqxdecode / jbgtopbm for HP, epson-escpr for Epson).
 */
class EncoderOutputTest {
    private val outDir = File("build/test-out").apply { mkdirs() }

    private val noControl = object : JobControl {
        override fun progress(page: Int, pageCount: Int, fraction: Float) {}
        override val cancelled = false
    }

    private class FormulaPage(
        override val width: Int, override val height: Int, val pixel: (Int, Int) -> Int,
    ) : PageRaster {
        override fun readRows(y: Int, count: Int, dst: IntArray) {
            var o = 0
            for (r in y until y + count) for (x in 0 until width) dst[o++] = pixel(x, r)
        }
    }

    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** The same picture the Python reference script draws. */
    private fun epsonPixel(x: Int, y: Int): Int = when {
        y in 300 until 900 && x in 200 until 1200 -> rgb((x - 200) * 255 / 1000, (y - 300) * 255 / 600, 128)
        y in 1200 until 1210 && x in 100 until 2700 -> rgb(0, 0, 0)
        y in 2000 until 2300 && x in 500 until 800 -> rgb(255, 0, 0)
        y in 2000 until 2300 && x in 900 until 1200 -> rgb(0, 0, 255)
        y in 3000 until 3100 && x in 1000 until 2000 -> rgb((x * 7 + y * 13) and 255, (x * 3) and 255, (y * 5) and 255)
        else -> rgb(255, 255, 255)
    }

    private fun epsonGrey(x: Int, y: Int): Int {
        val p = epsonPixel(x, y)
        val v = (((p ushr 16) and 255) + ((p ushr 8) and 255) + (p and 255)) / 3
        return rgb(v, v, v)
    }

    private fun epsonJob(color: Boolean, pages: Int, pixel: (Int, Int) -> Int): ByteArray {
        val out = ByteArrayOutputStream()
        val fixed = Calendar.getInstance().apply { clear(); set(1900, 0, 1, 1, 1, 1) }
        EscprStream.startJob(out, 2976, 4209, 42, 2892, 4125, color, fixed)
        val line = EscprStream.LineWriter(2892, color)
        val page = FormulaPage(2892, 4125, pixel)
        val rows = IntArray(2892 * 64)
        for (p in 0 until pages) {
            EscprStream.startPage(out, pages - p - 1)
            var y = 0
            while (y < 4125) {
                val n = minOf(64, 4125 - y)
                page.readRows(y, n, rows)
                for (r in 0 until n) line.write(out, rows, r * 2892, y + r)
                y += n
            }
            EscprStream.endPage(out)
        }
        EscprStream.endJob(out)
        return out.toByteArray()
    }

    @Test
    fun epsonJobs() {
        File(outDir, "epson_color.prn").writeBytes(epsonJob(true, 1, ::epsonPixel))
        File(outDir, "epson_mono.prn").writeBytes(epsonJob(false, 1, ::epsonGrey))
    }

    @Test
    fun epsonDriverRunsEndToEnd() {
        val out = ByteArrayOutputStream()
        val provider = object : PageProvider {
            override val pageCount = 2
            override fun open(index: Int, spec: RasterSpec) = FormulaPage(spec.width, spec.height, ::epsonPixel)
        }
        EpsonEscprDriver.print(provider, PrintOptions(Papers.A4, copies = 2), out, noControl)
        val bytes = out.toByteArray()
        fun count(tag: String) = bytes.toString(Charsets.ISO_8859_1).windowed(tag.length).count { it == tag }
        assertEquals(4, count("sttp"))
        assertEquals(4, count("endp"))
        assertEquals(1, count("endj"))
    }

    /** A page with text-like marks, solid areas, a grey ramp and a lot of empty paper. */
    private fun hpPixel(x: Int, y: Int): Int {
        if (x < 100 || y < 100 || x >= 4860 || y >= 6916) return rgb(255, 255, 255)
        return when {
            y in 400 until 2400 -> {
                // rows of small blocks, a bit like lines of type
                val row = (y - 400) / 100
                val inLine = (y - 400) % 100 < 56
                val cell = (x * 31 + row * 977) % 61
                if (inLine && cell < 23 && ((x / 7 + y / 5 + row) % 3 != 0)) rgb(0, 0, 0) else rgb(255, 255, 255)
            }
            y in 2800 until 3800 -> { val v = (x - 100) * 255 / 4760; rgb(v, v, v) }
            y in 4200 until 4260 -> rgb(0, 0, 0)
            y in 4600 until 5600 && x in 800 until 2600 -> rgb(200, 30, 30)
            y in 4600 until 5600 && x in 3000 until 4400 -> {
                val v = ((x xor y) * 2654435761L.toInt() ushr 24) and 255; rgb(v, v, v)
            }
            else -> rgb(255, 255, 255)
        }
    }

    @Test
    fun hpJob() {
        val spec = HpXqxDriver.rasterSpec(Papers.A4)
        assertEquals(4960, spec.width)
        val bits = HpXqxDriver.rasterize(FormulaPage(spec.width, spec.height, ::hpPixel), photo = true)
        assertEquals(4992, bits.paddedWidth)

        // The picture as the printer should see it, padded and unpadded.
        File(outDir, "hp_padded.pbm").outputStream().use { o ->
            o.write("P4\n${bits.paddedWidth} ${bits.height}\n".toByteArray())
            o.write(bits.data)
        }
        File(outDir, "hp_page.pbm").outputStream().use { o ->
            o.write("P4\n${bits.realWidth} ${bits.height}\n".toByteArray())
            val rowBytes = bits.realWidth / 8
            for (y in 0 until bits.height) o.write(bits.data, y * bits.stride, rowBytes)
        }

        val t0 = System.nanoTime()
        val jbig = Jbig1Encoder(bits.paddedWidth, bits.height).encode(bits.data, bits.stride)
        println("JBIG: ${jbig.size} bytes in ${(System.nanoTime() - t0) / 1_000_000} ms")
        File(outDir, "hp_page.jbg").writeBytes(jbig)
        assertTrue(jbig.size > 20)

        val out = ByteArrayOutputStream()
        XqxStream.startDoc(out, "20260101010101")
        XqxStream.page(out, jbig, bits.realWidth, 1, 9, 600)
        XqxStream.endDoc(out)
        File(outDir, "hp_page.xqx").writeBytes(out.toByteArray())

        // The same page with toner saving on and the darkest setting.
        val eco = ByteArrayOutputStream()
        XqxStream.startDoc(eco, "20260101010101", density = 5, economode = true)
        XqxStream.page(eco, jbig, bits.realWidth, 1, 9, 600, economode = true)
        XqxStream.endDoc(eco)
        File(outDir, "hp_page_eco.xqx").writeBytes(eco.toByteArray())
    }

    @Test
    fun jbigSmallShapes() {
        // Odd sizes: one stripe, a partial last stripe, an all-white and an all-black page.
        val cases = listOf(Triple(64, 1, 1), Triple(128, 130, 2), Triple(256, 300, 3), Triple(64, 200, 4), Triple(64, 200, 5))
        for ((w, h, kind) in cases) {
            val stride = w / 8
            val data = ByteArray(stride * h)
            when (kind) {
                4 -> {}
                5 -> data.fill(0xFF.toByte())
                else -> {
                    var seed = 12345 * kind
                    for (i in data.indices) {
                        seed = seed * 1103515245 + 12345
                        data[i] = if ((i / stride) % 7 < 2) 0 else (seed ushr 16).toByte()
                    }
                }
            }
            File(outDir, "small_$kind.pbm").outputStream().use { o ->
                o.write("P4\n$w $h\n".toByteArray()); o.write(data)
            }
            File(outDir, "small_$kind.jbg").writeBytes(Jbig1Encoder(w, h).encode(data, stride))
        }
    }
}
