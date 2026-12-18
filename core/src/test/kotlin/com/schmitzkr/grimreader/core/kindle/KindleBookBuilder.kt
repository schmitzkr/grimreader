package com.schmitzkr.grimreader.core.kindle

import java.io.ByteArrayOutputStream
import java.io.File

/** Writes just enough of a KF8 book to read it back: real books can't go in the repository. */
internal class KindleBookBuilder {
    class Fragment(val insertAt: Int, val markup: String)
    class Section(val skeleton: String, val fragments: List<Fragment>)
    class Contents(val label: String, val fragment: Int, val offset: Int, val parent: Int? = null)

    var sections = listOf<Section>()
    /** Style sheets and drawings, numbered from 1 in links. */
    var parts = listOf<String>()
    /** Images and fonts, numbered from 1 in links. */
    var resources = listOf<ByteArray>()
    var contents = listOf<Contents>()
    var extras = listOf(503 to "A &amp; B".toByteArray(), 100 to "Ann Writer".toByteArray())
    var encryption = 0
    var compression = 1
    var pack: (ByteArray) -> ByteArray = { it }
    var huffRecords = listOf<ByteArray>()
    var trailerFlags = 0
    var trailer = ByteArray(0)
    /** Puts an old-format copy of the book first, as many MOBI files have. */
    var afterOldCopy = false
    var version = 8

    fun section(before: String, after: String, vararg pieces: String) {
        val at = sections.sumOf { s -> s.skeleton.length + s.fragments.sumOf { it.markup.length } } + before.length
        var insert = at
        sections = sections + Section(before + after, pieces.map { p -> Fragment(insert, p).also { insert += p.length } })
    }

    /** The whole text of a book in the older format, in place of [sections]. */
    var oldText: ByteArray? = null
    var codepage = 65001

    /** An entry of the older format's chapter index; [parent] is the number of the entry it belongs under. */
    class Chapter(val label: String, val position: Int, val depth: Int = 0, val parent: Int? = null)
    var chapters = listOf<Chapter>()

    private fun writeOld(file: File, text: ByteArray) {
        val records = mutableListOf<ByteArray>()
        val chunks = text.toList().chunked(4096).map { pack(it.toByteArray()) + trailer }
        records += chunks
        fun add(more: List<ByteArray>): Int = (records.size + 1).also { records += more }
        val huff = if (huffRecords.isEmpty()) NONE else add(huffRecords)
        val chapterIndex = if (chapters.isEmpty()) NONE else {
            val strings = ByteArrayOutputStream()
            val entries = chapters.mapIndexed { i, c ->
                val at = strings.size()
                strings.write(varint(c.label.toByteArray().size) + c.label.toByteArray())
                "%03d".format(i) to bytes(if (c.parent == null) 7 else 15) + varint(c.position) + varint(at) + varint(c.depth) + (c.parent?.let { varint(it) } ?: bytes())
            }
            add(index(listOf(tag(1, 1, 1), tag(3, 1, 2), tag(4, 1, 4), tag(21, 1, 8)), entries, strings.toByteArray() + ByteArray(3)))
        }
        val head = header(version, chunks.size, NONE, NONE, chapterIndex, NONE, huff, records.size + 1)
        writeRecords(file, listOf(head) + records + resources)
    }

    fun write(file: File) {
        oldText?.let { return writeOld(file, it) }
        val text = ByteArrayOutputStream()
        val skeletons = mutableListOf<Pair<String, ByteArray>>()
        val fragments = mutableListOf<Pair<String, ByteArray>>()
        sections.forEachIndexed { i, s ->
            val start = text.size()
            text.write(s.skeleton.toByteArray())
            // Tag 1 (count) and tag 6 (start and length), both stored twice over.
            val n = s.fragments.size
            skeletons += "SKEL%010d".format(i) to bytes(0x0a) + varint(n) + varint(n) + varint(start) + varint(s.skeleton.toByteArray().size) + varint(start) + varint(s.skeleton.toByteArray().size)
            var offset = 0
            for (f in s.fragments) {
                val b = f.markup.toByteArray()
                text.write(b)
                fragments += "%010d".format(f.insertAt) to bytes(0x0f) + varint(0) + varint(i) + varint(fragments.size) + varint(offset) + varint(b.size)
                offset += b.size
            }
        }
        val ranges = mutableListOf(0 to text.size())
        for (p in parts) { val start = text.size(); text.write(p.toByteArray()); ranges += start to text.size() }

        val records = mutableListOf<ByteArray>()
        val chunks = text.toByteArray().toList().chunked(4096).map { pack(it.toByteArray()) + trailer }
        records += chunks
        fun add(more: List<ByteArray>): Int = (records.size + 1).also { records += more }
        val huff = if (huffRecords.isEmpty()) NONE else add(huffRecords)
        val skeletonIndex = add(index(listOf(tag(1, 1, 3), tag(6, 2, 12)), skeletons))
        val fragmentIndex = add(index(listOf(tag(2, 1, 1), tag(3, 1, 2), tag(4, 1, 4), tag(6, 2, 8)), fragments))
        val contentsIndex = if (contents.isEmpty()) NONE else {
            val strings = ByteArrayOutputStream()
            val entries = contents.mapIndexed { i, c ->
                val at = strings.size()
                strings.write(varint(c.label.toByteArray().size) + c.label.toByteArray())
                "%03d".format(i) to bytes(if (c.parent == null) 3 else 7) + varint(at) + varint(c.fragment) + varint(c.offset) + (c.parent?.let { varint(it) } ?: bytes())
            }
            add(index(listOf(tag(3, 1, 1), tag(6, 2, 2), tag(21, 1, 4)), entries, strings.toByteArray() + ByteArray(3)))
        }
        val partsTable = add(listOf("FDST".toByteArray() + int(12) + int(ranges.size) + ranges.map { int(it.first) + int(it.second) }.join()))
        val old = if (afterOldCopy) listOf(header(6, 0, NONE, NONE, NONE, NONE, NONE, 1, boundary = 2), "BOUNDARY".toByteArray()) else emptyList()
        val firstResource = records.size + 1 + old.size
        val head = header(version, chunks.size, skeletonIndex, fragmentIndex, contentsIndex, partsTable, huff, firstResource)
        if (old.isNotEmpty()) old[0].let { int(firstResource).copyInto(it, 108) }
        writeRecords(file, old + listOf(head) + records + resources)
    }

    private fun header(version: Int, textRecords: Int, skeletons: Int, fragments: Int, contents: Int, parts: Int, huff: Int, firstResource: Int, boundary: Int? = null): ByteArray {
        val h = ByteArray(264)
        fun put(at: Int, value: ByteArray) = value.copyInto(h, at)
        put(0, short(compression)); put(8, short(textRecords)); put(10, short(4096)); put(12, short(encryption))
        put(16, "MOBI".toByteArray()); put(20, int(248)); put(28, int(codepage)); put(32, int(77)); put(36, int(version))
        put(108, int(firstResource)); put(112, int(huff)); put(116, int(huffRecords.size)); put(128, int(0x40))
        put(192, int(parts)); put(240, int(trailerFlags)); put(244, int(contents)); put(248, int(fragments)); put(252, int(skeletons))
        val all = extras + listOfNotNull(boundary?.let { 121 to int(it) })
        return h + "EXTH".toByteArray() + int(0) + int(all.size) + all.map { (type, v) -> int(type) + int(v.size + 8) + v }.join()
    }

    private fun tag(number: Int, values: Int, mask: Int) = bytes(number, values, mask, 0)

    private fun index(tags: List<ByteArray>, entries: List<Pair<String, ByteArray>>, strings: ByteArray? = null): List<ByteArray> {
        val tagx = "TAGX".toByteArray() + int(12 + (tags.size + 1) * 4) + int(1) + tags.join() + bytes(0, 0, 0, 1)
        val head = ByteArray(192).also {
            "INDX".toByteArray().copyInto(it); int(192).copyInto(it, 4); int(1).copyInto(it, 24); int(65001).copyInto(it, 28)
            int(if (strings == null) 0 else 1).copyInto(it, 52)
        } + tagx
        val body = ByteArrayOutputStream()
        val offsets = entries.map { (name, values) ->
            (192 + body.size()).also { body.write(bytes(name.length) + name.toByteArray() + values) }
        }
        val record = ByteArray(192).also {
            "INDX".toByteArray().copyInto(it); int(192).copyInto(it, 4)
            int(192 + body.size()).copyInto(it, 20); int(entries.size).copyInto(it, 24)
        } + body.toByteArray() + "IDXT".toByteArray() + offsets.map { short(it) }.join()
        return listOfNotNull(head, record, strings)
    }

    companion object {
        const val NONE = -1

        fun writeRecords(file: File, records: List<ByteArray>) {
            val head = ByteArray(78)
            "BOOKMOBI".toByteArray().copyInto(head, 60)
            short(records.size).copyInto(head, 76)
            var at = 78 + records.size * 8
            val table = records.map { r -> (int(at) + int(0)).also { at += r.size } }.join()
            file.writeBytes(head + table + records.join())
        }

        fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
        fun short(v: Int) = bytes(v shr 8, v)
        fun int(v: Int) = bytes(v shr 24, v shr 16, v shr 8, v)
        fun varint(v: Int): ByteArray {
            var rest = v
            var out = bytes((rest and 0x7f) or 0x80)
            rest = rest shr 7
            while (rest > 0) { out = bytes(rest and 0x7f) + out; rest = rest shr 7 }
            return out
        }
        fun List<ByteArray>.join(): ByteArray = ByteArrayOutputStream().also { o -> forEach(o::write) }.toByteArray()
    }
}
