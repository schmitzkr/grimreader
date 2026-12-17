package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.BookFile
import com.schmitzkr.grimreader.core.model.PageFormat
import com.schmitzkr.grimreader.core.model.ReadingTarget
import com.schmitzkr.grimreader.core.model.mayContinueReading
import com.schmitzkr.grimreader.core.model.readingTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTargetTest {
    /** A book whose first file is the primary one. */
    private fun book(vararg types: String) = Book(
        id = 1,
        primaryFileType = types.first(),
        files = types.mapIndexed { i, type -> BookFile(id = i + 10L, bookType = type, isPrimary = i == 0) },
    )

    @Test
    fun `each format opens in its own reader`() {
        assertEquals(ReadingTarget.Ebook(10), book("EPUB").readingTarget)
        assertEquals(ReadingTarget.Ebook(10), book("FB2").readingTarget)
        assertEquals(ReadingTarget.Pages(PageFormat.PDF), book("PDF").readingTarget)
        assertEquals(ReadingTarget.Pages(PageFormat.CBX), book("CBX").readingTarget)
    }

    @Test
    fun `an audiobook opens the ebook that comes with it`() {
        assertEquals(ReadingTarget.Ebook(11), book("AUDIOBOOK", "EPUB").readingTarget)
        assertEquals(ReadingTarget.Pages(PageFormat.PDF), book("AUDIOBOOK", "PDF").readingTarget)
    }

    @Test
    fun `an EPUB is preferred over the other formats`() {
        assertEquals(ReadingTarget.Ebook(11), book("PDF", "EPUB").readingTarget)
        assertEquals(ReadingTarget.Ebook(12), book("MOBI", "FB2", "EPUB").readingTarget)
    }

    @Test
    fun `the primary EPUB is preferred over another one`() {
        val files = listOf(BookFile(id = 1, bookType = "EPUB"), BookFile(id = 2, bookType = "EPUB", isPrimary = true))
        assertEquals(ReadingTarget.Ebook(2), Book(id = 1, primaryFileType = "EPUB", files = files).readingTarget)
    }

    @Test
    fun `an EPUB without its files still opens`() {
        assertEquals(ReadingTarget.Ebook(null), Book(id = 1, primaryFileType = "EPUB").readingTarget)
    }

    @Test
    fun `a book with nothing to read here has no target`() {
        assertNull(book("MOBI").readingTarget)
        assertNull(book("AUDIOBOOK").readingTarget)
        assertNull(book("AUDIOBOOK", "AZW3").readingTarget)
    }

    @Test
    fun `continue is offered for what may open here`() {
        for (type in listOf("EPUB", "FB2", "PDF", "CBX", "AUDIOBOOK")) assertTrue(type, Book(id = 1, primaryFileType = type).mayContinueReading)
        for (type in listOf("MOBI", "AZW3", null)) assertFalse("$type", Book(id = 1, primaryFileType = type).mayContinueReading)
    }
}
