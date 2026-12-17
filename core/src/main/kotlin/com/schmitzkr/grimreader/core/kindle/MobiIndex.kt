package com.schmitzkr.grimreader.core.kindle

/** One entry of an index: its name, and its values by tag. */
internal class IndexEntry(val name: String, private val tags: Map<Int, List<Int>>) {
    fun value(tag: Int, at: Int = 0): Int? = tags[tag]?.getOrNull(at)
    fun need(tag: Int, at: Int = 0): Int = value(tag, at) ?: damaged()
}

/**
 * An INDX table, the form all of a book's tables take: a header record that
 * says which tags entries have, records of entries, and records of strings
 * the entries refer to.
 */
internal class MobiIndex(book: MobiContainer, first: Int) {
    private class Tag(val number: Int, val valuesPerEntry: Int, val mask: Int, val endsControlByte: Boolean)

    val entries: List<IndexEntry>
    private val strings = HashMap<Int, String>()

    /** The string at [offset], or null when there is none. */
    fun string(offset: Int?): String? = offset?.let { strings[it] }

    init {
        val head = book.record(first)
        if (!head.hasMagic("INDX")) damaged()
        val recordCount = head.int(24)
        val charset = if (head.u32(28) == 1252L) charset("windows-1252") else Charsets.UTF_8
        val stringRecords = head.int(52)

        val tagx = head.int(4)
        if (!head.hasMagic("TAGX", tagx)) damaged()
        val controlBytes = head.int(tagx + 8)
        val tags = (tagx + 12 until tagx + head.int(tagx + 4) step 4).map {
            Tag(head.u8(it), head.u8(it + 1), head.u8(it + 2), head.u8(it + 3) and 1 != 0)
        }

        for (i in 0 until stringRecords) {
            val record = book.record(first + recordCount + 1 + i)
            val numbers = VarInts(record, 0)
            while (numbers.position < record.size) {
                val start = numbers.position
                // The record is padded at the end, which need not read as a length.
                if ((start until record.size).take(4).none { record.u8(it) and 0x80 != 0 }) break
                val length = numbers.next()
                if (numbers.position + length > record.size) break
                strings[i * STRING_RECORD_SPAN + start] = String(record, numbers.position, length, charset)
                numbers.position += length
            }
        }

        entries = (1..recordCount).flatMap { i ->
            val record = book.record(first + i)
            if (!record.hasMagic("INDX")) damaged()
            val table = record.int(20) + 4
            val count = record.int(24)
            if (count > record.size / 2) damaged()
            List(count) { entry(record, record.u16(table + it * 2), tags, controlBytes) }
        }
    }

    private fun entry(record: ByteArray, at: Int, tags: List<Tag>, controlBytes: Int): IndexEntry {
        val nameEnd = at + 1 + record.u8(at)
        val name = String(record.cut(at + 1, nameEnd), Charsets.ISO_8859_1)
        val numbers = VarInts(record, nameEnd + controlBytes)
        var control = nameEnd

        // The control bytes say how many values each tag has, or how many bytes of them; the values follow.
        class Pending(val tag: Tag, val count: Int, val bytes: Int?)
        val pending = mutableListOf<Pending>()
        for (tag in tags) {
            if (tag.endsControlByte) { control++; continue }
            if (tag.mask == 0) damaged()
            val bits = record.u8(control) and tag.mask
            when {
                bits == 0 -> {}
                bits == tag.mask && Integer.bitCount(tag.mask) > 1 -> pending += Pending(tag, 0, numbers.next())
                else -> pending += Pending(tag, (bits ushr Integer.numberOfTrailingZeros(tag.mask)) * tag.valuesPerEntry, null)
            }
        }
        val values = pending.associate { p ->
            p.tag.number to if (p.bytes == null) {
                List(p.count) { numbers.next() }
            } else {
                val end = numbers.position + p.bytes
                buildList { while (numbers.position < end) add(numbers.next()) }
            }
        }
        return IndexEntry(name, values)
    }

    private companion object {
        const val STRING_RECORD_SPAN = 0x10000
    }
}
