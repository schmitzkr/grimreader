package com.schmitzkr.grimreader.reader

import com.schmitzkr.grimreader.data.ComicFit
import com.schmitzkr.grimreader.data.ComicOptionLevel
import com.schmitzkr.grimreader.data.ComicPages
import com.schmitzkr.grimreader.data.comicSeriesKey
import com.schmitzkr.grimreader.data.resolveComicOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicOptionsTest {
    @Test fun `a series is its trimmed, case-insensitive name within its library`() {
        assertEquals(comicSeriesKey(3, "One Piece"), comicSeriesKey(3, "  one piece "))
        assertTrue(comicSeriesKey(3, "One Piece") != comicSeriesKey(4, "One Piece"))
        assertNull(comicSeriesKey(3, "   "))
        assertNull(comicSeriesKey(3, null))
    }

    @Test fun `a book with nothing of its own follows its series`() {
        val o = resolveComicOptions(book = ComicOptionLevel(), series = ComicOptionLevel(rtl = true, fit = ComicFit.WIDTH))
        assertTrue(o.rtl)
        assertFalse(o.webtoon)
        assertEquals(ComicFit.WIDTH, o.fit)
        assertTrue(o.perSeries)
    }

    @Test fun `a book's own value wins over its series`() {
        val o = resolveComicOptions(
            book = ComicOptionLevel(rtl = false, fit = ComicFit.HEIGHT),
            series = ComicOptionLevel(rtl = true, webtoon = true, fit = ComicFit.WIDTH),
        )
        assertFalse(o.rtl)
        assertEquals(ComicFit.HEIGHT, o.fit)
        assertTrue(o.webtoon) // not set on the book: still the series'
        assertFalse(o.perSeries)
    }

    @Test fun `a book in a series opened for the first time keeps its options for the series`() {
        val o = resolveComicOptions(book = ComicOptionLevel(), series = ComicOptionLevel())
        assertTrue(o.perSeries)
        assertFalse(o.rtl)
        assertEquals(ComicFit.SCREEN, o.fit)
    }

    @Test fun `a book in no series keeps its options to itself`() {
        val o = resolveComicOptions(book = ComicOptionLevel(webtoon = true), series = null)
        assertTrue(o.webtoon)
        assertFalse(o.perSeries)
        assertFalse(resolveComicOptions(ComicOptionLevel(), null).perSeries)
    }

    @Test fun `margin trim is off unless the book or its series turns it on`() {
        assertFalse(resolveComicOptions(ComicOptionLevel(), ComicOptionLevel()).trim)
        assertTrue(resolveComicOptions(ComicOptionLevel(), ComicOptionLevel(trim = true)).trim)
        assertFalse(resolveComicOptions(ComicOptionLevel(trim = false), ComicOptionLevel(trim = true)).trim)
    }

    @Test fun `pages a screen and cover alone default to one page and a lone cover`() {
        val o = resolveComicOptions(ComicOptionLevel(), null)
        assertEquals(ComicPages.ONE, o.pages)
        assertTrue(o.coverAlone)
    }

    @Test fun `pages a screen and cover alone follow the series unless the book sets them`() {
        val series = ComicOptionLevel(pages = ComicPages.AUTO, coverAlone = false)
        assertEquals(ComicPages.AUTO, resolveComicOptions(ComicOptionLevel(), series).pages)
        assertFalse(resolveComicOptions(ComicOptionLevel(), series).coverAlone)
        val own = resolveComicOptions(ComicOptionLevel(pages = ComicPages.TWO), series)
        assertEquals(ComicPages.TWO, own.pages)
        // A book with an option of its own no longer counts as following its series.
        assertFalse(own.perSeries)
    }
}
