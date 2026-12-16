package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.PageProgress
import com.schmitzkr.grimreader.core.series.canContinue
import com.schmitzkr.grimreader.core.series.seriesNeighbours
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesNeighboursTest {
    private fun vol(id: Long, n: Double?, type: String = "CBX", series: String = "Saga", library: Long = 1) =
        Book(id, "Vol $n", seriesName = series, seriesNumber = n, libraryId = library, primaryFileType = type)

    private val series = listOf(vol(1, 1.0), vol(2, 2.0), vol(3, 3.0), vol(4, 4.0))

    @Test fun `the nearest numbers either side are previous and next`() {
        val n = seriesNeighbours(series[1], series)
        assertEquals(1L, n.previous?.id)
        assertEquals(3L, n.next?.id)
    }

    @Test fun `the first and last volumes have one side only`() {
        assertNull(seriesNeighbours(series[0], series).previous)
        assertNull(seriesNeighbours(series[3], series).next)
    }

    @Test fun `the order follows series numbers, not the order the server lists them in`() {
        val shuffled = listOf(vol(4, 4.0), vol(1, 1.0), vol(3, 3.0), vol(2, 2.0))
        assertEquals(3L, seriesNeighbours(vol(2, 2.0), shuffled).next?.id)
        val withHalf = series + vol(9, 2.5)
        assertEquals(9L, seriesNeighbours(series[1], withHalf).next?.id)
    }

    @Test fun `an unnumbered book has no neighbours and is never one`() {
        val n = seriesNeighbours(vol(9, null), series)
        assertNull(n.previous)
        assertNull(n.next)
        val withExtra = series + vol(8, null)
        assertEquals(3L, seriesNeighbours(series[1], withExtra).next?.id)
    }

    @Test fun `a neighbour that is not a comic stops the way, it is not skipped`() {
        val mixed = listOf(vol(1, 1.0), vol(2, 2.0), vol(3, 3.0, type = "EPUB"), vol(4, 4.0))
        assertNull(seriesNeighbours(mixed[1], mixed).next)
        assertNull(seriesNeighbours(mixed[3], mixed).previous)
    }

    @Test fun `of two editions at one number the comic is offered`() {
        val editions = series + vol(7, 3.0, type = "EPUB") + vol(6, 3.0)
        assertEquals(3L, seriesNeighbours(series[1], editions).next?.id) // lowest id of the comics
        val epubFirst = listOf(vol(2, 2.0), vol(5, 3.0, type = "EPUB"), vol(6, 3.0))
        assertEquals(6L, seriesNeighbours(epubFirst[0], epubFirst).next?.id)
    }

    @Test fun `another edition of the current volume is neither neighbour`() {
        val editions = series + vol(5, 2.0)
        val n = seriesNeighbours(series[1], editions)
        assertEquals(1L, n.previous?.id)
        assertEquals(3L, n.next?.id)
    }

    @Test fun `a series of the same name in another library is left out`() {
        val elsewhere = listOf(vol(2, 2.0), vol(10, 3.0, library = 2))
        assertNull(seriesNeighbours(elsewhere[0], elsewhere).next)
    }

    @Test fun `series names match whatever their case and spacing`() {
        val books = listOf(vol(2, 2.0, series = "Saga"), vol(3, 3.0, series = "  saga "))
        assertEquals(3L, seriesNeighbours(books[0], books).next?.id)
        assertNull(seriesNeighbours(vol(2, 2.0, series = " "), books).next)
    }

    @Test fun `continue is offered only for a book read part of the way`() {
        assertTrue(canContinue(PageProgress(page = 12, percentage = 40.0)))
        assertFalse(canContinue(null)) // never opened
        assertFalse(canContinue(PageProgress(page = 1, percentage = 2.0))) // still on the first page
        assertFalse(canContinue(PageProgress(page = 30, percentage = 100.0))) // finished
    }
}
