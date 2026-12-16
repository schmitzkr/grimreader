package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.api.MAX_HIGHLIGHT_TEXT
import com.schmitzkr.grimreader.core.api.highlightBody
import com.schmitzkr.grimreader.core.api.highlightNoteBody
import com.schmitzkr.grimreader.core.model.Highlight
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HighlightTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `parses what the server sends`() {
        val h = json.decodeFromString(
            Highlight.serializer(),
            """{"id":7,"userId":1,"bookId":3,"cfi":"epubcfi(/6/4!/4/2,/1:0,/1:5)","text":"Hello",
                "color":"#00FF00","style":"highlight","note":"why","chapterTitle":"One",
                "createdAt":"2026-12-16T10:00:00","updatedAt":"2026-12-16T10:00:00"}""",
        )
        assertEquals(7L, h.id)
        assertEquals("Hello", h.text)
        assertEquals("why", h.note)
        assertEquals("#00FF00", h.displayColor)
    }

    @Test
    fun `a missing or malformed colour falls back to yellow`() {
        assertEquals("#FFFF00", Highlight(id = 1, bookId = 1).displayColor)
        assertEquals("#FFFF00", Highlight(id = 1, bookId = 1, color = "url(x)").displayColor)
    }

    @Test
    fun `the body stays inside the server's limits`() {
        val body = highlightBody(3, "epubcfi(/6/4)", "x".repeat(6000), "c".repeat(600))
        assertEquals("3", body.getValue("bookId").jsonPrimitive.content)
        assertEquals(MAX_HIGHLIGHT_TEXT, body.getValue("text").jsonPrimitive.content.length)
        assertEquals(500, body.getValue("chapterTitle").jsonPrimitive.content.length)
        assertFalse("chapterTitle" in highlightBody(3, "epubcfi(/6/4)", "x", " "))
    }

    @Test
    fun `a note goes with the new highlight, and a blank one is left out`() {
        fun body(note: String?) = highlightBody(3, "epubcfi(/6/4)", "x", null, note)
        assertEquals("why", body(" why ").getValue("note").jsonPrimitive.content)
        assertEquals(MAX_HIGHLIGHT_TEXT, body("n".repeat(6000)).getValue("note").jsonPrimitive.content.length)
        assertFalse("note" in body("  "))
        assertFalse("note" in body(null))
    }

    @Test
    fun `an emptied note is sent as empty, which clears it`() {
        assertEquals("", highlightNoteBody("  ").getValue("note").jsonPrimitive.content)
    }
}
