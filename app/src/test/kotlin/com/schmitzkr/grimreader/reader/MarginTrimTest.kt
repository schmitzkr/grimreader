package com.schmitzkr.grimreader.reader

import com.schmitzkr.grimreader.ui.reader.MarginTrim
import com.schmitzkr.grimreader.ui.reader.PixelLines
import com.schmitzkr.grimreader.ui.reader.TrimBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MarginTrimTest {
    private class Image(override val width: Int, override val height: Int, fill: Int) : PixelLines {
        val px = IntArray(width * height) { fill }
        operator fun set(x: Int, y: Int, c: Int) { px[y * width + x] = c }
        fun rect(l: Int, t: Int, r: Int, b: Int, c: Int) { for (y in t until b) for (x in l until r) this[x, y] = c }
        override fun row(y: Int, into: IntArray) { System.arraycopy(px, y * width, into, 0, width) }
        override fun column(x: Int, into: IntArray) { for (y in 0 until height) into[y] = px[y * width + x] }
    }

    private val white = 0xFFFFFFFF.toInt()
    private val paper = 0xFFF0EBD7.toInt() // a yellowed scan
    private val black = 0xFF000000.toInt()
    private val art = 0xFF3366AA.toInt()
    private val sky = 0xFF88BBEE.toInt()

    @Test fun `a white margin is cut down to the art`() {
        val img = Image(100, 150, white).apply { rect(10, 12, 92, 140, art) }
        assertEquals(TrimBounds(10, 12, 92, 140), MarginTrim.bounds(img))
    }

    @Test fun `a black frame and yellowed paper both count as border`() {
        val framed = Image(100, 100, black).apply { rect(5, 5, 95, 95, art) }
        assertEquals(TrimBounds(5, 5, 95, 95), MarginTrim.bounds(framed))
        val scan = Image(100, 100, paper).apply { rect(8, 8, 90, 90, art) }
        assertEquals(TrimBounds(8, 8, 90, 90), MarginTrim.bounds(scan))
    }

    @Test fun `scan specks in the margin do not stop the trim`() {
        val img = Image(200, 200, white).apply {
            rect(20, 20, 180, 180, art)
            this[3, 50] = black // one speck in the left margin column
            this[100, 5] = black
        }
        assertEquals(TrimBounds(20, 20, 180, 180), MarginTrim.bounds(img))
    }

    @Test fun `art that runs to the edge is left whole`() {
        assertNull(MarginTrim.bounds(Image(100, 100, art)))
    }

    @Test fun `a coloured border is never taken for a margin`() {
        val img = Image(100, 100, sky).apply { rect(10, 10, 90, 90, art) }
        assertNull(MarginTrim.bounds(img))
    }

    @Test fun `no side loses more than a fifth of the page`() {
        val img = Image(100, 100, white).apply { rect(45, 45, 55, 55, art) }
        assertEquals(TrimBounds(20, 20, 80, 80), MarginTrim.bounds(img))
    }

    @Test fun `a trim too small to matter is skipped`() {
        val img = Image(400, 400, white).apply { rect(1, 1, 399, 399, art) }
        assertNull(MarginTrim.bounds(img))
    }

    @Test fun `art bleeding off one edge still loses the margins on the others`() {
        // White margin top, left and right; the art runs off the bottom edge.
        val img = Image(100, 100, white).apply { rect(10, 15, 90, 100, art) }
        assertEquals(TrimBounds(10, 15, 90, 100), MarginTrim.bounds(img))
    }

    @Test fun `a plain line is cut but one crossing the art is not`() {
        // Art reaches the left edge in the middle rows only: the left side's corners are
        // white, but no column is plain all the way down, so nothing comes off the left.
        val img = Image(100, 100, white).apply { rect(0, 30, 90, 70, art) }
        assertEquals(TrimBounds(0, 20, 90, 80), MarginTrim.bounds(img))
    }

    @Test fun `in a strip only the sides are trimmed`() {
        val img = Image(100, 200, white).apply { rect(10, 30, 90, 170, art) }
        assertEquals(TrimBounds(10, 0, 90, 200), MarginTrim.bounds(img, sidesOnly = true))
    }
}
