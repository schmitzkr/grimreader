package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.model.ComicPageSize
import com.schmitzkr.grimreader.core.model.pageRatios
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicPageSizeTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun `server sizes become ratios by reading order`() {
        val sizes = json.decodeFromString<List<ComicPageSize>>(
            """[{"pageNumber":2,"width":800,"height":8000,"wide":false},{"pageNumber":1,"width":1600,"height":800,"wide":true}]""",
        )
        assertEquals(mapOf(0 to 2f, 1 to 0.1f), pageRatios(listOf(1, 2), sizes))
    }

    @Test fun `a page the server could not measure is left out`() {
        val sizes = listOf(ComicPageSize(1, 0, 0), ComicPageSize(2, 100, 200))
        assertEquals(mapOf(1 to 0.5f), pageRatios(listOf(1, 2, 3), sizes))
    }
}
