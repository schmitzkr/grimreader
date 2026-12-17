package com.schmitzkr.grimreader.core.kindle

import com.schmitzkr.grimreader.core.epub.EPUB_PACKAGE
import com.schmitzkr.grimreader.core.epub.escapeXml
import com.schmitzkr.grimreader.core.epub.put
import com.schmitzkr.grimreader.core.epub.startEpub
import com.schmitzkr.grimreader.core.kindle.KindleBookException.Reason
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.StringReader
import java.util.zip.ZipOutputStream
import javax.xml.parsers.SAXParserFactory

/**
 * Turns a book in Kindle Format 8, the content of an AZW3 and of many MOBI
 * files, into an EPUB for the EPUB reader. The server has no reader route for
 * either, so this runs on the device.
 *
 * The server's web reader saves a place as a section number and a path
 * through that section's elements. To open the same places, the EPUB has one
 * spine entry for every section of the book, in order and even when empty,
 * and no element is added or removed inside them.
 */
object KindleToEpub {
    /** Largest unpacked text; the longest books stay well under 20 MB. */
    const val MAX_TEXT_BYTES: Long = 64L * 1024 * 1024

    fun convert(input: File, output: File) = convert(input, output, MAX_TEXT_BYTES)

    internal fun convert(input: File, output: File, maxTextBytes: Long) {
        try {
            MobiContainer(input).use { book ->
                val kf8 = Kf8Book(book, maxTextBytes)
                ZipOutputStream(output.outputStream().buffered()).use { Kf8EpubWriter(book, kf8, it).write() }
            }
        } catch (e: IndexOutOfBoundsException) {
            throw KindleBookException(Reason.DAMAGED, e)
        } catch (e: IllegalArgumentException) {
            throw KindleBookException(Reason.DAMAGED, e)
        }
    }
}

/** A place in the book as its links give it: a fragment and an offset in bytes from its start. */
internal data class Position(val fragment: Int, val offset: Int)

/** A book's text, cut up the way its tables say. */
internal class Kf8Book(book: MobiContainer, maxTextBytes: Long) {
    private class Fragment(val insertAt: Int, val number: Int, val length: Int)

    /** A page skeleton, and the fragments that go inside it. In the text they follow one another. */
    private class Section(val start: Int, val length: Int, val fragments: List<Fragment>)

    private val text = book.text(maxTextBytes)
    private val charset = book.header.charset
    private val sections: List<Section>
    private val parts: List<IntRange>
    val sectionCount get() = sections.size

    init {
        val fragments = book.header.fragmentIndex?.let { MobiIndex(book, it) }?.entries.orEmpty().map {
            Fragment(insertAt = it.name.trim().toInt(), number = it.need(4), length = it.need(6, 1))
        }
        var next = 0
        sections = MobiIndex(book, book.header.skeletonIndex ?: damaged()).entries.map {
            val count = it.need(1)
            if (count > fragments.size - next) damaged()
            Section(it.need(6, 0), it.need(6, 1), fragments.subList(next, next + count)).also { next += count }
        }
        if (sections.isEmpty()) damaged()
        parts = book.header.partsTable?.let { book.record(it) }?.takeIf { it.hasMagic("FDST") }?.let { table ->
            val count = table.int(8)
            if (count > table.size / 8) damaged()
            List(count) { table.int(12 + it * 8) until table.int(16 + it * 8) }
        }.orEmpty()
    }

    private val hasFragments = sections.any { it.fragments.isNotEmpty() }

    /** Whether [section] has nothing to read. In a book without any fragments the skeletons are the text. */
    fun isEmpty(section: Int) = hasFragments && sections[section].fragments.isEmpty()

    /** [section] put together, in its original bytes. */
    fun bytes(section: Int): ByteArray {
        val s = sections[section]
        var from = s.start + s.length
        var page = text.cut(s.start, from)
        for (f in s.fragments) {
            val at = f.insertAt - s.start
            val piece = text.cut(from, from + f.length)
            page = page.cut(0, at) + piece + page.cut(at, page.size)
            from += f.length
        }
        return page
    }

    fun decode(bytes: ByteArray) = String(bytes, charset)

    /** The section [position] is in and how far into it, or null for a place the book doesn't have. */
    fun locate(position: Position): Pair<Int, Int>? {
        val (section, index) = fragmentPlaces[position.fragment] ?: return null
        val s = sections[section]
        var at = s.fragments[index].insertAt - s.start + position.offset
        // Fragments put in later push this one along when they land before the place.
        for (later in s.fragments.drop(index + 1)) if (later.insertAt - s.start <= at) at += later.length
        return section to at
    }

    private val fragmentPlaces: Map<Int, Pair<Int, Int>> by lazy {
        buildMap { sections.forEachIndexed { s, section -> section.fragments.forEachIndexed { i, f -> put(f.number, s to i) } } }
    }

    /** Part [number] of the text: a style sheet or drawing. Part 0 is all the sections. */
    fun part(number: Int): String? =
        parts.getOrNull(number)?.takeIf { number > 0 }?.let { decode(text.cut(it.first, it.last + 1)) }
}

private class Kf8EpubWriter(private val container: MobiContainer, private val book: Kf8Book, private val zip: ZipOutputStream) {
    private class TocEntry(val label: String, val position: Position?, val children: List<TocEntry>)
    private class Item(val id: String, val path: String, val mediaType: String, val properties: String? = null)

    private val header = container.header
    private val manifest = mutableListOf<Item>()

    /** Paths from any folder of the EPUB to what has been written, or null for what couldn't be. */
    private val resources = HashMap<Int, String?>()
    private val parts = HashMap<Int, String?>()

    private lateinit var sectionFiles: List<String>

    /** Where each link goes: a section's file, and the element in it when there is one. */
    private val targets = HashMap<Position, String>()

    /** By section, the ids to add and where in its bytes. */
    private val newIds = HashMap<Int, MutableMap<Int, String>>()

    fun write() {
        val toc = contents()
        val positions = LinkedHashSet<Position>()
        fun collect(entries: List<TocEntry>) { entries.forEach { e -> e.position?.let { positions += it }; collect(e.children) } }
        collect(toc)
        sectionFiles = List(book.sectionCount) { i ->
            val page = book.decode(book.bytes(i))
            POSITION_LINK.findAll(page).forEach { positions += position(it) }
            // A page that isn't valid XHTML has to be read as HTML, as a browser would.
            "s%04d.%s".format(i + 1, if (isXhtml(page)) "xhtml" else "html")
        }
        placeTargets(positions)

        zip.startEpub()
        val cover = header.coverResource?.let { resource(it) }
        repeat(book.sectionCount) { i ->
            zip.put("OEBPS/text/${sectionFiles[i]}", section(i))
        }
        zip.put("OEBPS/nav.xhtml", nav(toc))
        zip.put(EPUB_PACKAGE, packageDocument(cover))
    }

    // ── Sections ──────────────────────────────────────────────────────────

    private fun section(i: Int): String {
        val raw = book.bytes(i)
        val ids = newIds[i]
        val page = if (ids == null) raw else {
            // One character a byte, so that positions stay right.
            val sb = StringBuilder(String(raw, Charsets.ISO_8859_1))
            ids.toSortedMap(reverseOrder()).forEach { (at, id) ->
                EMPTY_ID.find(sb.substring(at, sb.indexOf(">", at)))?.let { sb.delete(at + it.range.first, at + it.range.last + 1) }
                sb.insert(at, " id=\"$id\"")
            }
            sb.toString().toByteArray(Charsets.ISO_8859_1)
        }
        val body = withLinks(withDrawings(withoutProlog(book.decode(page))))
        return if (sectionFiles[i].endsWith(".xhtml")) "$XML_DECLARATION<!DOCTYPE html>\n$body" else "<!DOCTYPE html>\n$body"
    }

    /** A drawing that holds pictures can't load them as an `<img>`, so it takes the tag's place. */
    private fun withDrawings(page: String): String = DRAWING_TAG.replace(page) { m ->
        val drawing = book.part(number(m.groupValues[1]))?.let(::withoutProlog)?.trim()
        // One that isn't valid by itself would take the whole page down with it.
        if (drawing != null && drawing.startsWith("<svg") && drawing.contains("<image") && rootNamespace(drawing) != null) {
            withTagOf(m.value, drawing)
        } else {
            m.value
        }
    }

    /** [drawing] with the id links may point at, and the description, of the `<img>` it replaces. */
    private fun withTagOf(img: String, drawing: String): String {
        val end = drawing.indexOf('>')
        var root = drawing.substring(4, end)
        val id = ID_ATTRIBUTE.find(img)?.value
        if (id != null) root = id + ID_ATTRIBUTE.replace(root, "")
        val description = ALT_ATTRIBUTE.find(img)?.groupValues?.get(1)
        if (description != null && "aria-label" !in root) root = " aria-label=$description" + root
        return "<svg" + root + drawing.substring(end)
    }

    private fun withLinks(markup: String): String {
        val linked = POSITION_LINK.replace(markup) { targets[position(it)]?.let(::escapeXml) ?: "#" }
        return RESOURCE_LINK.replace(linked) { m ->
            val id = number(m.groupValues[2])
            (if (m.groupValues[1] == "flow") part(id, m.groupValues[3]) else resource(id - 1)).orEmpty()
        }
    }

    private fun placeTargets(positions: Set<Position>) {
        val bySection = positions.mapNotNull { p -> book.locate(p)?.let { (section, at) -> Triple(section, at, p) } }.groupBy { it.first }
        var count = 0
        for ((section, places) in bySection) {
            val page = String(book.bytes(section), Charsets.ISO_8859_1)
            val file = sectionFiles[section]
            for ((_, at, position) in places) {
                val tag = tagAt(page, at)
                targets[position] = if (tag == null) file else {
                    val id = ID_ATTRIBUTE.find(tag.value)?.let { it.groupValues[1] + it.groupValues[2] }
                        ?.let { book.decode(it.toByteArray(Charsets.ISO_8859_1)) }
                        ?: newIds.getOrPut(section) { HashMap() }.getOrPut(tag.range.first + 1 + tag.groupValues[1].length) { "gr-place-${++count}" }
                    "$file#$id"
                }
            }
        }
    }

    /**
     * The first element that starts at or after [at], or around it when that
     * is inside its tag. After the last one, that last one. Null for the top
     * of the page.
     */
    private fun tagAt(page: String, at: Int): MatchResult? {
        if (at !in 0..page.length) return null
        val open = page.lastIndexOf('<', at - 1)
        val start = if (at > 0 && open > page.lastIndexOf('>', at - 1)) open else at
        return (OPENING_TAG.find(page, start) ?: lastTagBefore(page, start))?.takeIf { it.groupValues[1].lowercase() !in TOP_OF_PAGE }
    }

    private fun lastTagBefore(page: String, at: Int): MatchResult? {
        var open = page.lastIndexOf('<', at - 1)
        while (open >= 0) {
            OPENING_TAG.matchAt(page, open)?.let { return it }
            open = page.lastIndexOf('<', open - 1)
        }
        return null
    }

    // ── Images, fonts, style sheets ───────────────────────────────────────

    /** Writes an image or font the first time it is asked for. */
    private fun resource(number: Int): String? = resources.getOrPut(number) {
        val bytes = container.resource(number) ?: return@getOrPut null
        val (extension, mediaType) = typeOf(bytes) ?: return@getOrPut null
        val name = "r%05d.%s".format(number + 1, extension)
        zip.put("OEBPS/images/$name", bytes)
        val cover = if (number == header.coverResource) "cover-image" else null
        manifest += Item("r$number", "images/$name", mediaType, cover)
        "../images/$name"
    }

    private fun part(number: Int, mediaType: String): String? {
        if (number in parts) return parts[number]
        val extension = when (mediaType) { "text/css" -> "css"; "image/svg+xml" -> "svg"; else -> null }
        val name = extension?.let { "p%05d.%s".format(number, it) }
        // Known before its content is, as style sheets can refer to each other.
        parts[number] = name?.let { "../parts/$it" }
        val content = name?.let { book.part(number) }
        if (content == null) {
            parts[number] = null
            return null
        }
        zip.put("OEBPS/parts/$name", withLinks(content))
        manifest += Item("p$number", "parts/$name", mediaType)
        return parts[number]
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

    // ── Contents and package ──────────────────────────────────────────────

    private fun contents(): List<TocEntry> {
        // A book without usable contents can still be read.
        val index = try {
            MobiIndex(container, header.contentsIndex ?: return emptyList())
        } catch (_: KindleBookException) {
            return emptyList()
        }
        val children = index.entries.indices.groupBy { index.entries[it].value(21) }
        fun entries(parent: Int?, depth: Int): List<TocEntry> = children[parent].orEmpty().map { i ->
            val e = index.entries[i]
            val fragment = e.value(6, 0)
            val position = fragment?.let { Position(it, e.value(6, 1) ?: 0) }
            TocEntry(unescapeHtml(index.string(e.value(3)).orEmpty()).trim(), position, if (depth < MAX_TOC_DEPTH) entries(i, depth + 1) else emptyList())
        }
        return entries(null, 1)
    }

    private fun nav(toc: List<TocEntry>): String = buildString {
        append(XML_DECLARATION)
        append("<!DOCTYPE html>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\">\n")
        // Never an empty section: the reader can't turn the page from one.
        val start = sectionFiles[sectionFiles.indices.first { !book.isEmpty(it) }]
        append("<head><title>${escapeXml(header.title)}</title></head>\n<body><nav epub:type=\"toc\" id=\"toc\">")
        fun list(entries: List<TocEntry>) {
            append("<ol>\n")
            for (e in entries) {
                val target = e.position?.let { targets[it] } ?: start
                append("<li><a href=\"text/${escapeXml(target)}\">${escapeXml(e.label.ifEmpty { "Untitled" })}</a>")
                if (e.children.isNotEmpty()) list(e.children)
                append("</li>\n")
            }
            append("</ol>")
        }
        list(toc.ifEmpty { listOf(TocEntry(header.title, null, emptyList())) })
        append("</nav></body>\n</html>\n")
    }

    private fun packageDocument(cover: String?): String = buildString {
        append(XML_DECLARATION)
        append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"uid\">\n")
        append("<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
        append("<dc:identifier id=\"uid\">urn:x-mobi:${header.uid}</dc:identifier>\n")
        append("<dc:title>${escapeXml(header.title)}</dc:title>\n")
        header.authors.forEach { append("<dc:creator>${escapeXml(it)}</dc:creator>\n") }
        append("<dc:language>${escapeXml(header.language)}</dc:language>\n")
        append("<meta property=\"dcterms:modified\">2026-01-01T00:00:00Z</meta>\n")
        if (cover != null) append("<meta name=\"cover\" content=\"r${header.coverResource}\"/>\n")
        append("</metadata>\n<manifest>\n")
        append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
        sectionFiles.forEachIndexed { i, file ->
            val type = if (file.endsWith(".xhtml")) "application/xhtml+xml" else "text/html"
            append("<item id=\"s$i\" href=\"text/$file\" media-type=\"$type\"/>\n")
        }
        manifest.forEach {
            append("<item id=\"${it.id}\" href=\"${it.path}\" media-type=\"${it.mediaType}\"")
            if (it.properties != null) append(" properties=\"${it.properties}\"")
            append("/>\n")
        }
        append(if (header.rightToLeft) "</manifest>\n<spine page-progression-direction=\"rtl\">\n" else "</manifest>\n<spine>\n")
        sectionFiles.indices.forEach { append(if (book.isEmpty(it)) "<itemref idref=\"s$it\" linear=\"no\"/>\n" else "<itemref idref=\"s$it\"/>\n") }
        append("</spine>\n</package>\n")
    }

    private companion object {
        const val MAX_TOC_DEPTH = 16
        const val XML_DECLARATION = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
        val TOP_OF_PAGE = setOf("html", "head", "title", "meta", "link", "style", "body")

        val POSITION_LINK = Regex("kindle:pos:fid:([0-9A-Va-v]{1,6}):off:([0-9A-Va-v]{1,10})")
        val RESOURCE_LINK = Regex("kindle:(flow|embed):([0-9A-Va-v]{1,6})(?:\\?mime=([\\w/+.-]+))?")
        val DRAWING_TAG = Regex("<img\\s[^<>]*kindle:flow:([0-9A-Va-v]{1,6})\\?mime=image/svg\\+xml[^<>]*>")
        val OPENING_TAG = Regex("<([A-Za-z][\\w:.-]*)(?:\\s[^<>]*|/)?>")
        val ID_ATTRIBUTE = Regex("\\sid\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)')")
        val EMPTY_ID = Regex("\\sid\\s*=\\s*(?:\"\"|'')")
        val ALT_ATTRIBUTE = Regex("\\salt\\s*=\\s*(\"[^\"]+\"|'[^']+')")
        val PROLOG = Regex("^[\\uFEFF\\s]*(?:<\\?xml[^>]*\\?>\\s*)?(?:<!DOCTYPE[^>\\[]*(?:\\[[^\\]]*\\]\\s*)?>\\s*)?", RegexOption.IGNORE_CASE)

        fun withoutProlog(page: String): String = PROLOG.replaceFirst(page, "")

        /** Links count in base 32. */
        fun number(s: String): Int = s.toInt(32)
        fun position(m: MatchResult): Position {
            val offset = m.groupValues[2].toLong(32)
            return Position(number(m.groupValues[1]), if (offset > Int.MAX_VALUE) -1 else offset.toInt())
        }

        /** Checked without the document type, so nothing it declares is ever loaded or expanded. */
        fun isXhtml(page: String): Boolean {
            val markup = withoutProlog(page)
            return rootNamespace(markup) == "http://www.w3.org/1999/xhtml"
        }

        /** The namespace of [markup]'s outermost element, or null when it isn't valid XML. */
        fun rootNamespace(markup: String): String? {
            if (markup.contains("<!DOCTYPE", ignoreCase = true)) return null
            var root: String? = null
            val handler = object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, attributes: org.xml.sax.Attributes?) {
                    if (root == null) root = uri.orEmpty()
                }
            }
            return try {
                val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
                factory.newSAXParser().parse(InputSource(StringReader(markup)), handler)
                root
            } catch (_: SAXException) {
                null
            }
        }
    }
}
