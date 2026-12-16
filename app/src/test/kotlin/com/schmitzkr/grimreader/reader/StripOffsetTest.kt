package com.schmitzkr.grimreader.reader

import com.schmitzkr.grimreader.ui.reader.stripOffsetAfterResize
import org.junit.Assert.assertEquals
import org.junit.Test

class StripOffsetTest {
    @Test fun `a page scrolled up to keeps its bottom edge still as it loads`() {
        // 300 px of the 2000 px stand-in on screen; the page is really 12000 px tall.
        assertEquals(11700, stripOffsetAfterResize(1700, 2000, 12000, sized = false, fromBelow = true))
    }

    @Test fun `one shorter than its part on screen lets the page above show`() {
        assertEquals(-500, stripOffsetAfterResize(500, 2000, 1000, sized = false, fromBelow = true))
    }

    @Test fun `a page scrolled down into keeps its top still, so none of it is skipped`() {
        assertEquals(400, stripOffsetAfterResize(400, 2000, 12000, sized = false, fromBelow = false))
    }

    @Test fun `a page whose top is on screen stays put`() {
        assertEquals(0, stripOffsetAfterResize(0, 2000, 12000, sized = false, fromBelow = true))
    }

    @Test fun `trimming a page keeps the same part of it in view`() {
        assertEquals(6000, stripOffsetAfterResize(5000, 10000, 12000, sized = true, fromBelow = true))
        assertEquals(6000, stripOffsetAfterResize(5000, 10000, 12000, sized = true, fromBelow = false))
    }
}
