package com.otgprint.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrinterStatusTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test
    fun epsonCareCommandsMatchTheReferenceTool() {
        // What escputil (Gutenprint) sends for the L310, ET-2600 and ET-2700; see tools/epson_care_ref.sh.
        assertEquals(
            "0000001b0140454a4c20313238342e340a40454a4c20202020200a1b401b401b285208000052454d4f5445315649020000004e43020000104e43020000001b0000001b000c1b001b00",
            hex(EscprStream.nozzleCheck()),
        )
        assertEquals(
            "0000001b0140454a4c20313238342e340a40454a4c20202020200a1b401b401b285208000052454d4f5445314348020000001b0000001b000c1b001b00",
            hex(EscprStream.cleanHead()),
        )
    }

    @Test
    fun portStatus() {
        assertEquals(Trouble.OK, StatusReader.fromPortStatus(0x18, 0x18))
        assertEquals(Trouble.PAPER_OUT, StatusReader.fromPortStatus(0x38, 0x18))
        assertEquals(Trouble.ATTENTION, StatusReader.fromPortStatus(0x10, 0x18))
        // A printer that never sets the "no error" bit is not in trouble just for that.
        assertEquals(Trouble.OK, StatusReader.fromPortStatus(0x10, 0x10))
        assertNull(StatusReader.fromPortStatus(null, 0x18))
    }

    @Test
    fun hpStatusLines() {
        fun said(text: String) = StatusReader.fromReplies(text.toByteArray(Charsets.ISO_8859_1))
        assertNull(said("@PJL INFO STATUS\r\n"))
        assertEquals(Trouble.OK, said("@PJL USTATUS DEVICE\r\nCODE=10023\r\nDISPLAY=\"Printing\"\r\n"))
        assertEquals(Trouble.COVER_OPEN, said("CODE=10023\r\n@PJL USTATUS DEVICE\r\nCODE=40021\r\n"))
        assertEquals(Trouble.PAPER_OUT, said("CODE=41213\r\n"))
        assertEquals(Trouble.JAM, said("CODE=42201\r\n"))
        // The newest report wins: the cover was closed again.
        assertEquals(Trouble.OK, said("CODE=40021\r\nCODE=10001\r\n"))
    }

    @Test
    fun epsonStatusReport() {
        fun report(vararg fields: Int): ByteArray {
            val body = fields.map { it.toByte() }.toByteArray()
            return "@BDC ST2\r\n".toByteArray() + byteArrayOf(body.size.toByte(), 0) + body
        }
        assertEquals(Trouble.OK, StatusReader.fromReplies(report(1, 1, 4)))
        assertEquals(Trouble.PAPER_OUT, StatusReader.fromReplies(report(1, 1, 0, 2, 1, 6)))
        assertEquals(Trouble.JAM, StatusReader.fromReplies(report(0x0f, 2, 9, 9, 1, 1, 0, 2, 1, 4)))
        assertEquals(Trouble.INK_OUT, StatusReader.fromReplies(report(1, 1, 0, 2, 1, 5)))
    }
}
