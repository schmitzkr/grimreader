package com.schmitzkr.grimreader.reader

import androidx.compose.ui.unit.IntSize
import com.schmitzkr.grimreader.ui.reader.MAX_PAGE_PIXELS
import com.schmitzkr.grimreader.ui.reader.MAX_SPREAD_PAGE_PIXELS
import com.schmitzkr.grimreader.ui.reader.joinSpread
import com.schmitzkr.grimreader.ui.reader.spreadOtherSideLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpreadLayoutTest {
    @Test fun `two equal pages sit side by side`() {
        assertEquals(IntSize(1400, 1000), joinSpread(IntSize(700, 1000), IntSize(700, 1000)))
    }

    @Test fun `pages decoded at different scales are brought to the taller one's height`() {
        // The second page came in at half the scale of the first: same shape, so it ends as wide.
        assertEquals(IntSize(1400, 1000), joinSpread(IntSize(700, 1000), IntSize(350, 500)))
    }

    @Test fun `a page with no size leaves the other alone`() {
        assertEquals(IntSize(700, 1000), joinSpread(IntSize(700, 1000), IntSize.Zero))
        assertEquals(IntSize(700, 1000), joinSpread(IntSize(0, 0), IntSize(700, 1000)))
    }

    @Test fun `each page of a pair gets half a single page's pixels`() {
        assertEquals(MAX_PAGE_PIXELS / 2, MAX_SPREAD_PAGE_PIXELS)
        val w = 1280
        assertTrue(w.toLong() * spreadOtherSideLimit(w) <= MAX_SPREAD_PAGE_PIXELS)
        assertEquals(8192, spreadOtherSideLimit(100, maxSide = 8192))
    }
}
