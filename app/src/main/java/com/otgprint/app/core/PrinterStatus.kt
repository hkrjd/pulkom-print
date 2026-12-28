package com.otgprint.app.core

/** What can stop a printer mid-job, in words for the person standing next to it. */
enum class Trouble(val message: String) {
    OK(""),
    PAPER_OUT("The printer is out of paper. Add paper and it will carry on."),
    JAM("Paper is stuck in the printer. Clear it and the printer will carry on."),
    COVER_OPEN("A cover on the printer is open. Close it and the printer will carry on."),
    INK_OUT("The printer is out of ink or toner."),
    ATTENTION("The printer needs attention. Look for a blinking light or a message on it."),
}

/** Reads the three ways a printer reports trouble. Each returns null when it says nothing useful. */
object StatusReader {
    /**
     * The USB printer-class status byte. Bit 5 set = paper empty. Bit 3 clear = error, but some
     * printers leave it clear all the time, so it only counts if it was set when the job began.
     */
    fun fromPortStatus(status: Int?, atStart: Int?): Trouble? {
        status ?: return null
        if (status and 0x20 != 0) return Trouble.PAPER_OUT
        if (status and 0x08 == 0 && atStart != null && atStart and 0x08 != 0) return Trouble.ATTENTION
        return Trouble.OK
    }

    /** Whatever the printer sent back: HP status lines (CODE=40021) or an Epson "ST2" report. The newest one wins. */
    fun fromReplies(data: ByteArray): Trouble? {
        val text = String(data, Charsets.ISO_8859_1)
        val pjl = text.lastIndexOf("CODE=")
        val st2 = text.lastIndexOf("@BDC ST2")
        return when {
            pjl < 0 && st2 < 0 -> null
            pjl > st2 -> fromPjlCode(text.substring(pjl + 5).takeWhile { it.isDigit() }.toIntOrNull())
            else -> fromEpsonSt2(data, st2)
        }
    }

    /** HP status codes: 10xxx is normal running, 40xxx to 42xxx need a person. */
    fun fromPjlCode(code: Int?): Trouble? = when {
        code == null -> null
        code == 40021 -> Trouble.COVER_OPEN
        code == 40022 || code / 1000 == 42 -> Trouble.JAM
        code / 1000 == 41 -> Trouble.PAPER_OUT
        code == 40010 || code == 40038 -> Trouble.INK_OUT
        code / 1000 == 40 -> Trouble.ATTENTION
        code / 1000 == 10 -> Trouble.OK
        else -> null
    }

    /** Epson: "@BDC ST2", CR LF, a two-byte length, then fields of (id, length, bytes). Field 1 = state, 2 = error. */
    private fun fromEpsonSt2(data: ByteArray, at: Int): Trouble? {
        var p = at + 10
        if (p + 2 > data.size) return null
        val end = minOf(data.size, p + 2 + ((data[p].toInt() and 0xFF) or ((data[p + 1].toInt() and 0xFF) shl 8)))
        p += 2
        var state = -1
        var error = -1
        while (p + 2 <= end) {
            val id = data[p].toInt() and 0xFF
            val len = data[p + 1].toInt() and 0xFF
            if (p + 2 + len > end) break
            if (len >= 1) {
                if (id == 1) state = data[p + 2].toInt() and 0xFF
                if (id == 2) error = data[p + 2].toInt() and 0xFF
            }
            p += 2 + len
        }
        if (state < 0) return null
        if (state != 0) return Trouble.OK
        return when (error) {
            2 -> Trouble.COVER_OPEN
            4 -> Trouble.JAM
            5 -> Trouble.INK_OUT
            6 -> Trouble.PAPER_OUT
            else -> Trouble.ATTENTION
        }
    }
}

/** Something the printer can do to look after itself, started from the app. */
class CareAction(
    val id: String,
    val title: String,
    val detail: String,
    val button: String,
    /** Asked before starting when the action costs ink; null starts at once. */
    val confirm: String?,
    val bytes: ByteArray,
)
