package com.schmitzkr.grimreader.reader

import com.schmitzkr.grimreader.ui.reader.decodeSide
import com.schmitzkr.grimreader.ui.reader.otherSideLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DecodeLimitsTest {
    @Test fun `a page never outgrows what Android will draw, however wide the screen`() {
        for (shown in listOf(720, 1080, 1440, 1600, 1840, 2560, 3200)) for (trim in listOf(false, true)) {
            val w = decodeSide(shown, trim)
            assertTrue("$w px wide", 4L * w * otherSideLimit(w) <= 100L * 1024 * 1024)
        }
    }

    @Test fun `a phone's width still allows the longest side`() {
        assertEquals(16384, otherSideLimit(1440))
        assertEquals(8192, otherSideLimit(1440, maxSide = 8192))
        assertEquals(9765, otherSideLimit(2560))
    }

    @Test fun `a page to be trimmed is decoded larger`() {
        assertEquals(1080, decodeSide(1080, trim = false))
        assertEquals(1350, decodeSide(1080, trim = true))
    }
}
