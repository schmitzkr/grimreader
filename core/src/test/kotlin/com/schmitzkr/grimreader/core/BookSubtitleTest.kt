package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.model.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookSubtitleTest {
    private fun shown(title: String, subtitle: String?, series: String? = null) =
        Book(id = 1, title = title, subtitle = subtitle, seriesName = series).displaySubtitle

    @Test
    fun `a subtitle that adds something is shown, trimmed`() {
        assertEquals("A Brief History", shown("Sapiens", " A Brief History "))
        assertEquals("A Novel", shown("", "A Novel"))
    }

    @Test
    fun `a missing or blank subtitle is not shown`() {
        assertNull(shown("Sapiens", null))
        assertNull(shown("Sapiens", "  "))
    }

    @Test
    fun `a subtitle the title or series already says is not shown`() {
        assertNull(shown("Sapiens", "sapiens"))
        assertNull(shown("Sapiens: A Brief History", "A Brief History"))
        assertNull(shown("The Final Empire", "Mistborn", series = "Mistborn"))
    }
}
