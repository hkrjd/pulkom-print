package com.otgprint.app.core

/**
 * JBIG1 (ITU-T T.82) encoder for one black-and-white bitmap: a single layer, the two-line
 * template and typical prediction, which is what HP's host-based laser printers expect.
 *
 * The output is the 20-byte header (BIH) followed by the compressed stripes.
 */
class Jbig1Encoder(
    private val width: Int,
    private val height: Int,
    private val linesPerStripe: Int = 128,
    private val maxAtOffset: Int = 16,
) {
    init {
        require(width > 0 && width % 8 == 0) { "width must be a multiple of 8" }
        require(height > 0)
    }

    private val st = ByteArray(4096)
    private var c = 0
    private var a = 0
    private var sc = 0
    private var ct = 0
    private var buffer = -1

    private var out = ByteArray(1 shl 16)
    private var len = 0

    // Adaptive template: the one movable context pixel. 0 = its default place on the line above,
    // otherwise that many pixels to the left on the current line (which suits halftone screens).
    private var tx = 0
    private val hits = IntArray(MX_LIMIT + 1)
    private var sampled = 0

    /** [bitmap] holds [height] rows of [stride] bytes each, most significant bit leftmost, 1 = black. */
    fun encode(bitmap: ByteArray, stride: Int): ByteArray {
        val wb = width / 8
        require(stride >= wb && bitmap.size >= stride * height)
        len = 0
        st.fill(0)
        writeHeader()

        var ltpOld = false
        var y = 0
        tx = 0
        val mx = if (maxAtOffset < 5) 0 else minOf(maxAtOffset, MX_LIMIT)
        while (y < height) {
            val stripeStart = len
            c = 0; a = 0x10000; sc = 0; ct = 11; buffer = -1
            hits.fill(0); sampled = 0
            var decided = mx == 0
            var newTx = -1
            val end = minOf(y + linesPerStripe, height)
            while (y < end) {
                if (!decided && sampled > 2048) {
                    newTx = chooseTemplate(mx)
                    decided = true
                }
                val off = y * stride
                val prev = off - stride
                var same = true
                if (y > 0) {
                    for (b in 0 until wb) if (bitmap[off + b] != bitmap[prev + b]) { same = false; break }
                } else {
                    for (b in 0 until wb) if (bitmap[off + b].toInt() != 0) { same = false; break }
                }
                encodeBit(TPB2CX, if (same == ltpOld) 1 else 0)
                ltpOld = same
                if (!same) {
                    if (!decided) encodeLineSampling(bitmap, off, prev, wb, y > 0, mx)
                    else encodeLine(bitmap, off, prev, wb, y > 0)
                }
                y++
            }
            flush()
            // Trailing zero bytes of a stripe are redundant, but never split an FF 00 pair.
            while (len > stripeStart && out[len - 1].toInt() == 0) len--
            if (len > stripeStart && out[len - 1] == 0xFF.toByte()) put(0x00)
            put(MARKER_ESC)
            put(MARKER_SDNORM)
            if (newTx != -1) {
                // The move takes effect on the first line of the next stripe.
                tx = newTx
                put(MARKER_ESC); put(MARKER_ATMOVE)
                put(0); put(0); put(0); put(0)
                put(tx); put(0)
            }
        }
        return out.copyOf(len)
    }

    /** Picks a better place for the movable pixel, or -1 to leave it (the T.82 annex C rule). */
    private fun chooseTemplate(mx: Int): Int {
        val all = sampled
        var cmin = Int.MAX_VALUE
        var cmax = 0
        var tmax = 0
        for (t in 5..mx) {
            if (hits[t] > cmax) cmax = hits[t]
            if (hits[t] < cmin) cmin = hits[t]
            if (hits[t] > hits[tmax]) tmax = t
        }
        val clmin = minOf(hits[0], cmin)
        val clmax = maxOf(hits[0], cmax)
        val cur = hits[tx]
        // The reference does this arithmetic unsigned, so a negative difference counts as huge.
        fun gt(x: Int, y: Int) = Integer.compareUnsigned(x, y) > 0
        val move = all - cmax < (all shr 3) &&
            gt(cmax - cur, all - cmax) &&
            gt(cmax - cur, all shr 4) &&
            gt(cmax - (all - cur), all - cmax) &&
            gt(cmax - (all - cur), all shr 4) &&
            gt(cmax - cmin, all shr 2) &&
            (tx != 0 || gt(clmax - clmin, all shr 3))
        return if (move) tmax else -1
    }

    /** Same as [encodeLine], but also counts which neighbour predicts each pixel best. */
    private fun encodeLineSampling(bm: ByteArray, off: Int, prev: Int, wb: Int, hasPrev: Boolean, mx: Int) {
        var h1 = 0
        var h2 = if (hasPrev) (bm[prev].toInt() and 0xFF) shl 8 else 0
        val shift = 4 + tx
        var j = 0
        for (b in 0 until wb) {
            h1 = h1 or (bm[off + b].toInt() and 0xFF)
            if (hasPrev && b < wb - 1) h2 = h2 or (bm[prev + b + 1].toInt() and 0xFF)
            var k = 8
            while (k-- > 0) {
                h1 = h1 shl 1
                h2 = h2 shl 1
                val pix = (h1 ushr 8) and 1
                if (tx != 0) {
                    encodeBit(((h2 ushr 10) and 0x3E0) or ((h1 ushr shift) and 0x010) or ((h1 ushr 9) and 0x00F), pix)
                } else {
                    encodeBit(((h2 ushr 10) and 0x3F0) or ((h1 ushr 9) and 0x00F), pix)
                }
                if (sampled <= 2048 && j >= mx && j < width - 2) {
                    if (((h2 ushr 14) and 1) == pix) hits[0]++
                    for (t in 5..mx) if (((h1 ushr (8 + t)) and 1) == pix) hits[t]++
                    sampled++
                }
                j++
            }
        }
    }

    private fun encodeLine(bm: ByteArray, off: Int, prev: Int, wb: Int, hasPrev: Boolean) {
        var h1 = 0
        var h2 = if (hasPrev) (bm[prev].toInt() and 0xFF) shl 8 else 0
        if (tx == 0) {
            for (b in 0 until wb) {
                h1 = h1 or (bm[off + b].toInt() and 0xFF)
                if (hasPrev && b < wb - 1) h2 = h2 or (bm[prev + b + 1].toInt() and 0xFF)
                var k = 8
                while (k-- > 0) {
                    h1 = h1 shl 1
                    h2 = h2 shl 1
                    encodeBit(((h2 ushr 10) and 0x3F0) or ((h1 ushr 9) and 0x00F), (h1 ushr 8) and 1)
                }
            }
        } else {
            val shift = 4 + tx
            for (b in 0 until wb) {
                h1 = h1 or (bm[off + b].toInt() and 0xFF)
                if (hasPrev && b < wb - 1) h2 = h2 or (bm[prev + b + 1].toInt() and 0xFF)
                var k = 8
                while (k-- > 0) {
                    h1 = h1 shl 1
                    h2 = h2 shl 1
                    encodeBit(
                        ((h2 ushr 10) and 0x3E0) or ((h1 ushr shift) and 0x010) or ((h1 ushr 9) and 0x00F),
                        (h1 ushr 8) and 1,
                    )
                }
            }
        }
    }

    private fun writeHeader() {
        put(0); put(0); put(1); put(0)                       // DL, D, planes, reserved
        put32(width); put32(height); put32(linesPerStripe)
        put(maxAtOffset); put(0)                            // MX, MY
        put(ORDER_ILEAVE or ORDER_SMID)
        put(OPT_LRLTWO or OPT_TPDON or OPT_TPBON or OPT_DPON)
    }

    private fun put32(v: Int) {
        put(v ushr 24); put(v ushr 16); put(v ushr 8); put(v)
    }

    private fun put(b: Int) {
        if (len == out.size) out = out.copyOf(out.size * 2)
        out[len++] = b.toByte()
    }

    private fun encodeBit(cx: Int, pix: Int) {
        val s = st[cx].toInt()
        val ss = s and 0x7F
        val lsz = LSZ[ss]
        if ((((pix shl 7) xor s) and 0x80) != 0) {
            // less probable symbol
            a -= lsz
            if (a >= lsz) {
                c += a
                a = lsz
            }
            st[cx] = ((s and 0x80) xor NLPS[ss]).toByte()
        } else {
            // more probable symbol
            a -= lsz
            if (a >= 0x8000) return
            if (a < lsz) {
                c += a
                a = lsz
            }
            st[cx] = ((s and 0x80) or NMPS[ss]).toByte()
        }
        do {
            a = a shl 1
            c = c shl 1
            if (--ct == 0) {
                val temp = c ushr 19
                if (temp > 0xFF) {
                    // carry runs through the byte we held back and every queued FF
                    if (buffer >= 0) {
                        buffer++
                        put(buffer)
                        if (buffer == 0xFF) put(0x00)
                    }
                    while (sc > 0) { put(0x00); sc-- }
                    buffer = temp and 0xFF
                } else if (temp == 0xFF) {
                    sc++
                } else {
                    if (buffer >= 0) put(buffer)
                    while (sc > 0) { put(0xFF); put(0x00); sc-- }
                    buffer = temp
                }
                c = c and 0x7FFFF
                ct = 8
            }
        } while (a < 0x8000)
    }

    private fun flush() {
        val temp = (a - 1 + c) and 0xFFFF0000.toInt()
        c = if (temp < c) temp + 0x8000 else temp
        c = c shl ct
        if ((c and 0xF8000000.toInt()) != 0) {
            if (buffer >= 0) {
                put(buffer + 1)
                if (buffer + 1 == 0xFF) put(0x00)
            }
            if ((c and 0x7FFF800) != 0) while (sc > 0) { put(0x00); sc-- }
        } else {
            if (buffer >= 0) put(buffer)
            while (sc > 0) { put(0xFF); put(0x00); sc-- }
        }
        if ((c and 0x7FFF800) != 0) {
            val b1 = (c ushr 19) and 0xFF
            put(b1)
            if (b1 == 0xFF) put(0x00)
            if ((c and 0x7F800) != 0) {
                val b2 = (c ushr 11) and 0xFF
                put(b2)
                if (b2 == 0xFF) put(0x00)
            }
        }
    }

    private companion object {
        const val TPB2CX = 0x195
        const val MARKER_ESC = 0xFF
        const val MARKER_SDNORM = 0x02
        const val MARKER_ATMOVE = 0x06
        const val MX_LIMIT = 16
        const val ORDER_ILEAVE = 0x02
        const val ORDER_SMID = 0x01
        const val OPT_LRLTWO = 0x40
        const val OPT_TPDON = 0x10
        const val OPT_TPBON = 0x08
        const val OPT_DPON = 0x04

        // Probability estimation tables, ITU-T T.82 table 24.
        val LSZ = intArrayOf(
            0x5a1d, 0x2586, 0x1114, 0x080b, 0x03d8, 0x01da, 0x00e5, 0x006f,
            0x0036, 0x001a, 0x000d, 0x0006, 0x0003, 0x0001, 0x5a7f, 0x3f25,
            0x2cf2, 0x207c, 0x17b9, 0x1182, 0x0cef, 0x09a1, 0x072f, 0x055c,
            0x0406, 0x0303, 0x0240, 0x01b1, 0x0144, 0x00f5, 0x00b7, 0x008a,
            0x0068, 0x004e, 0x003b, 0x002c, 0x5ae1, 0x484c, 0x3a0d, 0x2ef1,
            0x261f, 0x1f33, 0x19a8, 0x1518, 0x1177, 0x0e74, 0x0bfb, 0x09f8,
            0x0861, 0x0706, 0x05cd, 0x04de, 0x040f, 0x0363, 0x02d4, 0x025c,
            0x01f8, 0x01a4, 0x0160, 0x0125, 0x00f6, 0x00cb, 0x00ab, 0x008f,
            0x5b12, 0x4d04, 0x412c, 0x37d8, 0x2fe8, 0x293c, 0x2379, 0x1edf,
            0x1aa9, 0x174e, 0x1424, 0x119c, 0x0f6b, 0x0d51, 0x0bb6, 0x0a40,
            0x5832, 0x4d1c, 0x438e, 0x3bdd, 0x34ee, 0x2eae, 0x299a, 0x2516,
            0x5570, 0x4ca9, 0x44d9, 0x3e22, 0x3824, 0x32b4, 0x2e17, 0x56a8,
            0x4f46, 0x47e5, 0x41cf, 0x3c3d, 0x375e, 0x5231, 0x4c0f, 0x4639,
            0x415e, 0x5627, 0x50e7, 0x4b85, 0x5597, 0x504f, 0x5a10, 0x5522,
            0x59eb,
        )
        val NMPS = intArrayOf(
            1, 2, 3, 4, 5, 6, 7, 8,
            9, 10, 11, 12, 13, 13, 15, 16,
            17, 18, 19, 20, 21, 22, 23, 24,
            25, 26, 27, 28, 29, 30, 31, 32,
            33, 34, 35, 9, 37, 38, 39, 40,
            41, 42, 43, 44, 45, 46, 47, 48,
            49, 50, 51, 52, 53, 54, 55, 56,
            57, 58, 59, 60, 61, 62, 63, 32,
            65, 66, 67, 68, 69, 70, 71, 72,
            73, 74, 75, 76, 77, 78, 79, 48,
            81, 82, 83, 84, 85, 86, 87, 71,
            89, 90, 91, 92, 93, 94, 86, 96,
            97, 98, 99, 100, 93, 102, 103, 104,
            99, 106, 107, 103, 109, 107, 111, 109,
            111,
        )

        // Low 7 bits: next state after an LPS. Top bit: swap the meaning of MPS.
        val NLPS = intArrayOf(
            129, 14, 16, 18, 20, 23, 25, 28,
            30, 33, 35, 9, 10, 12, 143, 36,
            38, 39, 40, 42, 43, 45, 46, 48,
            49, 51, 52, 54, 56, 57, 59, 60,
            62, 63, 32, 33, 165, 64, 65, 67,
            68, 69, 70, 72, 73, 74, 75, 77,
            78, 79, 48, 50, 50, 51, 52, 53,
            54, 55, 56, 57, 58, 59, 61, 61,
            193, 80, 81, 82, 83, 84, 86, 87,
            87, 72, 72, 74, 74, 75, 77, 77,
            208, 88, 89, 90, 91, 92, 93, 86,
            216, 95, 96, 97, 99, 99, 93, 223,
            101, 102, 103, 104, 99, 105, 106, 107,
            103, 233, 108, 109, 110, 111, 238, 112,
            240,
        )
    }
}
