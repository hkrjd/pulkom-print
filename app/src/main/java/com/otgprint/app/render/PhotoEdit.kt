package com.otgprint.app.render

/**
 * What the user did to a picture. [quad] is the part that is kept: four corners as x, y pairs
 * from the top left going clockwise, each 0..1 of the picture after [rotation] quarter turns.
 * With [free] the corners move on their own (to straighten a photographed page); otherwise
 * they stay a rectangle.
 */
data class PhotoEdit(
    val rotation: Int = 0,
    val quad: List<Float> = FULL,
    val free: Boolean = false,
    /** -1 (darkest) to 1 (lightest). */
    val brightness: Float = 0f,
    /** Black and white with the paper pushed to white, like a photocopy. */
    val document: Boolean = false,
) {
    companion object {
        val FULL = listOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
    }
}

/** The biggest centred rectangle of the given shape; [shape] is width / height, both as 0..1 of the picture. */
fun centredQuad(shape: Float): List<Float> {
    val w = if (shape >= 1f) 1f else shape
    val h = if (shape >= 1f) 1f / shape else 1f
    val l = (1f - w) / 2f
    val t = (1f - h) / 2f
    return listOf(l, t, l + w, t, l + w, t + h, l, t + h)
}

/**
 * Moves corner [i] of [q] by ([dx], [dy]). A rectangle keeps its opposite corner where it is,
 * and with [shape] (width / height in 0..1 units) also keeps its proportions.
 */
fun moveCorner(q: List<Float>, i: Int, dx: Float, dy: Float, free: Boolean, shape: Float?): List<Float> {
    val nx = (q[2 * i] + dx).coerceIn(0f, 1f)
    val ny = (q[2 * i + 1] + dy).coerceIn(0f, 1f)
    if (free) return q.toMutableList().also { it[2 * i] = nx; it[2 * i + 1] = ny }
    val o = (i + 2) % 4
    val ox = q[2 * o]
    val oy = q[2 * o + 1]
    val sx = if (i == 0 || i == 3) -1f else 1f
    val sy = if (i < 2) -1f else 1f
    var w = (sx * (nx - ox)).coerceAtLeast(MIN_SIDE)
    var h = (sy * (ny - oy)).coerceAtLeast(MIN_SIDE)
    if (shape != null) {
        val roomW = if (sx < 0) ox else 1f - ox
        val roomH = if (sy < 0) oy else 1f - oy
        h = w / shape
        if (h > roomH) { h = roomH; w = h * shape }
        if (w > roomW) { w = roomW; h = w / shape }
    }
    val x = ox + sx * w
    val y = oy + sy * h
    val l = minOf(x, ox); val r = maxOf(x, ox)
    val t = minOf(y, oy); val b = maxOf(y, oy)
    return listOf(l, t, r, t, r, b, l, b)
}

private const val MIN_SIDE = 0.08f

/** Finds a sheet of paper lying on something darker. Works on a small grey copy of the photo. */
object PageDetector {
    /** [lum] holds 0..255 per pixel, row by row. Returns the corners like [PhotoEdit.quad], or null if no page stands out. */
    fun detect(lum: IntArray, w: Int, h: Int): List<Float>? {
        val hist = IntArray(256)
        for (v in lum) hist[v]++
        val cut = otsu(hist, lum.size)
        // The largest bright patch is taken to be the paper.
        val seen = BooleanArray(lum.size)
        val queue = IntArray(lum.size)
        var best: IntArray? = null
        for (start in lum.indices) {
            if (seen[start] || lum[start] <= cut) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            seen[start] = true
            while (head < tail) {
                val p = queue[head++]
                val x = p % w
                if (x > 0) tail = visit(p - 1, lum, cut, seen, queue, tail)
                if (x < w - 1) tail = visit(p + 1, lum, cut, seen, queue, tail)
                if (p >= w) tail = visit(p - w, lum, cut, seen, queue, tail)
                if (p < lum.size - w) tail = visit(p + w, lum, cut, seen, queue, tail)
            }
            if (best == null || tail > best.size) best = queue.copyOf(tail)
        }
        val patch = best ?: return null
        if (patch.size < lum.size / 8) return null
        // Its corners are the points furthest along the two diagonals.
        var tl = patch[0]; var tr = patch[0]; var br = patch[0]; var bl = patch[0]
        for (p in patch) {
            val x = p % w
            val y = p / w
            if (x + y < tl % w + tl / w) tl = p
            if (x + y > br % w + br / w) br = p
            if (x - y > tr % w - tr / w) tr = p
            if (x - y < bl % w - bl / w) bl = p
        }
        val quad = listOf(tl, tr, br, bl).flatMap { listOf((it % w + 0.5f) / w, (it / w + 0.5f) / h) }
        // A "page" that is the whole photo means nothing darker surrounds it: no real find.
        val area = area(quad)
        return if (area < 0.15f || area > 0.97f) null else quad
    }

    private fun visit(p: Int, lum: IntArray, cut: Int, seen: BooleanArray, queue: IntArray, tail: Int): Int {
        if (seen[p] || lum[p] <= cut) return tail
        seen[p] = true
        queue[tail] = p
        return tail + 1
    }

    fun area(q: List<Float>): Float {
        var sum = 0f
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            sum += q[2 * i] * q[2 * j + 1] - q[2 * j] * q[2 * i + 1]
        }
        return kotlin.math.abs(sum) / 2f
    }

    /** The brightness that best splits the picture into a dark and a light group. */
    fun otsu(hist: IntArray, total: Int): Int {
        var sumAll = 0.0
        for (i in 0..255) sumAll += i.toDouble() * hist[i]
        var sumBack = 0.0
        var countBack = 0
        var best = 0.0
        var cut = 127
        for (i in 0..255) {
            countBack += hist[i]
            if (countBack == 0) continue
            val countFront = total - countBack
            if (countFront == 0) break
            sumBack += i.toDouble() * hist[i]
            val between = countBack.toDouble() * countFront * (sumBack / countBack - (sumAll - sumBack) / countFront).let { it * it }
            if (between > best) { best = between; cut = i }
        }
        return cut
    }
}

/** Brightness and the photocopy look, as a 4 x 5 colour matrix (rows R, G, B, A). */
object Tone {
    /** From a brightness histogram of the page: the levels to treat as black and as white paper. */
    fun levels(hist: IntArray): Pair<Int, Int> {
        val total = hist.sum().coerceAtLeast(1)
        fun at(share: Double): Int {
            var seen = 0
            for (i in 0..255) {
                seen += hist[i]
                if (seen >= total * share) return i
            }
            return 255
        }
        val black = at(0.03)
        // Most of a page is paper, so its middle brightness is the paper; a little under it goes white too.
        val white = (at(0.5) * 0.94).toInt()
        return black to white.coerceAtLeast(black + 40).coerceAtMost(255)
    }

    fun matrix(brightness: Float, levels: Pair<Int, Int>?): FloatArray {
        val shift = brightness * 90f
        if (levels == null) return floatArrayOf(
            1f, 0f, 0f, 0f, shift,
            0f, 1f, 0f, 0f, shift,
            0f, 0f, 1f, 0f, shift,
            0f, 0f, 0f, 1f, 0f,
        )
        val (black, white) = levels
        val k = 255f / (white - black)
        val off = -black * k + shift
        return floatArrayOf(
            0.299f * k, 0.587f * k, 0.114f * k, 0f, off,
            0.299f * k, 0.587f * k, 0.114f * k, 0f, off,
            0.299f * k, 0.587f * k, 0.114f * k, 0f, off,
            0f, 0f, 0f, 1f, 0f,
        )
    }
}
