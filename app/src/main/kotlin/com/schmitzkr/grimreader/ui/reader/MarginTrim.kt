package com.schmitzkr.grimreader.ui.reader

import android.graphics.Bitmap
import coil3.size.Size
import coil3.transform.Transformation
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One row or column of an image at a time, as ARGB ints; kept apart from Bitmap so the maths is testable. */
interface PixelLines {
    val width: Int
    val height: Int
    /** Fills `into[0 until width]` with row [y]. */
    fun row(y: Int, into: IntArray)
    /** Fills `into[0 until height]` with column [x]. */
    fun column(x: Int, into: IntArray)
}

/** The part of an image to keep; [right] and [bottom] are exclusive. */
data class TrimBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/**
 * Finds the plain border around a scanned or exported comic page so it can
 * be cut away and the art fill more of the screen.
 *
 * Deliberately cautious, since cutting into art is far worse than leaving a
 * margin. Each side is judged alone, so a page whose art bleeds off one
 * edge still loses the margin on the others: a side's border colour comes
 * from its own two corners, which must agree and be near white or near
 * black (paper, or a black frame); a line counts as border while almost
 * all of it (all but [NOISE] of its pixels, for scan specks) is within
 * [TOLERANCE] of that colour; and no side loses more than [MAX_SIDE] of
 * the page. Art running to an edge gives that side no plain corners, and
 * a line is only ever cut when it is plain all the way across.
 */
object MarginTrim {
    /** Largest per-channel difference from the border colour still counted as border. */
    const val TOLERANCE = 40
    /** Share of a line allowed to differ before it stops counting as border. */
    const val NOISE = 0.01f
    /** Most of the page any one side may lose. */
    const val MAX_SIDE = 0.2f
    /** Trims smaller than this share of the page are not worth a new bitmap. */
    const val MIN_TRIM = 0.01f

    /** With [sidesOnly], only the left and right margins are looked at (a webtoon strip's top and bottom space is the artist's). */
    fun bounds(px: PixelLines, sidesOnly: Boolean = false): TrimBounds? {
        val w = px.width
        val h = px.height
        if (w < 16 || h < 16) return null
        val rowBuf = IntArray(w)
        val colBuf = IntArray(h)
        px.row(0, rowBuf)
        val tl = rowBuf[0]
        val tr = rowBuf[w - 1]
        px.row(h - 1, rowBuf)
        val bl = rowBuf[0]
        val br = rowBuf[w - 1]

        val maxX = (w * MAX_SIDE).toInt()
        val maxY = if (sidesOnly) 0 else (h * MAX_SIDE).toInt()
        var top = 0
        sideColour(tl, tr)?.let { bg -> while (top < maxY && px.row(top, rowBuf).let { blank(rowBuf, w, bg) }) top++ }
        var bottom = h
        sideColour(bl, br)?.let { bg -> while (h - bottom < maxY && px.row(bottom - 1, rowBuf).let { blank(rowBuf, w, bg) }) bottom-- }
        var left = 0
        sideColour(tl, bl)?.let { bg -> while (left < maxX && px.column(left, colBuf).let { blank(colBuf, h, bg) }) left++ }
        var right = w
        sideColour(tr, br)?.let { bg -> while (w - right < maxX && px.column(right - 1, colBuf).let { blank(colBuf, h, bg) }) right-- }

        val trimmedX = left + (w - right)
        val trimmedY = top + (h - bottom)
        if (trimmedX < w * MIN_TRIM && trimmedY < h * MIN_TRIM) return null
        return TrimBounds(left, top, right, bottom)
    }

    /** A side's border colour: its two corners, when they agree on a near-white or near-black one. */
    private fun sideColour(a: Int, b: Int): Int? =
        if (plain(a) && plain(b) && close(a, b)) average(a, b) else null

    private fun blank(line: IntArray, length: Int, bg: Int): Boolean {
        val allowed = (length * NOISE).toInt()
        var off = 0
        for (i in 0 until length) {
            if (!close(line[i], bg) && ++off > allowed) return false
        }
        return true
    }

    /** Near white or near black, and close to grey: paper or a black frame, not a coloured sky. */
    private fun plain(c: Int): Boolean {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        val hi = max(r, max(g, b))
        val lo = min(r, min(g, b))
        return hi - lo <= 40 && (lo >= 200 || hi <= 55)
    }

    private fun close(a: Int, b: Int): Boolean =
        abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) <= TOLERANCE &&
            abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) <= TOLERANCE &&
            abs((a and 0xFF) - (b and 0xFF)) <= TOLERANCE

    private fun average(a: Int, b: Int): Int {
        val r = (((a shr 16) and 0xFF) + ((b shr 16) and 0xFF)) / 2
        val g = (((a shr 8) and 0xFF) + ((b shr 8) and 0xFF)) / 2
        val bl = ((a and 0xFF) + (b and 0xFF)) / 2
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }
}

/** Cuts a comic page's plain border away as Coil decodes it, so the result is cached per page. */
class TrimMarginsTransformation private constructor(private val sidesOnly: Boolean) : Transformation() {
    override val cacheKey: String = if (sidesOnly) "trim-margins-sides-v1" else "trim-margins-v1"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        // getPixels cannot read a hardware bitmap.
        val src = if (input.config == Bitmap.Config.HARDWARE) input.copy(Bitmap.Config.ARGB_8888, false) else input
        val b = MarginTrim.bounds(BitmapLines(src), sidesOnly) ?: return src
        return Bitmap.createBitmap(src, b.left, b.top, b.width, b.height)
    }

    companion object {
        /** Every side, for a page shown on its own. */
        val All = TrimMarginsTransformation(sidesOnly = false)
        /** Left and right only, for a page in a webtoon strip. */
        val Sides = TrimMarginsTransformation(sidesOnly = true)
    }
}

private class BitmapLines(private val bitmap: Bitmap) : PixelLines {
    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height
    override fun row(y: Int, into: IntArray) = bitmap.getPixels(into, 0, width, 0, y, width, 1)
    override fun column(x: Int, into: IntArray) = bitmap.getPixels(into, 0, 1, x, 0, 1, height)
}
