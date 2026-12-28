package com.otgprint.app.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer

/**
 * A stand-in scanner that behaves the way the SANE driver expects the real one to. It checks that
 * the app holds a correct conversation; it cannot prove the real scanner agrees.
 */
private class FakeScanner(val width: Int, val pad: Int, val rowsPerBand: Int, val bands: Int, val color: Boolean) : ScanLink {
    val commands = ArrayList<Int>()
    var settings: ByteArray? = null
    private val replies = ArrayDeque<ByteArray>()
    private var headOffset = 0
    private var expectSettings = false

    private fun ints(vararg v: Int): ByteArray = ByteBuffer.allocate(v.size * 4).apply { v.forEach { putInt(it) } }.array()
    private fun packet(command: Int, status: Int = 0, size: Int = 0) = ints(HpM1005Scanner.MAGIC, command, 0, 0, status, size, 0, 0)

    fun pixel(layer: Int, x: Int, y: Int): Byte = (layer * 50 + x * 7 + y * 3).toByte()

    private fun band(layer: Int, firstRow: Int, rows: Int) {
        val stride = width + pad
        val body = ByteArray(stride * rows) { i -> if (i % stride < width) pixel(layer, i % stride, firstRow + i / stride) else 0xFF.toByte() }
        replies.add(packet(HpM1005Scanner.DATA, size = 24 + body.size))
        replies.add(ints(layer, 0, 0, 0, width, stride))
        replies.add(body)
    }

    override fun write(data: ByteArray) {
        if (expectSettings) {
            settings = data
            expectSettings = false
            replies.add(packet(HpM1005Scanner.SET_CONF))
            return
        }
        assertEquals(32, data.size)
        val b = ByteBuffer.wrap(data)
        assertEquals(HpM1005Scanner.MAGIC, b.getInt(0))
        val command = b.getInt(4)
        commands.add(command)
        when (command) {
            HpM1005Scanner.READ_STATUS -> replies.add(packet(command))
            HpM1005Scanner.READ_CONF -> { replies.add(packet(command, size = 12)); replies.add(ByteArray(12)) }
            HpM1005Scanner.SET_CONF -> { assertEquals(100, b.getInt(20)); expectSettings = true }
            HpM1005Scanner.START_SCAN -> {
                replies.add(packet(command))
                replies.add(packet(command, size = 8)); replies.add(ByteArray(8))
                replies.add(packet(command)); replies.add(packet(command))
                val layers = if (color) listOf(3, 4, 5) else listOf(6)
                // All but the last band come layer by layer; the last three come as RRR GGG BBB.
                for (i in 0 until bands - 3) layers.forEach { band(it, i * rowsPerBand, rowsPerBand) }
                layers.forEach { layer -> for (i in bands - 3 until bands) band(layer, i * rowsPerBand, rowsPerBand) }
                replies.add(packet(HpM1005Scanner.END_DATA))
            }
            HpM1005Scanner.GO_IDLE -> { replies.add(packet(command)); replies.add(packet(command)) }
            HpM1005Scanner.UNKNOWN_1 -> replies.add(packet(command))
        }
    }

    override fun read(into: ByteArray, offset: Int, max: Int): Int {
        val head = replies.firstOrNull() ?: return 0
        val n = minOf(max, head.size - headOffset)
        System.arraycopy(head, headOffset, into, offset, n)
        headOffset += n
        if (headOffset == head.size) { replies.removeFirst(); headOffset = 0 }
        return n
    }
}

class HpScannerTest {
    private val quiet = object : ScanControl {
        override fun progress(fraction: Float) {}
        override val cancelled = false
    }

    @Test
    fun settingsBlockMatchesTheSaneDriver() {
        val b = ByteBuffer.wrap(HpM1005Scanner.settings(300, color = true))
        val ints = IntArray(25) { b.getInt(it * 4) }
        assertArrayEquals(
            intArrayOf(0x15, 6, 6, 300, 1, 1, 1, 1, 0, 0, 8, 0, 0, 0, 0, 2, 0, 0, 0x490, 0x351, 0, 0, 0x491, 0x352, 1),
            ints,
        )
        val grey = ByteBuffer.wrap(HpM1005Scanner.settings(150, color = false))
        assertEquals(6, grey.getInt(15 * 4))
        assertEquals(0, grey.getInt(24 * 4))
    }

    @Test
    fun colourScanComesOutWithLayersInPlace() {
        val scanner = FakeScanner(width = 40, pad = 8, rowsPerBand = 30, bands = 5, color = true)
        val image = HpM1005Scanner.scan(scanner, 75, true, quiet, settleMs = 0)
        assertEquals(listOf(0x15, 0x0, 0x6, 0x7, 0x2, 0x3, 0x1, 0x15), scanner.commands)
        assertEquals(100, scanner.settings!!.size)
        assertEquals(40, image.width)
        assertEquals(150, image.height)
        assertTrue(image.color)
        for ((p, layer) in listOf(3, 4, 5).withIndex()) for (y in 0 until 150) for (x in 0 until 40) {
            if (image.planes[p][y * 40 + x] != scanner.pixel(layer, x, y)) fail("layer $layer wrong at $x,$y")
        }
    }

    @Test
    fun greyScanStopsAtTheHeightOfTheGlass() {
        // 0x490 hundredths of an inch at 75 dpi is 876 rows; the scanner sends a few more.
        val scanner = FakeScanner(width = 16, pad = 0, rowsPerBand = 100, bands = 9, color = false)
        val image = HpM1005Scanner.scan(scanner, 75, false, quiet, settleMs = 0)
        assertEquals(876, image.height)
        assertEquals(1, image.planes.size)
        assertEquals(scanner.pixel(6, 5, 875), image.planes[0][875 * 16 + 5])
    }

    @Test
    fun cancellingStillParksTheScanner() {
        val scanner = FakeScanner(width = 16, pad = 0, rowsPerBand = 10, bands = 4, color = false)
        val stop = object : ScanControl {
            override fun progress(fraction: Float) {}
            override val cancelled = true
        }
        try {
            HpM1005Scanner.scan(scanner, 75, false, stop, settleMs = 0)
            fail("should have been cancelled")
        } catch (_: ScanCancelledException) {
        }
        assertEquals(0x15, scanner.commands.last())
        assertTrue(scanner.commands.contains(0x3))
    }
}
