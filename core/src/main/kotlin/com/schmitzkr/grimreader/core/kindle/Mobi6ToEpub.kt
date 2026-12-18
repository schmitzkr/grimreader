package com.schmitzkr.grimreader.core.kindle

import com.schmitzkr.grimreader.core.epub.escapeXml
import com.schmitzkr.grimreader.core.kindle.KindleBookException.Reason
import java.io.ByteArrayOutputStream

/**
 * A book in the older MOBI 6 format: one run of loose HTML, in which a page
 * break tag starts each new section and links give their target as a
 * position in bytes.
 *
 * The server's web reader cuts the text at the same tags, puts an empty
 * anchor at every position a link names, and lets the browser make sense of
 * the HTML. The sections here hold the same text with the same anchors, and
 * are read by the same kind of parser, so a place saved by one reader is the
 * same place in the other. Nothing may be added to them but attributes.
 */
internal class Mobi6Book(book: MobiContainer, maxTextBytes: Long) {
    /** A position as a link writes it. The same number written another way is another anchor. */
    private class Anchor(val text: String, val at: Int)

    private val raw = book.text(maxTextBytes)
    private val charset = book.header.charset
    private val starts: IntArray
    private val anchors: List<Anchor>
    val sectionCount get() = starts.size

    init {
        // One character a byte, so that a place in it is a place in the file.
        val markup = String(raw, Charsets.ISO_8859_1)
        starts = (sequenceOf(0) + PAGE_BREAK.findAll(markup).map { it.range.first }).take(MAX_SECTIONS + 1).toList().toIntArray()
        if (starts.size > MAX_SECTIONS) throw KindleBookException(Reason.TOO_LARGE)
        anchors = LINKED_POSITION.findAll(markup).map { it.groupValues[1] }.distinct()
            .mapNotNull { text -> text.toIntOrNull()?.let { Anchor(text, it) } }
            .sortedBy { it.at }.toList()
    }

    private fun end(section: Int) = if (section + 1 < starts.size) starts[section + 1] else raw.size

    /** The section [position] is in, or null past the end of the book. */
    fun sectionOf(position: Int): Int? {
        if (position < 0) return 0
        var low = 0
        var high = starts.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (end(middle) > position) high = middle else low = middle + 1
        }
        return low.takeIf { it < starts.size }
    }

    /** The anchor put exactly at [position], as its link wrote the number, or null. */
    fun anchorAt(position: Int): String? = anchors.getOrNull(firstAnchorFrom(position))?.takeIf { it.at == position }?.text

    private fun firstAnchorFrom(position: Int): Int {
        val found = anchors.binarySearchBy(position) { it.at }
        var i = if (found >= 0) found else -found - 1
        while (i > 0 && anchors[i - 1].at >= position) i--
        return i
    }

    /** [section] with its anchors, unless it is to go without, and page break tags taken out. */
    fun text(section: Int, anchored: Boolean = true): String {
        val from = starts[section]
        val to = end(section)
        val out = ByteArrayOutputStream(to - from + 64)
        var at = from
        var i = if (anchored) firstAnchorFrom(from) else anchors.size
        while (i < anchors.size && anchors[i].at < to) {
            val anchor = anchors[i++]
            out.write(raw, at, anchor.at - at)
            out.write("<a id=\"filepos${anchor.text}\"></a>".toByteArray(Charsets.ISO_8859_1))
            at = anchor.at
        }
        out.write(raw, at, to - at)
        return PAGE_BREAK.replace(String(out.toByteArray(), charset), "")
    }

    private companion object {
        const val MAX_SECTIONS = 20_000
        val PAGE_BREAK = Regex("<\\s*(?:mbp:)?pagebreak[^>]*>", RegexOption.IGNORE_CASE)
        val LINKED_POSITION = Regex("<[^<>]+filepos=['\"]?(\\d+)[^<>]*>", RegexOption.IGNORE_CASE)
    }
}

internal class Mobi6EpubWriter(private val container: MobiContainer, private val book: Mobi6Book, private val epub: KindleEpub) {
    private class Heading(val depth: Int, val label: String, val href: String?, val children: List<Heading> = emptyList())

    private val files = List(book.sectionCount) { "s%04d.html".format(it + 1) }

    /** The section holding the book's own contents page, which its guide points to. */
    private val contentsSection: Int? = GUIDE_ENTRY.findAll(book.text(0, anchored = false))
        .firstOrNull { m -> GUIDE_TYPE.find(m.value)?.groupValues?.get(1).orEmpty().split(WHITESPACE).any { it.equals("toc", ignoreCase = true) } }
        ?.let { POSITION.find(it.value)?.groupValues?.get(1)?.toIntOrNull() }
        ?.let { book.sectionOf(it) }

    /**
     * The web reader reads the first section and the contents page before it
     * knows where links lead, and keeps them like that. They get no anchors
     * here either, or places in them would differ; a link into one leads to
     * its top.
     */
    private fun hasAnchors(section: Int) = section != 0 && section != contentsSection

    fun write() {
        epub.start()
        container.header.coverResource?.let { epub.resource(it) }
        // No document type: the web reader has none either, and with one a table inside a paragraph is read differently.
        repeat(book.sectionCount) { i -> epub.put("text/${files[i]}", STYLE + withLinks(book.text(i, hasAnchors(i)))) }
        epub.finish(files.map { KindleEpub.Section(it) }, contentsPage().ifEmpty { chapterIndex() })
    }

    private fun target(position: String): String? =
        position.toIntOrNull()?.let { book.sectionOf(it) }?.let { if (hasAnchors(it)) "${files[it]}#filepos$position" else files[it] }

    /** Gives links and pictures the address a browser understands. Attributes only: see [Mobi6Book]. */
    private fun withLinks(text: String): String = LINK_OR_IMAGE.replace(text) { m ->
        val tag = m.value
        if (m.groupValues[1].equals("a", ignoreCase = true)) {
            POSITION.find(tag)?.let { withAttribute(tag, "href", target(it.groupValues[1]) ?: "#") } ?: tag
        } else {
            val number = IMAGE_NUMBER.find(tag)?.groupValues?.get(1)?.toIntOrNull()
            number?.let { epub.resource(it - 1) }?.let { withAttribute(tag, "src", it) } ?: tag
        }
    }

    private fun withAttribute(tag: String, name: String, value: String): String {
        val bare = Regex("\\s$name\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s>]*)", RegexOption.IGNORE_CASE).replace(tag, "")
        val at = 1 + TAG_NAME.find(bare, 1)!!.value.length
        return bare.substring(0, at) + " $name=\"${escapeXml(value)}\"" + bare.substring(at)
    }

    // ── Contents ──────────────────────────────────────────────────────────

    /** The links of the book's own contents page. Lists and quotes inside it give the levels. */
    private fun contentsPage(): List<KindleEpub.TocEntry> {
        val page = contentsSection ?: return emptyList()
        var depth = 0
        return CONTENTS_LINE.findAll(book.text(page, anchored = false)).mapNotNull { m ->
            if (m.groupValues[2].isEmpty()) {
                depth = maxOf(0, depth + if (m.groupValues[1].isEmpty()) 1 else -1)
                return@mapNotNull null
            }
            val label = unescapeHtml(ANY_TAG.replace(m.groupValues[3], " ")).replace(WHITESPACE, " ").trim()
            val position = POSITION.find(m.groupValues[2])?.groupValues?.get(1)
            if (label.isEmpty() || position == null) null else Heading(depth, label, target(position))
        }.take(MAX_ENTRIES).toList().let(::tree)
    }

    /** The chapter index some books carry, for those without a contents page. */
    private fun chapterIndex(): List<KindleEpub.TocEntry> = try {
        val entries = container.header.contentsIndex?.let { MobiIndex(container, it) }?.let { index ->
            index.entries.take(MAX_ENTRIES).map { e ->
                val label = unescapeHtml(index.string(e.value(3)).orEmpty()).trim()
                val section = e.value(1)?.let { book.sectionOf(it) }
                val anchor = e.value(1)?.let { book.anchorAt(it) }?.takeIf { section != null && hasAnchors(section) }?.let { "#filepos$it" }.orEmpty()
                Triple(e, label, section?.let { files[it] + anchor })
            }
        }.orEmpty()
        if (entries.any { it.first.value(21) != null }) {
            // Stored level by level, each entry naming the one it belongs under.
            val children = entries.indices.groupBy { entries[it].first.value(21) }
            fun under(parent: Int?, depth: Int): List<KindleEpub.TocEntry> = children[parent].orEmpty().filter { it != parent }.mapNotNull { i ->
                val (_, label, href) = entries[i]
                if (label.isEmpty() || href == null) null
                else KindleEpub.TocEntry(label, href, if (depth < MAX_DEPTH) under(i, depth + 1) else emptyList())
            }
            under(null, 1)
        } else {
            tree(entries.mapNotNull { (e, label, href) -> if (label.isEmpty() || href == null) null else Heading(e.value(4) ?: 0, label, href) })
        }
    } catch (_: KindleBookException) {
        // A book without usable contents can still be read.
        emptyList()
    }

    private fun tree(headings: List<Heading>): List<KindleEpub.TocEntry> {
        class Node(val heading: Heading, val children: MutableList<Node> = mutableListOf())
        val top = mutableListOf<Node>()
        val open = ArrayDeque<Node>()
        for (heading in headings) {
            while (open.isNotEmpty() && (open.last().heading.depth >= heading.depth || open.size >= MAX_DEPTH)) open.removeLast()
            val node = Node(heading)
            (open.lastOrNull()?.children ?: top) += node
            open += node
        }
        fun entries(nodes: List<Node>): List<KindleEpub.TocEntry> =
            nodes.map { KindleEpub.TocEntry(it.heading.label, it.heading.href, entries(it.children)) }
        return entries(top)
    }

    private companion object {
        const val MAX_ENTRIES = 20_000
        const val MAX_DEPTH = 8

        /** These books have no style sheets, and count on a quote being set in only a little. The web reader adds the same. */
        const val STYLE = "<style>blockquote { margin-block: 0; margin-inline: 1em 0; }</style>"

        val LINK_OR_IMAGE = Regex("<(a|img)\\s[^<>]*>", RegexOption.IGNORE_CASE)
        val TAG_NAME = Regex("[^\\s/>]+")
        val POSITION = Regex("\\sfilepos\\s*=\\s*[\"']?(\\d+)", RegexOption.IGNORE_CASE)
        val IMAGE_NUMBER = Regex("\\srecindex\\s*=\\s*[\"']?(\\d+)", RegexOption.IGNORE_CASE)
        val GUIDE_ENTRY = Regex("<reference\\s[^<>]*>", RegexOption.IGNORE_CASE)
        val GUIDE_TYPE = Regex("\\stype\\s*=\\s*[\"']?([^\"'>]*)", RegexOption.IGNORE_CASE)
        val CONTENTS_LINE = Regex("<(/?)(?:blockquote|ul|ol)\\b[^<>]*>|<a(\\s[^<>]*)>((?:(?!<a[\\s>]).)*?)</a\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val ANY_TAG = Regex("<[^<>]*>")
        val WHITESPACE = Regex("\\s+")
    }
}
