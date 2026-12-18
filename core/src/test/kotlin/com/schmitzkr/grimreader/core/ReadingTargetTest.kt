package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.BookFile
import com.schmitzkr.grimreader.core.model.PageFormat
import com.schmitzkr.grimreader.core.model.ReadingTarget
import com.schmitzkr.grimreader.core.model.mayContinueReading
import com.schmitzkr.grimreader.core.model.readingTarget
import com.schmitzkr.grimreader.core.model.reads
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
    fun `Kindle formats open when nothing better is there`() {
        assertEquals(ReadingTarget.Ebook(10), book("AZW3").readingTarget)
        assertEquals(ReadingTarget.Ebook(10), book("MOBI").readingTarget)
        assertEquals(ReadingTarget.Ebook(11), book("AUDIOBOOK", "AZW3").readingTarget)
        assertEquals(ReadingTarget.Ebook(11), book("AZW3", "EPUB").readingTarget)
        assertEquals(ReadingTarget.Ebook(10), book("MOBI", "AZW3").readingTarget)
        assertEquals(ReadingTarget.Ebook(12), book("AUDIOBOOK", "MOBI", "AZW3").readingTarget)
    }

    @Test
    fun `a PDF comes before a Kindle file that is not the primary file`() {
        assertEquals(ReadingTarget.Ebook(10), book("MOBI", "PDF").readingTarget)
        assertEquals(ReadingTarget.Pages(PageFormat.PDF), book("PDF", "AZW3").readingTarget)
        assertEquals(ReadingTarget.Pages(PageFormat.PDF), book("PDF", "MOBI").readingTarget)
        assertEquals(ReadingTarget.Ebook(10), book("AZW3", "PDF").readingTarget)
    }

    @Test
    fun `a Kindle file beside an EPUB or FB2 is left to other apps`() {
        for (other in listOf("EPUB", "FB2")) {
            val both = book("AZW3", other)
            assertFalse(other, both.reads(both.files[0]))
            assertTrue(other, both.reads(both.files[1]))
        }
        val pdf = book("PDF", "MOBI", "AZW3")
        assertEquals(listOf(true, false, true), pdf.files.map { pdf.reads(it) })
        val alone = book("MOBI")
        assertTrue(alone.reads(alone.files[0]))
    }

    @Test
    fun `an EPUB without its files still opens`() {
        assertEquals(ReadingTarget.Ebook(null), Book(id = 1, primaryFileType = "EPUB").readingTarget)
    }

    @Test
    fun `a book with nothing to read here has no target`() {
        assertNull(book("AUDIOBOOK").readingTarget)
        assertNull(Book(id = 1).readingTarget)
    }

    @Test
    fun `continue is offered for what may open here`() {
        for (type in listOf("EPUB", "FB2", "AZW3", "MOBI", "PDF", "CBX", "AUDIOBOOK")) assertTrue(type, Book(id = 1, primaryFileType = type).mayContinueReading)
        for (type in listOf("KFX", null)) assertFalse("$type", Book(id = 1, primaryFileType = type).mayContinueReading)
    }
}
