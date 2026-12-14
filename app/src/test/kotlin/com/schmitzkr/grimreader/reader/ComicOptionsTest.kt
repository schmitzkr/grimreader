package com.schmitzkr.grimreader.reader

import com.schmitzkr.grimreader.data.ComicOption.RTL
import com.schmitzkr.grimreader.data.ComicOption.WEBTOON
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
        val o = resolveComicOptions(book = emptyMap(), series = mapOf(RTL to true))
        assertTrue(o[RTL])
        assertFalse(o[WEBTOON])
        assertTrue(o.perSeries)
    }

    @Test fun `a book's own value wins over its series`() {
        val o = resolveComicOptions(book = mapOf(RTL to false), series = mapOf(RTL to true, WEBTOON to true))
        assertFalse(o[RTL])
        assertTrue(o[WEBTOON]) // not set on the book: still the series'
        assertFalse(o.perSeries)
    }

    @Test fun `a book in a series opened for the first time keeps its options for the series`() {
        val o = resolveComicOptions(book = emptyMap(), series = emptyMap())
        assertTrue(o.perSeries)
        assertFalse(o[RTL])
    }

    @Test fun `a book in no series keeps its options to itself`() {
        val o = resolveComicOptions(book = mapOf(WEBTOON to true), series = null)
        assertTrue(o[WEBTOON])
        assertFalse(o.perSeries)
        assertFalse(resolveComicOptions(emptyMap(), null).perSeries)
    }
}
