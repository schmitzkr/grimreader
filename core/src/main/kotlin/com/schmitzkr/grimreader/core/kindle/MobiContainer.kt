package com.schmitzkr.grimreader.core.kindle

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.zip.Inflater

/**
 * The container AZW3 and MOBI share: numbered records, of which the first
 * describes the book, the next ones hold its packed text, and later ones its
 * indexes, images and fonts. Records are read one at a time, so a book full
 * of pictures is never in memory as a whole.
 */
internal class MobiContainer(file: File) : Closeable {
    private val input = RandomAccessFile(file, "r")
    private val fileLength = input.length()
    private val offsets: LongArray

    /** Where this book's records start: past the old-format copy in a file that holds both. */
    private var base = 0

    /** Images and fonts are numbered from here, the same for both copies. */
    private val firstResource: Int?

    val header: MobiHeader

    init {
        try {
            val head = read(0, PDB_HEADER_BYTES)
            if (!head.hasMagic("BOOKMOBI", 60)) damaged()
            val count = head.u16(76)
            val table = read(PDB_HEADER_BYTES.toLong(), count * 8)
            offsets = LongArray(count + 1) { if (it < count) table.u32(it * 8) else fileLength }
            val first = MobiHeader(record(0))
            firstResource = first.firstResource
            val newer = first.newerCopyAt?.takeIf { first.version < KF8 }
            header = if (newer != null && newer < count && newer > 0 && record(newer - 1).hasMagic("BOUNDARY")) {
                base = newer
                MobiHeader(record(0))
            } else {
                first
            }
            if (first.encryption != 0 || header.encryption != 0) throw KindleBookException(KindleBookException.Reason.PROTECTED)
            if (header.version < KF8) throw KindleBookException(KindleBookException.Reason.OLD_FORMAT)
        } catch (e: Throwable) {
            input.close()
            throw e
        }
    }

    private fun read(at: Long, length: Int): ByteArray {
        if (at < 0 || length < 0 || at + length > fileLength) damaged()
        return ByteArray(length).also { input.seek(at); input.readFully(it) }
    }

    private fun absolute(number: Int): ByteArray {
        if (number < 0 || number >= offsets.size - 1) damaged()
        val length = offsets[number + 1] - offsets[number]
        if (length !in 0..MAX_RECORD_BYTES) damaged()
        return read(offsets[number], length.toInt())
    }

    fun record(number: Int): ByteArray = absolute(base + number)

    /** The book's whole text, unpacked: markup first, then the other parts the FDST record points out. */
    fun text(maxBytes: Long): ByteArray {
        val unpack = when (header.compression) {
            1 -> TextDecompressor { it }
            2 -> PalmDoc
            17480 -> HuffCdic(List(header.huffRecordCount) { record((header.firstHuffRecord ?: damaged()) + it) })
            else -> damaged()
        }
        val out = ByteArrayOutputStream()
        for (i in 1..header.textRecordCount) {
            out.write(unpack.unpack(withoutTrailers(record(i))))
            if (out.size() > maxBytes) throw KindleBookException(KindleBookException.Reason.TOO_LARGE)
        }
        return out.toByteArray()
    }

    /** Records can end with extra data that isn't text; each flag bit adds one piece. */
    private fun withoutTrailers(record: ByteArray): ByteArray {
        var end = record.size
        var flags = header.trailerFlags ushr 1
        while (flags != 0) {
            if (flags and 1 != 0) {
                // The size is written backwards from the end, and counts itself.
                var size = 0
                for (i in maxOf(0, end - 4) until end) {
                    val b = record.u8(i)
                    if (b and 0x80 != 0) size = 0
                    size = (size shl 7) or (b and 0x7f)
                }
                end -= size
                if (end < 0) damaged()
            }
            flags = flags ushr 1
        }
        if (header.trailerFlags and 1 != 0 && end > 0) end -= (record.u8(end - 1) and 3) + 1
        return record.cut(0, end)
    }

    /** Image or font [number], counted from 0, or null when it isn't there or can't be used. */
    fun resource(number: Int): ByteArray? = try {
        val bytes = absolute((firstResource ?: damaged()) + number)
        if (bytes.hasMagic("FONT")) font(bytes) else bytes
    } catch (_: KindleBookException) {
        null
    }

    private fun font(record: ByteArray): ByteArray? {
        val size = record.int(4)
        val flags = record.int(8)
        val data = record.cut(record.int(12), record.size)
        if (flags and 2 != 0) {
            val key = record.cut(record.int(20), record.int(20) + record.int(16))
            if (key.isEmpty()) return null
            // Only the start of a font is scrambled.
            for (i in 0 until minOf(data.size, if (key.size == 16) 1024 else 1040)) {
                data[i] = (data[i].toInt() xor key[i % key.size].toInt()).toByte()
            }
        }
        if (flags and 1 == 0) return data
        if (size > MAX_FONT_BYTES) return null
        val out = ByteArray(size)
        val inflater = Inflater()
        return try {
            inflater.setInput(data)
            var n = 0
            while (n < size) {
                val got = inflater.inflate(out, n, size - n)
                if (got == 0) break
                n += got
            }
            out.takeIf { n == size }
        } catch (_: java.util.zip.DataFormatException) {
            null
        } finally {
            inflater.end()
        }
    }

    override fun close() = input.close()

    private companion object {
        const val KF8 = 8
        const val PDB_HEADER_BYTES = 78
        const val MAX_RECORD_BYTES = 64L * 1024 * 1024
        const val MAX_FONT_BYTES = 32 * 1024 * 1024
    }
}

/** The fields of a book's first record that matter for showing it. */
internal class MobiHeader(private val record: ByteArray) {
    init {
        if (!record.hasMagic("MOBI", 16)) damaged()
    }

    private val length = record.int(20)
    val compression = record.u16(0)
    val textRecordCount = record.u16(8)
    val encryption = record.u16(12)
    val charset: Charset = if (record.int(28) == 1252) Charset.forName("windows-1252") else Charsets.UTF_8
    val version = record.int(36)
    val uid = record.u32(32)
    val firstResource = record.recordNumber(108)
    val firstHuffRecord = record.recordNumber(112)
    val huffRecordCount = record.int(116).also { if (it > 0xffff) damaged() }

    /** Fields past the header's own length are absent in older books. */
    private fun optional(at: Int): Int? = if (at + 4 <= length + 16) record.recordNumber(at) else null

    val trailerFlags = optional(240) ?: 0
    val contentsIndex = optional(244)
    val partsTable = optional(192)
    val fragmentIndex = optional(248)
    val skeletonIndex = optional(252)

    /** Title, authors and the like, by EXTH record type. */
    private val extras: Map<Int, List<ByteArray>> = buildMap<Int, MutableList<ByteArray>> {
        if (record.int(128) and 0x40 == 0) return@buildMap
        var at = length + 16
        if (!record.hasMagic("EXTH", at)) return@buildMap
        val count = record.int(at + 8)
        at += 12
        for (i in 0 until count) {
            val size = record.int(at + 4)
            if (size < 8) damaged()
            getOrPut(record.int(at)) { mutableListOf() } += record.cut(at + 8, at + size)
            at += size
        }
    }

    private fun texts(type: Int): List<String> =
        extras[type].orEmpty().map { unescapeHtml(String(it, charset)).trim() }.filter { it.isNotEmpty() }

    private fun number(type: Int): Int? = extras[type]?.firstOrNull()?.takeIf { it.size == 4 }?.recordNumber(0)

    val title: String = texts(503).firstOrNull()
        ?: unescapeHtml(String(record.cut(record.int(84), record.int(84) + record.int(88)), charset)).trim().ifEmpty { "Untitled" }
    val authors = texts(100)
    val language = texts(524).firstOrNull() ?: "en"
    val rightToLeft = texts(527).firstOrNull() == "rtl"
    val coverResource = number(201)

    /** In a file that holds both formats, the record the newer copy starts at. */
    val newerCopyAt = number(121)
}

private val HTML_ENTITY = Regex("&(#[xX][0-9a-fA-F]{1,6}|#[0-9]{1,7}|amp|lt|gt|quot|apos|nbsp);")

/** Names and titles are stored as HTML. */
internal fun unescapeHtml(s: String): String = HTML_ENTITY.replace(s) { m ->
    val name = m.groupValues[1]
    when (name) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos" -> "'"
        "nbsp" -> "\u00a0"
        else -> {
            val code = if (name[1] in "xX") name.drop(2).toInt(16) else name.drop(1).toInt()
            if (Character.isValidCodePoint(code) && code != 0) String(Character.toChars(code)) else m.value
        }
    }
}
