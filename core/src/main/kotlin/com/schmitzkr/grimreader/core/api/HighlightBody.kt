package com.schmitzkr.grimreader.core.api

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The server refuses longer text and notes. */
const val MAX_HIGHLIGHT_TEXT = 5000
private const val MAX_CHAPTER_TITLE = 500

/**
 * A highlight as `POST /annotations` takes it. The position is the CFI; the
 * text is only for showing, so an over-long one is cut rather than refused.
 * Colour and style are left to the server's defaults. A [note] goes in the
 * same request, so a highlight is never saved without the note typed for it.
 */
fun highlightBody(
    bookId: Long,
    cfi: String,
    text: String,
    chapter: String?,
    note: String? = null,
): JsonObject = buildJsonObject {
    put("bookId", bookId)
    put("cfi", cfi)
    put("text", text.take(MAX_HIGHLIGHT_TEXT))
    chapter?.takeIf { it.isNotBlank() }?.let { put("chapterTitle", it.take(MAX_CHAPTER_TITLE)) }
    note?.trim()?.takeIf { it.isNotEmpty() }?.let { put("note", it.take(MAX_HIGHLIGHT_TEXT)) }
}

/** A note edit for `PUT /annotations/{id}`. Empty clears the note; the server ignores a missing one. */
fun highlightNoteBody(note: String): JsonObject = buildJsonObject {
    put("note", note.trim().take(MAX_HIGHLIGHT_TEXT))
}
