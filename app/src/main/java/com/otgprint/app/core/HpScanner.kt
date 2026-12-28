package com.otgprint.app.core

import java.io.IOException

/** The cable to a scanner: whole messages out, bytes back. */
interface ScanLink {
    fun write(data: ByteArray)

    /** Waits for the scanner and puts up to [max] bytes into [into] at [offset]. Returns 0 if it sent nothing in time. */
    fun read(into: ByteArray, offset: Int, max: Int): Int
}

interface ScanControl {
    fun progress(fraction: Float)
    val cancelled: Boolean
}

class ScanCancelledException : RuntimeException("Scan cancelled")

/** A scanned page: one grey plane, or red, green and blue planes, each [width] x [height] bytes. */
class ScanImage(val width: Int, val height: Int, val planes: List<ByteArray>) {
    val color: Boolean get() = planes.size == 3
}

/**
 * The flatbed scanner of the HP LaserJet M1005 (and M1120). The printer maker never published
 * this language; it is followed here as worked out by the SANE project's "hpljm1005" driver.
 *
 * Everything is 32-bit big-endian numbers. A 32-byte packet (magic, command, ..., size of what
 * follows) goes each way; the picture comes back one colour layer at a time.
 */
object HpM1005Scanner {
    const val MAGIC = 0x41535001
    const val READ_STATUS = 0x0
    const val UNKNOWN_1 = 0x1
    const val START_SCAN = 0x2
    const val GO_IDLE = 0x3
    const val DATA = 0x5
    const val READ_CONF = 0x6
    const val SET_CONF = 0x7
    const val END_DATA = 0xE
    const val RESET = 0x15

    const val RED = 3
    const val GREEN = 4
    const val BLUE = 5
    const val GRAY = 6

    /** The whole glass, in the scanner's own units of 1/100 inch: 216 x 297 mm. */
    const val GLASS_W = 0x351
    const val GLASS_H = 0x490

    val resolutions = listOf(75, 100, 150, 200, 300, 600, 1200)

    /** USB ids of the models that speak this language. */
    fun speaks(vendorId: Int, productId: Int) = vendorId == 0x03F0 && productId in setOf(0x3B17, 0x5617, 0x5717)

    fun packet(command: Int, followedBy: Int = 0): ByteArray {
        val p = ByteArray(32)
        put(p, 0, MAGIC)
        put(p, 1, command)
        put(p, 5, followedBy)
        return p
    }

    /** The 100-byte settings block for a scan of the whole glass. */
    fun settings(dpi: Int, color: Boolean): ByteArray {
        val c = ByteArray(100)
        put(c, 0, 0x15)
        put(c, 1, 6) // brightness, 1 to 11
        put(c, 2, 6) // contrast, 1 to 11
        put(c, 3, dpi)
        for (i in 4..7) put(c, i, 1)
        put(c, 10, 8)
        put(c, 15, if (color) 2 else 6)
        put(c, 16, 0) // top
        put(c, 17, 0) // left
        put(c, 18, GLASS_H)
        put(c, 19, GLASS_W)
        put(c, 22, GLASS_H + 1)
        put(c, 23, GLASS_W + 1)
        put(c, 24, if (color) 1 else 0)
        return c
    }

    /** Scans the whole glass. Blocks until the scanner has finished, which takes it about half a minute. */
    @Throws(IOException::class)
    fun scan(link: ScanLink, dpi: Int, color: Boolean, control: ScanControl, settleMs: Long = 2000): ScanImage {
        require(dpi in resolutions)
        val io = Io(link)
        link.write(packet(RESET))
        link.write(packet(READ_STATUS))
        val ready = io.ack()
        if (ready.status != 0) throw IOException("The scanner is busy. Wait until the printer is quiet and try again.")

        link.write(packet(READ_CONF))
        io.skip(io.ack().size)
        link.write(packet(SET_CONF, 100))
        link.write(settings(dpi, color))
        io.ack()

        link.write(packet(START_SCAN))
        io.ack()
        repeat(3) { io.skip(io.ack().size) }

        val expectedHeight = GLASS_H * dpi / 100
        val layers = if (color) listOf(RED, GREEN, BLUE) else listOf(GRAY)
        val planes = layers.associateWith { Plane() }
        var width = 0
        var stride = 0
        val head = ByteArray(32)
        var cancelled = false
        while (true) {
            io.exact(head, 0, 32)
            if (int(head, 0) != MAGIC) continue
            val command = int(head, 1)
            if (command == END_DATA) break
            if (command != DATA) continue
            var left = int(head, 5)
            io.exact(head, 0, 24)
            left -= 24
            val layer = int(head, 0)
            val plane = planes[layer] ?: throw IOException("The scanner sent something unexpected. Try again.")
            if (stride == 0) {
                width = int(head, 4)
                stride = int(head, 5)
                if (width <= 0 || stride < width || stride > 20000) throw IOException("The scanner sent something unexpected. Try again.")
                planes.values.forEach { it.reserve(stride * (expectedHeight + 8)) }
            }
            // A scan cannot be stopped half way: the rest is taken from the scanner and thrown away.
            cancelled = cancelled || control.cancelled
            if (cancelled) io.skip(left) else {
                plane.reserve(plane.size + left)
                io.exact(plane.data, plane.size, left)
                plane.size += left
            }
            control.progress((planes.getValue(layers.last()).size.toFloat() / (stride.toFloat() * expectedHeight)).coerceIn(0f, 1f))
        }
        // Park the scan head.
        link.write(packet(GO_IDLE))
        io.ack()
        io.ack()
        link.write(packet(UNKNOWN_1))
        io.ack()
        link.write(packet(RESET))
        if (settleMs > 0) try { Thread.sleep(settleMs) } catch (_: InterruptedException) { }
        if (cancelled) throw ScanCancelledException()

        val rows = if (stride == 0) 0 else minOf(expectedHeight, planes.values.minOf { it.size / stride })
        if (rows == 0) throw IOException("The scanner sent no picture. Try again.")
        // Each row arrives padded on the right; keep only the picture.
        val out = layers.map { layer ->
            val src = planes.getValue(layer).data
            ByteArray(width * rows).also { dst -> for (y in 0 until rows) System.arraycopy(src, y * stride, dst, y * width, width) }
        }
        return ScanImage(width, rows, out)
    }

    private class Ack(val status: Int, val size: Int)

    private class Plane {
        var data = ByteArray(0)
        var size = 0
        fun reserve(capacity: Int) {
            if (capacity > data.size) data = data.copyOf(maxOf(capacity, data.size + data.size / 2))
        }
    }

    private class Io(private val link: ScanLink) {
        private val scratch = ByteArray(512)

        /** Reads exactly [count] bytes, one USB packet at a time so that a slow scanner never costs data. */
        fun exact(into: ByteArray, offset: Int, count: Int) {
            var got = 0
            var silent = 0
            while (got < count) {
                val n = link.read(into, offset + got, minOf(512, count - got))
                if (n > 0) { got += n; silent = 0 } else if (++silent >= 4) {
                    throw IOException("The scanner stopped answering. Check the cable and that the printer is on.")
                }
            }
        }

        fun skip(count: Int) {
            var left = count
            while (left > 0) {
                val n = minOf(512, left)
                exact(scratch, 0, n)
                left -= n
            }
        }

        fun ack(): Ack {
            exact(scratch, 0, 32)
            return Ack(int(scratch, 4), int(scratch, 5))
        }
    }

    private fun put(b: ByteArray, index: Int, value: Int) {
        val p = index * 4
        b[p] = (value ushr 24).toByte(); b[p + 1] = (value ushr 16).toByte(); b[p + 2] = (value ushr 8).toByte(); b[p + 3] = value.toByte()
    }

    private fun int(b: ByteArray, index: Int): Int {
        val p = index * 4
        return ((b[p].toInt() and 0xFF) shl 24) or ((b[p + 1].toInt() and 0xFF) shl 16) or ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF)
    }
}
