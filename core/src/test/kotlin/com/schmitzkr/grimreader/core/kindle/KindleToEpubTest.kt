package com.schmitzkr.grimreader.core.kindle

import com.schmitzkr.grimreader.core.kindle.KindleBookBuilder.Companion.bytes
import com.schmitzkr.grimreader.core.kindle.KindleBookBuilder.Companion.int
import com.schmitzkr.grimreader.core.kindle.KindleBookBuilder.Companion.join
import com.schmitzkr.grimreader.core.kindle.KindleBookBuilder.Companion.short
import com.schmitzkr.grimreader.core.kindle.KindleBookException.Reason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipFile

class KindleToEpubTest {
    @get:Rule val folder = TemporaryFolder()

    private val open = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title></head><body>"
    private val close = "</body></html>"
    private val jpeg = bytes(0xff, 0xd8, 0xff, 0xe0) + ByteArray(20)

    private fun book(build: KindleBookBuilder.() -> Unit): File =
        folder.newFile().also { KindleBookBuilder().apply(build).write(it) }

    private fun convert(file: File, maxText: Long = KindleToEpub.MAX_TEXT_BYTES): Map<String, ByteArray> {
        val out = folder.newFile()
        KindleToEpub.convert(file, out, maxText)
        return ZipFile(out).use { zip -> zip.entries().asSequence().associate { it.name to zip.getInputStream(it).readBytes() } }
    }

    private fun convert(build: KindleBookBuilder.() -> Unit) = convert(book(build))
    private fun Map<String, ByteArray>.text(name: String) = String(getValue("OEBPS/$name"))
    private fun reason(file: File) = assertThrows(KindleBookException::class.java) { convert(file) }.reason

    @Test
    fun `sections are put together in order, with their details`() {
        val epub = convert {
            section(open, close, "<p>One</p>", "<p>and more</p>")
            section(open, close, "<p>Two é</p>")
        }
        assertEquals("mimetype", epub.keys.first())
        assertTrue(epub.text("text/s0001.xhtml").endsWith("<body><p>One</p><p>and more</p></body></html>"))
        assertTrue(epub.text("text/s0002.xhtml").contains("<p>Two é</p>"))
        val opf = epub.text("content.opf")
        assertTrue(opf.contains("<dc:title>A &amp; B</dc:title>"))
        assertTrue(opf.contains("<dc:creator>Ann Writer</dc:creator>"))
        assertTrue(opf.contains("<itemref idref=\"s0\"/>\n<itemref idref=\"s1\"/>"))
    }

    @Test
    fun `an empty section keeps its number, so places after it stay right`() {
        val epub = convert {
            section(open, close, "<p>One</p>")
            section(open, close)
            section(open, close, "<p>Three</p>")
        }
        assertTrue(epub.text("content.opf").contains("<itemref idref=\"s0\"/>\n<itemref idref=\"s1\" linear=\"no\"/>\n<itemref idref=\"s2\"/>"))
    }

    @Test
    fun `links go to the element they point at`() {
        val epub = convert {
            section(open, close, "<p><a href=\"kindle:pos:fid:0001:off:0000000000\">a</a><a href=\"kindle:pos:fid:0001:off:000000000F\">b</a><a href=\"kindle:pos:fid:0009:off:0000000000\">c</a></p>")
            section(open, close, "<h1 id=\"x\">H</h1><p class=\"q\">P</p>")
        }
        val links = epub.text("text/s0001.xhtml")
        assertTrue(links, links.contains("href=\"s0002.xhtml#x\">a"))
        // Byte 15 is inside </h1>, so the next element is the one meant; it gets an id of its own.
        assertTrue(links, links.contains("href=\"s0002.xhtml#gr-place-1\">b"))
        assertTrue(links, links.contains("href=\"#\">c"))
        assertTrue(epub.text("text/s0002.xhtml").contains("<p id=\"gr-place-1\" class=\"q\">P</p>"))
    }

    @Test
    fun `a link after letters of several bytes still lands right`() {
        val before = "<p>ééé</p>"
        val epub = convert {
            section(open, close, "<a href=\"kindle:pos:fid:0001:off:${before.toByteArray().size.toString(32).padStart(10, '0')}\">a</a>")
            section(open, close, "$before<p>here</p>")
        }
        assertTrue(epub.text("text/s0002.xhtml").contains("<p>ééé</p><p id=\"gr-place-1\">here</p>"))
    }

    @Test
    fun `the contents keep their levels`() {
        val epub = convert {
            section(open, close, "<h1 id=\"a\">A</h1><h2 id=\"b\">B</h2>")
            contents = listOf(
                KindleBookBuilder.Contents("Part &amp; one", 0, 0),
                KindleBookBuilder.Contents("Chapter", 0, 17, parent = 0),
                KindleBookBuilder.Contents("Part two", 0, 0),
            )
        }
        val nav = epub.text("nav.xhtml").replace("\n", "")
        assertTrue(nav, nav.contains("<li><a href=\"text/s0001.xhtml#a\">Part &amp; one</a><ol><li><a href=\"text/s0001.xhtml#b\">Chapter</a></li></ol></li><li><a href=\"text/s0001.xhtml#a\">Part two</a></li>"))
    }

    @Test
    fun `images, style sheets and the cover are written once and linked`() {
        val image = "<img src=\"kindle:embed:0001?mime=image/jpg\"/>"
        val epub = convert {
            section(open.replace("</head>", "<link rel=\"stylesheet\" href=\"kindle:flow:0001?mime=text/css\"/></head>"), close, image + image + "<img src=\"kindle:embed:0002?mime=image/jpg\"/>")
            parts = listOf("p { background: url(kindle:embed:0001?mime=image/jpg) }")
            resources = listOf(jpeg)
            extras = extras + (201 to int(0))
        }
        val page = epub.text("text/s0001.xhtml")
        assertEquals(2, Regex("src=\"\\.\\./images/r00001\\.jpg\"").findAll(page).count())
        assertTrue("a missing image is left out", page.contains("<img src=\"\"/>"))
        assertTrue(page.contains("href=\"../parts/p00001.css\""))
        assertEquals("p { background: url(../images/r00001.jpg) }", epub.text("parts/p00001.css"))
        assertArrayEquals(jpeg, epub["OEBPS/images/r00001.jpg"])
        assertTrue(epub.text("content.opf").contains("media-type=\"image/jpeg\" properties=\"cover-image\""))
    }

    @Test
    fun `a drawing that holds a picture goes into the page`() {
        val epub = convert {
            section(open, close, "<img alt=\"x\" src=\"kindle:flow:0001?mime=image/svg+xml\"/><img src=\"kindle:flow:0002?mime=image/svg+xml\"/>")
            parts = listOf(
                "<?xml version=\"1.0\"?><svg xmlns=\"http://www.w3.org/2000/svg\"><image href=\"kindle:embed:0001?mime=image/jpg\"/></svg>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><path/></svg>",
            )
            resources = listOf(jpeg)
        }
        assertTrue(epub.text("text/s0001.xhtml").contains("<body><svg aria-label=\"x\" xmlns=\"http://www.w3.org/2000/svg\"><image href=\"../images/r00001.jpg\"/></svg><img src=\"../parts/p00002.svg\"/></body>"))
    }

    @Test
    fun `a page that is not valid XHTML is written as HTML`() {
        val epub = convert { section(open, close, "<p>One<br>Two") }
        assertTrue(epub.text("text/s0001.html").startsWith("<!DOCTYPE html>\n<html"))
        assertTrue(epub.text("content.opf").contains("href=\"text/s0001.html\" media-type=\"text/html\""))
    }

    @Test
    fun `entities a page declares are never expanded`() {
        val declared = open.replace("<!DOCTYPE html>", "<!DOCTYPE html [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>")
        val epub = convert { section(declared, close, "<p>&x;</p>") }
        val page = epub.text("text/s0001.html")
        assertFalse(page.contains("ENTITY"))
        assertTrue(page.contains("<p>&x;</p>"))
    }

    @Test
    fun `a file with both formats uses the newer one`() {
        val epub = convert {
            afterOldCopy = true
            section(open, close, "<p>New</p><img src=\"kindle:embed:0001?mime=image/jpg\"/>")
            resources = listOf(jpeg)
        }
        assertTrue(epub.text("text/s0001.xhtml").contains("<p>New</p><img src=\"../images/r00001.jpg\"/>"))
    }

    @Test
    fun `extra data at the end of text records is dropped`() {
        val epub = convert {
            section(open, close, "<p>" + "word ".repeat(2000) + "</p>")
            // One piece of three bytes, its size included, then one byte that says no letter is split.
            trailerFlags = 3
            trailer = bytes(0, 'x'.code, 'y'.code, 0x83)
        }
        assertTrue(epub.text("text/s0001.xhtml").contains("<p>" + "word ".repeat(2000) + "</p>"))
    }

    @Test
    fun `PalmDOC text is unpacked`() {
        // "abcabcabcabc de": three letters, a copy of nine from three back, "space d", then a run of plain bytes.
        val packed = "abc".toByteArray() + short(0x8000 or (3 shl 3) or 6) + bytes('d'.code or 0x80, 1, 'e'.code)
        assertEquals("abcabcabcabc de", String(PalmDoc.unpack(packed)))
        assertThrows(KindleBookException::class.java) { PalmDoc.unpack(short(0x8000 or (3 shl 3))) }
        assertThrows(KindleBookException::class.java) { PalmDoc.unpack(bytes(5, 1)) }
    }

    /** Codes of 8 bits, each for one phrase: 0xff is phrase 0, 0xfe is phrase 1 and so on. */
    private fun huff(vararg phrases: Pair<ByteArray, Boolean>): List<ByteArray> {
        val table = List(256) { int((0xff shl 8) or 0x80 or 8) }.join()
        val huff = "HUFF".toByteArray() + int(24) + int(24) + int(24 + 1024) + ByteArray(8) + table + ByteArray(256)
        val body = ByteArrayOutputStream()
        val offsets = phrases.map { (b, plain) ->
            (phrases.size * 2 + body.size()).also { body.write(short(b.size or if (plain) 0x8000 else 0) + b) }
        }
        val cdic = "CDIC".toByteArray() + int(16) + int(phrases.size) + int(8) + offsets.map { short(it) }.join() + body.toByteArray()
        return listOf(huff, cdic)
    }

    @Test
    fun `HUFF text is unpacked, phrases within phrases too`() {
        val unpack = HuffCdic(huff("Hello".toByteArray() to true, " there".toByteArray() to true, bytes(0xff, 0xfe) to false))
        assertEquals("Hello thereHello", String(unpack.unpack(bytes(0xfd, 0xff))))
        assertThrows("no such phrase", KindleBookException::class.java) { unpack.unpack(bytes(0x10)) }
    }

    @Test
    fun `HUFF phrases that lead back to themselves or grow without end are refused`() {
        assertThrows(KindleBookException::class.java) { HuffCdic(huff(bytes(0xff) to false)).unpack(bytes(0xff)) }
        val doubling = Array(28) { i -> (if (i == 0) ByteArray(64) else bytes(0x100 - i, 0x100 - i)) to (i == 0) }
        assertThrows(KindleBookException::class.java) { HuffCdic(huff(*doubling)).unpack(bytes(0xff - 27)) }
    }

    @Test
    fun `a book packed with HUFF opens`() {
        val page = "$open<p>Hi</p>$close"
        val epub = convert {
            section(open, close, "<p>Hi</p>")
            compression = 17480
            huffRecords = huff((open + close + "<p>Hi</p>").toByteArray() to true)
            pack = { bytes(0xff) }
        }
        assertTrue(epub.text("text/s0001.xhtml").endsWith(page.substringAfter("<!DOCTYPE html>")))
    }

    @Test
    fun `scrambled and packed fonts are restored`() {
        val font = "OTTO".toByteArray() + ByteArray(3000) { (it % 7).toByte() }
        val deflated = ByteArray(4000).let { b -> Deflater().run { setInput(font); finish(); b.copyOf(deflate(b)) } }
        val key = ByteArray(16) { (it * 3 + 1).toByte() }
        val scrambled = ByteArray(deflated.size) { if (it < 1024) (deflated[it].toInt() xor key[it % 16].toInt()).toByte() else deflated[it] }
        val record = "FONT".toByteArray() + int(font.size) + int(3) + int(40) + int(16) + int(24) + key + scrambled
        val epub = convert {
            section(open, close, "<p>x</p><img src=\"kindle:flow:0001?mime=text/css\"/>")
            parts = listOf("@font-face { src: url(kindle:embed:0001?mime=font/otf) }")
            resources = listOf(record)
        }
        assertArrayEquals(font, epub["OEBPS/images/r00001.otf"])
    }

    @Test
    fun `books that can't be opened say why`() {
        val page: KindleBookBuilder.() -> Unit = { section(open, close, "<p>x</p>") }
        assertEquals(Reason.PROTECTED, reason(book { page(); encryption = 2 }))
        assertEquals(Reason.OLD_FORMAT, reason(book { page(); version = 6 }))
        assertEquals(Reason.DAMAGED, reason(book { page(); compression = 5 }))
        assertEquals(Reason.DAMAGED, reason(folder.newFile().apply { writeText("not a book") }))
        val big = book { section(open, close, "<p>" + "x".repeat(9000) + "</p>") }
        assertEquals(Reason.TOO_LARGE, assertThrows(KindleBookException::class.java) { convert(big, 4096) }.reason)
    }

    @Test
    fun `a file cut off or changed anywhere never fails in another way`() {
        val whole = book {
            section(open, close, "<h1 id=\"a\">A</h1><a href=\"kindle:pos:fid:0000:off:0000000000\">a</a><img src=\"kindle:embed:0001?mime=image/jpg\"/>")
            parts = listOf("p {}")
            resources = listOf(jpeg)
            contents = listOf(KindleBookBuilder.Contents("A", 0, 0))
        }.readBytes()
        val file = folder.newFile()
        fun attempt() = try { convert(file); true } catch (_: KindleBookException) { false }
        for (length in whole.indices step 7) { file.writeBytes(whole.copyOf(length)); attempt() }
        for (at in whole.indices step 5) {
            file.writeBytes(whole.copyOf().also { it[at] = 0xff.toByte() })
            attempt()
        }
        file.writeBytes(whole.copyOf(whole.size / 2))
        assertFalse(attempt())
    }

    @Test
    fun `a book without fragments is all for reading`() {
        val epub = convert { section("$open<p>All here</p>", close) }
        assertFalse(epub.text("content.opf").contains("linear"))
    }

    @Test
    fun `contents without a place lead to the first section with text`() {
        val epub = convert {
            section(open, close)
            section(open, close, "<p>One</p>")
            contents = listOf(KindleBookBuilder.Contents("Lost", 99, 0))
        }
        assertTrue(epub.text("nav.xhtml").contains("<a href=\"text/s0002.xhtml\">Lost</a>"))
    }

    @Test
    fun `a link into the last element goes to that element, not to the top`() {
        val epub = convert {
            section(open, close, "<a href=\"kindle:pos:fid:0001:off:000000000N\">n</a>")
            section(open, close, "<p>First</p><p id=\"n\">Last</p>")
        }
        assertTrue(epub.text("text/s0001.xhtml").contains("href=\"s0002.xhtml#n\""))
    }

    @Test
    fun `an empty id is replaced, not doubled`() {
        val epub = convert { section(open, close, "<p id=\"\" class=\"c\">x</p><a href=\"kindle:pos:fid:0000:off:0000000000\">a</a>") }
        assertTrue(epub.text("text/s0001.xhtml").contains("<p id=\"gr-place-1\" class=\"c\">x</p><a href=\"s0001.xhtml#gr-place-1\">"))
    }

    @Test
    fun `a drawing keeps the id and description of its image`() {
        val epub = convert {
            section(open, close, "<img id=\"fig\" alt=\"Map\" src=\"kindle:flow:0001?mime=image/svg+xml\"/>")
            parts = listOf("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"own\" width=\"9\"><image/></svg>")
        }
        assertTrue(epub.text("text/s0001.xhtml").contains("<svg aria-label=\"Map\" id=\"fig\" xmlns=\"http://www.w3.org/2000/svg\" width=\"9\"><image/></svg>"))
    }

    @Test
    fun `a drawing that is not valid by itself stays an image`() {
        val epub = convert {
            section(open, close, "<img src=\"kindle:flow:0001?mime=image/svg+xml\"/>")
            parts = listOf("<!DOCTYPE svg [<!ENTITY ns \"http://www.w3.org/2000/svg\">]><svg xmlns=\"&ns;\"><image/></svg>")
        }
        assertTrue(epub.text("text/s0001.xhtml").contains("<img src=\"../parts/p00001.svg\"/>"))
    }

    @Test
    fun `characters XML can't hold are dropped from names`() {
        val epub = convert {
            section(open, close, "<p>x</p>")
            extras = listOf(503 to "Ti\u0000tle&#1;".toByteArray())
            contents = listOf(KindleBookBuilder.Contents("On\u0002e", 0, 0))
        }
        assertTrue(epub.text("content.opf").contains("<dc:title>Title</dc:title>"))
        assertTrue(epub.text("nav.xhtml").contains(">One</a>"))
    }

    @Test(timeout = 5000)
    fun `HUFF phrases that double without giving any text are refused`() {
        val empty = Array(32) { i -> (if (i == 0) ByteArray(0) else bytes(0x100 - i, 0x100 - i)) to (i == 0) }
        assertThrows(KindleBookException::class.java) { HuffCdic(huff(*empty)).unpack(bytes(0xff - 31)) }
    }

    @Test
    fun `names are read as HTML`() {
        assertEquals("Tom & Jerry's é", unescapeHtml("Tom &amp; Jerry&#39;s &#xe9;"))
        assertEquals("&unknown; &#0;", unescapeHtml("&unknown; &#0;"))
    }
}
