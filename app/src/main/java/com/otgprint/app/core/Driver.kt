package com.otgprint.app.core

import java.io.OutputStream

/** A sheet size the user can pick. */
data class Paper(val id: String, val label: String, val widthMm: Double, val heightMm: Double)

/**
 * The pixel grid a driver wants for one sheet. The picture must stay inside the insets:
 * the printer cannot put ink or toner any closer to the edge than that.
 */
data class RasterSpec(
    val width: Int,
    val height: Int,
    val dpi: Int,
    val insetX: Int,
    val insetY: Int,
)

/** One page, already laid out on the driver's pixel grid, handed over a few rows at a time. */
interface PageRaster {
    val width: Int
    val height: Int

    /** Fills [dst] with [count] rows from row [y] down, as opaque ARGB on a white sheet. */
    fun readRows(y: Int, count: Int, dst: IntArray)
}

/** The pages of the job, in print order. */
interface PageProvider {
    val pageCount: Int
    fun open(index: Int, spec: RasterSpec): PageRaster
}

data class PrintOptions(
    val paper: Paper,
    val copies: Int = 1,
    /** Colour printers only: false prints in black ink. */
    val color: Boolean = true,
    /** Black-and-white printers only: true keeps photo greys, false makes text crisper. */
    val photo: Boolean = false,
    /** Laser printers with toner options only. */
    val tonerSave: Boolean = false,
    /** Laser printers with toner options only: 1 (lightest) to 5 (darkest). */
    val density: Int = 3,
)

/** What the printer says about itself over USB. */
class DeviceInfo(val vendorId: Int, val productId: Int, val ieee1284: String) {
    private val fields: Map<String, String> = ieee1284.split(';')
        .mapNotNull { part ->
            val i = part.indexOf(':')
            if (i <= 0) null else part.substring(0, i).trim().uppercase() to part.substring(i + 1).trim()
        }.toMap()

    val maker: String get() = fields["MFG"] ?: fields["MANUFACTURER"] ?: ""
    val model: String get() = fields["MDL"] ?: fields["MODEL"] ?: ""
    val commands: String get() = fields["CMD"] ?: fields["COMMAND SET"] ?: ""
}

class PrintCancelledException : RuntimeException("Print cancelled")

/** Lets the driver report how far it is and find out that the user gave up. */
interface JobControl {
    fun progress(page: Int, pageCount: Int, fraction: Float)
    val cancelled: Boolean

    fun checkCancelled() {
        if (cancelled) throw PrintCancelledException()
    }
}

/**
 * Everything the app needs to know to talk to one family of printers.
 * A new printer language is added by writing one of these and listing it in [Drivers].
 */
interface PrinterDriver {
    val id: String
    val name: String
    val papers: List<Paper>
    val supportsColor: Boolean

    /** True when the printer can save toner and change how dark it prints. */
    val hasTonerOptions: Boolean get() = false

    /**
     * Two-sided printing by hand: what the user does with the sheets after the first side, and
     * whether the stack then feeds last sheet first.
     */
    val flipSteps: List<String>

    /** Maintenance the printer can run when told to; empty if it has none we know how to start. */
    val careActions: List<CareAction> get() = emptyList()
    val secondSideReversed: Boolean

    /** How sure this driver is that it speaks the printer's language: 0 = no, higher = better. */
    fun match(device: DeviceInfo): Int

    fun rasterSpec(paper: Paper): RasterSpec

    /** Writes the whole job, in the printer's own language, to [out]. */
    fun print(pages: PageProvider, options: PrintOptions, out: OutputStream, control: JobControl)
}

object Papers {
    val A4 = Paper("a4", "A4", 210.0, 297.0)
    val LETTER = Paper("letter", "Letter", 215.9, 279.4)
    val LEGAL = Paper("legal", "Legal", 215.9, 355.6)
    val A5 = Paper("a5", "A5", 148.0, 210.0)
    val PHOTO_4X6 = Paper("4x6", "4 x 6 in photo", 101.6, 152.4)
}

object Drivers {
    val all: List<PrinterDriver> = listOf(HpXqxDriver, EpsonEscprDriver)

    fun byId(id: String): PrinterDriver? = all.firstOrNull { it.id == id }

    fun detect(device: DeviceInfo): PrinterDriver? =
        all.map { it to it.match(device) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
}
