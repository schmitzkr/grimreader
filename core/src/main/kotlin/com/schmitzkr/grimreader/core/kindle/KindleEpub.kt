package com.schmitzkr.grimreader.core.kindle

import com.schmitzkr.grimreader.core.epub.EPUB_PACKAGE
import com.schmitzkr.grimreader.core.epub.escapeXml
import com.schmitzkr.grimreader.core.epub.put
import com.schmitzkr.grimreader.core.epub.startEpub
import java.util.zip.ZipOutputStream

/** What both Kindle formats put into an EPUB the same way: pictures and fonts, the contents and the package. */
internal class KindleEpub(private val container: MobiContainer, private val zip: ZipOutputStream) {
    /** [href] is from the text folder; without one the entry leads to the start of the book. */
    class TocEntry(val label: String, val href: String?, val children: List<TocEntry>)

    /** A file in the text folder. The reader can't turn the page from one that isn't [linear]. */
    class Section(val file: String, val linear: Boolean = true)

    private class Item(val id: String, val path: String, val mediaType: String, val properties: String? = null)

    private val header = container.header
    private val manifest = mutableListOf<Item>()

    /** Paths from any folder of the EPUB to what has been written, or null for what couldn't be. */
    private val resources = HashMap<Int, String?>()

    fun start() = zip.startEpub()

    fun put(path: String, text: String) = zip.put("OEBPS/$path", text)

    fun item(id: String, path: String, mediaType: String) {
        manifest += Item(id, path, mediaType)
    }

    /** Writes an image or font the first time it is asked for. */
    fun resource(number: Int): String? = resources.getOrPut(number) {
        val bytes = container.resource(number) ?: return@getOrPut null
        val (extension, mediaType) = typeOf(bytes) ?: return@getOrPut null
        val name = "r%05d.%s".format(number + 1, extension)
        zip.put("OEBPS/images/$name", bytes)
        val cover = if (number == header.coverResource) "cover-image" else null
        manifest += Item("r$number", "images/$name", mediaType, cover)
        "../images/$name"
    }

    private fun typeOf(b: ByteArray): Pair<String, String>? = when {
        b.size < 12 -> null
        b.u8(0) == 0xff && b.u8(1) == 0xd8 -> "jpg" to "image/jpeg"
        b.hasMagic("PNG", 1) -> "png" to "image/png"
        b.hasMagic("GIF8") -> "gif" to "image/gif"
        b.hasMagic("BM") -> "bmp" to "image/bmp"
        b.hasMagic("RIFF") && b.hasMagic("WEBP", 8) -> "webp" to "image/webp"
        b.hasMagic("OTTO") -> "otf" to "font/otf"
        b.hasMagic("wOFF") -> "woff" to "font/woff"
        b.u32(0) == 0x00010000L || b.hasMagic("true") -> "ttf" to "font/ttf"
        else -> null
    }

    /** The contents and the package, once everything else is written. */
    fun finish(sections: List<Section>, toc: List<TocEntry>) {
        // Never a section that isn't for reading: the reader can't turn the page from one.
        val start = (sections.firstOrNull { it.linear } ?: sections.first()).file
        zip.put("OEBPS/nav.xhtml", nav(toc, start))
        zip.put(EPUB_PACKAGE, packageDocument(sections))
    }

    private fun nav(toc: List<TocEntry>, start: String): String = buildString {
        append(XML_DECLARATION)
        append("<!DOCTYPE html>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\">\n")
        append("<head><title>${escapeXml(header.title)}</title></head>\n<body><nav epub:type=\"toc\" id=\"toc\">")
        fun list(entries: List<TocEntry>) {
            append("<ol>\n")
            for (e in entries) {
                append("<li><a href=\"text/${escapeXml(e.href ?: start)}\">${escapeXml(e.label.ifEmpty { "Untitled" })}</a>")
                if (e.children.isNotEmpty()) list(e.children)
                append("</li>\n")
            }
            append("</ol>")
        }
        list(toc.ifEmpty { listOf(TocEntry(header.title, null, emptyList())) })
        append("</nav></body>\n</html>\n")
    }

    private fun packageDocument(sections: List<Section>): String = buildString {
        val cover = header.coverResource?.takeIf { resources[it] != null }
        append(XML_DECLARATION)
        append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"uid\">\n")
        append("<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
        append("<dc:identifier id=\"uid\">urn:x-mobi:${header.uid}</dc:identifier>\n")
        append("<dc:title>${escapeXml(header.title)}</dc:title>\n")
        header.authors.forEach { append("<dc:creator>${escapeXml(it)}</dc:creator>\n") }
        append("<dc:language>${escapeXml(header.language)}</dc:language>\n")
        append("<meta property=\"dcterms:modified\">2026-01-01T00:00:00Z</meta>\n")
        if (cover != null) append("<meta name=\"cover\" content=\"r$cover\"/>\n")
        append("</metadata>\n<manifest>\n")
        append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
        sections.forEachIndexed { i, section ->
            val type = if (section.file.endsWith(".xhtml")) "application/xhtml+xml" else "text/html"
            append("<item id=\"s$i\" href=\"text/${section.file}\" media-type=\"$type\"/>\n")
        }
        manifest.forEach {
            append("<item id=\"${it.id}\" href=\"${it.path}\" media-type=\"${it.mediaType}\"")
            if (it.properties != null) append(" properties=\"${it.properties}\"")
            append("/>\n")
        }
        append(if (header.rightToLeft) "</manifest>\n<spine page-progression-direction=\"rtl\">\n" else "</manifest>\n<spine>\n")
        sections.forEachIndexed { i, section -> append(if (section.linear) "<itemref idref=\"s$i\"/>\n" else "<itemref idref=\"s$i\" linear=\"no\"/>\n") }
        append("</spine>\n</package>\n")
    }

    companion object {
        const val XML_DECLARATION = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
    }
}
