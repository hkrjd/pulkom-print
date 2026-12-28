package com.otgprint.app.render

/**
 * One side of one sheet: the document pages on it, in reading order. No pages means the side
 * is left blank. [turned] prints the whole side upside down.
 */
data class Side(val pages: List<Int>, val turned: Boolean = false)

/**
 * What goes down the cable. [second] is only there for two-sided jobs: the user turns the
 * printed sheets over by hand between [first] and [second].
 */
class JobPlan(val first: List<Side>, val second: List<Side>?) {
    /** Sheets of paper one copy uses. */
    val sheets: Int get() = first.size
}

/**
 * Lays [pages] out on sheets, [perSheet] to a side.
 *
 * For two-sided printing the fronts go first, in order. The backs follow after the user has put
 * the stack back in; [reverseSecond] is for printers where the stack then feeds last sheet first.
 * A sheet with nothing for its back still has to pass through the printer so the rest stay in
 * step, unless it is the very last one to feed.
 */
fun planJob(pages: List<Int>, perSheet: Int, twoSided: Boolean, reverseSecond: Boolean, turnSecond: Boolean): JobPlan {
    val sides = pages.chunked(perSheet.coerceAtLeast(1))
    if (!twoSided || sides.size < 2) return JobPlan(sides.map { Side(it) }, null)
    val fronts = sides.filterIndexed { i, _ -> i % 2 == 0 }.map { Side(it) }
    // Two pages share a sheet sideways, so its back must be turned to read like a book.
    val turned = (perSheet == 2) != turnSecond
    var backs = fronts.indices.map { k -> Side(sides.getOrNull(2 * k + 1).orEmpty(), turned) }
    if (reverseSecond) backs = backs.reversed()
    if (backs.last().pages.isEmpty()) backs = backs.dropLast(1)
    return JobPlan(fronts, backs)
}
