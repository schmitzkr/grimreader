package com.schmitzkr.grimreader.core.kindle

import com.schmitzkr.grimreader.core.kindle.KindleBookBuilder.Companion.bytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipFile

class Mobi6ToEpubTest {
    @get:Rule val folder = TemporaryFolder()

    private val style = "<style>blockquote { margin-block: 0; margin-inline: 1em 0; }</style>"
    private val jpeg = bytes(0xff, 0xd8, 0xff, 0xe0) + ByteArray(20)
    private val latin = Charset.forName("windows-1252")

    /**
     * The text with its positions filled in: `[[name]]` marks a place and
     * `{name}` is that place as links write it, ten digits of bytes from the start.
     */
    private fun layout(template: String, charset: Charset = Charsets.UTF_8): ByteArray {
        val names = mutableListOf<String>()
        var text = Regex("\\{(\\w+)\\}").replace(template) { names += it.groupValues[1]; "#".repeat(10) }
        val places = HashMap<String, Int>()
        while (true) {
            val mark = Regex("\\[\\[(\\w+)]]").find(text) ?: break
            places[mark.groupValues[1]] = text.substring(0, mark.range.first).toByteArray(charset).size
            text = text.removeRange(mark.range)
        }
        for (name in names) text = text.replaceFirst("#".repeat(10), "%010d".format(places.getValue(name)))
        return text.toByteArray(charset)
    }

    private fun convert(text: ByteArray, build: KindleBookBuilder.() -> Unit = {}): Map<String, ByteArray> {
        val file = folder.newFile()
        KindleBookBuilder().apply { version = 6; oldText = text }.apply(build).write(file)
        return convert(file)
    }

    private fun convert(file: File): Map<String, ByteArray> {
        val out = folder.newFile()
        KindleToEpub.convert(file, out)
        return ZipFile(out).use { zip -> zip.entries().asSequence().associate { it.name to zip.getInputStream(it).readBytes() } }
    }

    private fun Map<String, ByteArray>.text(name: String) = String(getValue("OEBPS/$name"))

    private val book = "<html><head><guide><reference type=\"toc\" title=\"Contents\" filepos={toc} /></guide></head><body><p>Front</p>" +
        "<mbp:pagebreak/>[[one]]<h1>One</h1><p>See <a filepos={inside}>two</a> or <A HREF=\"x\" FILEPOS={toc}>the contents</A></p>" +
        "<mbp:pagebreak></mbp:pagebreak>[[two]]<h1>Two</h1><p>Unclosed<br>and [[inside]]<b>bold</p>" +
        "<mbp:pagebreak/>[[toc]]<p><a filepos={one}>Chapter <i>One</i></a></p><blockquote><a filepos={two}>Two &amp; more</a></blockquote><p><a filepos={inside}>Three</a></p></body></html>"

    @Test
    fun `the text is cut at page breaks, with an anchor where a link leads`() {
        val epub = convert(layout(book))
        assertEquals("mimetype", epub.keys.first())
        val one = epub.text("text/s0002.html")
        // No document type and nothing added but attributes: the web reader's places depend on it.
        assertTrue(one, one.startsWith("$style<a id=\"filepos"))
        assertTrue(one, one.contains("</a><h1>One</h1><p>See <a href=\"s0003.html#filepos"))
        val two = epub.text("text/s0003.html")
        assertTrue(two, Regex("^${Regex.escape(style)}</mbp:pagebreak><a id=\"filepos\\d{10}\"></a><h1>Two</h1><p>Unclosed<br>and <a id=\"filepos\\d{10}\"></a><b>bold</p>$").matches(two))
        val opf = epub.text("content.opf")
        assertEquals(4, Regex("<itemref idref=\"s\\d\"/>").findAll(opf).count())
        assertTrue(opf.contains("href=\"text/s0003.html\" media-type=\"text/html\""))
    }

    @Test
    fun `the first section and the contents page get no anchors, as in the web reader`() {
        val epub = convert(layout(book))
        assertFalse(epub.text("text/s0001.html").contains("<a id="))
        assertFalse(epub.text("text/s0004.html").contains("<a id="))
        // A link into one of them leads to its top, and loses the address it had.
        assertTrue(epub.text("text/s0002.html").contains("or <A href=\"s0004.html\" FILEPOS="))
    }

    @Test
    fun `the contents come from the book's contents page, with its levels`() {
        val nav = convert(layout(book)).text("nav.xhtml").replace("\n", "")
        assertTrue(nav, Regex("<ol><li><a href=\"text/s0002.html#filepos\\d+\">Chapter One</a><ol><li><a href=\"text/s0003.html#filepos\\d+\">Two &amp; more</a></li></ol></li><li><a href=\"text/s0003.html#filepos\\d+\">Three</a></li></ol>").containsMatchIn(nav))
    }

    @Test
    fun `without a contents page the chapter index is used`() {
        val text = layout("<html><body><p>Front</p><mbp:pagebreak/>[[one]]<h1>One</h1><p><a filepos={two}>on</a></p><mbp:pagebreak/>[[two]]<h1>Two</h1>")
        val two = String(text).substringAfter("filepos=").take(10).toInt()
        val nav = convert(text) { chapters = listOf(KindleBookBuilder.Chapter("Part", 30), KindleBookBuilder.Chapter("Chapter two", two, 1), KindleBookBuilder.Chapter("Lost", 999_999)) }.text("nav.xhtml").replace("\n", "")
        assertTrue(nav, nav.contains("<li><a href=\"text/s0002.html\">Part</a><ol><li><a href=\"text/s0003.html#filepos%010d\">Chapter two</a></li></ol></li></ol>".format(two)))
    }

    @Test
    fun `a chapter index stored level by level keeps chapters under their own part`() {
        val c = KindleBookBuilder::Chapter
        val nav = convert(layout("<p>a</p><mbp:pagebreak/><p>b</p><mbp:pagebreak/><p>c</p>")) {
            chapters = listOf(c("Part 1", 0, 0, null), c("Part 2", 20, 0, null), c("One", 1, 1, 0), c("Two", 2, 1, 0), c("Three", 21, 1, 1))
        }.text("nav.xhtml").replace("\n", "")
        assertTrue(nav, nav.contains(">Part 1</a><ol><li><a href=\"text/s0001.html\">One</a></li><li><a href=\"text/s0001.html\">Two</a></li></ol></li><li><a href=\"text/s0002.html\">Part 2</a><ol><li><a href=\"text/s0002.html\">Three</a></li></ol></li></ol>"))
    }

    @Test
    fun `an anchor that is never closed doesn't swallow the next contents entry`() {
        val nav = convert(layout("<html><head><guide><reference type=\"toc\" filepos={toc}></guide></head><body><mbp:pagebreak/>[[one]]<p>1</p><mbp:pagebreak/>[[toc]]<a name=\"toc\"/><p><a filepos={one}>First</a></p><ul><li><a filepos={one}>Second</a></li></ul>")).text("nav.xhtml").replace("\n", "")
        assertTrue(nav, nav.contains(">First</a><ol><li><a href=\"text/s0002.html#filepos"))
    }

    @Test
    fun `a book with neither still has one entry`() {
        val epub = convert(layout("<p>Only this</p>"))
        assertTrue(epub.text("nav.xhtml").contains("<a href=\"text/s0001.html\">A &amp; B</a>"))
        assertEquals("$style<p>Only this</p>", epub.text("text/s0001.html"))
    }

    @Test
    fun `positions count bytes in either encoding`() {
        for (charset in listOf(Charsets.UTF_8, latin)) {
            val text = layout("<p>x</p><mbp:pagebreak/><p><a filepos={far}>go</a></p><p>café é[[far]]<i>here</i></p>", charset)
            val epub = convert(text) { codepage = if (charset == latin) 1252 else 65001 }
            assertTrue(charset.name(), Regex("<p>café é<a id=\"filepos\\d+\"></a><i>here</i></p>").containsMatchIn(epub.text("text/s0002.html")))
        }
    }

    @Test
    fun `numbered images point at their files`() {
        val epub = convert(layout("<p><img recindex=\"00001\" src=\"old\" width=5><IMG RECINDEX=00009><img alt=\"plain\"></p>")) {
            resources = listOf(jpeg)
            extras = extras + (201 to KindleBookBuilder.int(0))
        }
        assertEquals("$style<p><img src=\"../images/r00001.jpg\" recindex=\"00001\" width=5><IMG RECINDEX=00009><img alt=\"plain\"></p>", epub.text("text/s0001.html"))
        assertArrayEquals(jpeg, epub["OEBPS/images/r00001.jpg"])
        assertTrue(epub.text("content.opf").contains("properties=\"cover-image\""))
    }

    @Test
    fun `odd links never break a page`() {
        val epub = convert(layout("<p><a filepos=99999999999999999999>too far</a><a filepos=0000900000>past the end</a><a filepos=12/>slash</a><a name=\"filepos\">none</a></p>"))
        val page = epub.text("text/s0001.html")
        assertTrue(page, page.contains("<a href=\"#\" filepos=99999999999999999999>"))
        assertTrue(page, page.contains("<a href=\"#\" filepos=0000900000>"))
        assertTrue(page, page.contains("<a href=\"s0001.html\" filepos=12/>"))
        assertTrue(page, page.contains("<a name=\"filepos\">none</a>"))
    }

    @Test
    fun `a file cut off or changed anywhere never fails in another way`() {
        val file = folder.newFile()
        KindleBookBuilder().apply {
            version = 6
            oldText = layout(book)
            resources = listOf(jpeg)
            chapters = listOf(KindleBookBuilder.Chapter("One", 5))
        }.write(file)
        val whole = file.readBytes()
        fun attempt() = try { convert(file); true } catch (_: KindleBookException) { false }
        assertTrue(attempt())
        for (length in whole.indices step 7) { file.writeBytes(whole.copyOf(length)); attempt() }
        for (at in whole.indices step 3) {
            file.writeBytes(whole.copyOf().also { it[at] = 0xff.toByte() })
            attempt()
        }
    }
}
