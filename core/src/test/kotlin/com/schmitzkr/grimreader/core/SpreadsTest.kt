package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.comic.Spread
import com.schmitzkr.grimreader.core.comic.indexOfPage
import com.schmitzkr.grimreader.core.comic.pairPages
import com.schmitzkr.grimreader.core.comic.singlePages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpreadsTest {
    @Test fun `the cover shows alone and the rest go in pairs`() {
        assertEquals(
            listOf(Spread(0), Spread(1, 2), Spread(3, 4)),
            pairPages(5, emptyMap()),
        )
    }

    @Test fun `without the cover alone pairing starts at the first page`() {
        assertEquals(listOf(Spread(0, 1), Spread(2, 3), Spread(4)), pairPages(5, emptyMap(), coverAlone = false))
    }

    @Test fun `a wide page shows alone and the page before it keeps no partner`() {
        // Pages 1 and 2 pair; page 3 would pair with the wide page 4, so it shows alone.
        val ratios = mapOf(4 to 1.5f)
        assertEquals(
            listOf(Spread(0), Spread(1, 2), Spread(3), Spread(4), Spread(5, 6)),
            pairPages(7, ratios),
        )
    }

    @Test fun `a wide cover is alone either way`() {
        assertEquals(listOf(Spread(0), Spread(1, 2)), pairPages(3, mapOf(0 to 1.4f), coverAlone = false))
    }

    @Test fun `unknown ratios count as portrait pages`() {
        assertEquals(listOf(Spread(0), Spread(1, 2)), pairPages(3, mapOf(1 to 0.7f)))
    }

    @Test fun `empty and one-page books`() {
        assertEquals(emptyList<Spread>(), pairPages(0, emptyMap()))
        assertEquals(listOf(Spread(0)), pairPages(1, emptyMap(), coverAlone = false))
    }

    @Test fun `every page is shown exactly once in order`() {
        val ratios = mapOf(2 to 1.6f, 3 to 1.6f, 9 to 2f, 10 to 0.5f)
        for (cover in listOf(true, false)) {
            val pages = pairPages(14, ratios, cover).flatMap { listOfNotNull(it.first, it.second) }
            assertEquals((0 until 14).toList(), pages)
        }
    }

    @Test fun `a page is found in the spread that shows it`() {
        val spreads = pairPages(8, mapOf(5 to 1.5f))
        // [0] [1,2] [3,4] [5] [6,7]
        assertEquals(0, spreads.indexOfPage(0))
        assertEquals(1, spreads.indexOfPage(2))
        assertEquals(2, spreads.indexOfPage(3))
        assertEquals(3, spreads.indexOfPage(5))
        assertEquals(4, spreads.indexOfPage(7))
        for (p in 0 until 8) assertTrue(p in spreads[spreads.indexOfPage(p)])
    }

    @Test fun `pages out of range go to the nearest end`() {
        val spreads = pairPages(4, emptyMap())
        assertEquals(0, spreads.indexOfPage(-3))
        assertEquals(spreads.lastIndex, spreads.indexOfPage(99))
        assertEquals(0, emptyList<Spread>().indexOfPage(5))
    }

    @Test fun `the last page of a spread is the furthest read`() {
        assertEquals(4, Spread(3, 4).last)
        assertEquals(3, Spread(3).last)
        assertEquals(singlePages(3), listOf(Spread(0), Spread(1), Spread(2)))
    }
}
