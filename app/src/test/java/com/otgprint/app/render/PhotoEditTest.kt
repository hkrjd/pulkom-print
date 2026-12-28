package com.otgprint.app.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoEditTest {
    private fun near(expected: List<Float>, actual: List<Float>, by: Float = 0.001f) {
        assertEquals(expected.size, actual.size)
        expected.indices.forEach { assertEquals("value $it of $actual", expected[it], actual[it], by) }
    }

    @Test
    fun rectangleStaysARectangle() {
        // Dragging the bottom right corner in keeps the top left where it is.
        near(listOf(0f, 0f, 0.6f, 0f, 0.6f, 0.7f, 0f, 0.7f), moveCorner(PhotoEdit.FULL, 2, -0.4f, -0.3f, false, null))
        // Dragging the top left corner past the bottom right stops at the smallest size.
        val tiny = moveCorner(PhotoEdit.FULL, 0, 2f, 2f, false, null)
        assertTrue(tiny[2] - tiny[0] > 0.05f && tiny[5] - tiny[1] > 0.05f)
    }

    @Test
    fun lockedShapeKeepsProportions() {
        val start = centredQuad(0.5f)
        near(listOf(0.25f, 0f, 0.75f, 0f, 0.75f, 1f, 0.25f, 1f), start)
        val q = moveCorner(start, 2, -0.1f, -0.9f, false, 0.5f)
        assertEquals(0.5f, (q[2] - q[0]) / (q[5] - q[1]), 0.001f)
        near(listOf(0.25f, 0f), q.take(2))
        // Dragging outwards never leaves the picture.
        assertTrue(moveCorner(start, 2, 1f, 1f, false, 0.5f).all { it in 0f..1f })
    }

    @Test
    fun freeCornerMovesAlone() {
        near(listOf(0f, 0f, 0.9f, 0.2f, 1f, 1f, 0f, 1f), moveCorner(PhotoEdit.FULL, 1, -0.1f, 0.2f, true, null))
    }

    @Test
    fun findsATiltedPageOnADarkTable() {
        val w = 120
        val h = 160
        val corners = listOf(30f to 20f, 100f to 35f, 90f to 140f, 15f to 120f)
        fun inside(x: Int, y: Int) = corners.indices.all { i ->
            val (ax, ay) = corners[i]
            val (bx, by) = corners[(i + 1) % 4]
            (bx - ax) * (y - ay) - (by - ay) * (x - ax) >= 0
        }
        val lum = IntArray(w * h) { if (inside(it % w, it / w)) 220 else 40 }
        // A few bright specks elsewhere must not win.
        lum[5 * w + 110] = 250
        val found = PageDetector.detect(lum, w, h)!!
        corners.forEachIndexed { i, (x, y) ->
            assertEquals(x / w, found[2 * i], 0.03f)
            assertEquals(y / h, found[2 * i + 1], 0.03f)
        }
    }

    @Test
    fun noPageWhenThePictureIsAllPaper() {
        assertNull(PageDetector.detect(IntArray(100 * 100) { if (it % 7 == 0) 60 else 230 }.also { a ->
            for (i in a.indices) if (i % 100 in 40..60 && i / 100 in 40..60) a[i] = 30
        }, 100, 100)?.takeIf { PageDetector.area(it) < 0.9f })
    }

    @Test
    fun photocopyLookTurnsPaperWhiteAndInkBlack() {
        val hist = IntArray(256)
        hist[30] = 800      // ink
        hist[190] = 9200    // greyish paper
        val (black, white) = Tone.levels(hist)
        val m = Tone.matrix(0f, black to white)
        fun out(v: Int) = (m[0] + m[1] + m[2]) * v + m[4]
        assertTrue(out(190) >= 255f)
        assertTrue(out(30) <= 5f)
    }
}
