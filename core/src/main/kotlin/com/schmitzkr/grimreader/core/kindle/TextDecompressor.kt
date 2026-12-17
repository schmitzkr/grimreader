package com.schmitzkr.grimreader.core.kindle

import java.io.ByteArrayOutputStream

/** Unpacks one text record. */
internal fun interface TextDecompressor {
    fun unpack(record: ByteArray): ByteArray

    companion object {
        /** Text records hold 4 KB; a record that grows far past that was made to exhaust memory. */
        const val MAX_RECORD_BYTES = 1 shl 20
    }
}

/** PalmDOC: plain bytes, "space plus letter" bytes and short copies from earlier in the record. */
internal object PalmDoc : TextDecompressor {
    override fun unpack(record: ByteArray): ByteArray {
        var out = ByteArray(8192)
        var n = 0
        fun add(b: Int) {
            if (n == out.size) {
                if (n >= TextDecompressor.MAX_RECORD_BYTES) damaged()
                out = out.copyOf(n * 2)
            }
            out[n++] = b.toByte()
        }
        var i = 0
        while (i < record.size) {
            val b = record.u8(i++)
            when {
                b in 1..8 -> repeat(b) { add(record.u8(i++)) }
                b < 0x80 -> add(b)
                b >= 0xc0 -> { add(' '.code); add(b xor 0x80) }
                else -> {
                    val pair = (b shl 8) or record.u8(i++)
                    val distance = (pair and 0x3fff) shr 3
                    if (distance == 0 || distance > n) damaged()
                    repeat((pair and 7) + 3) { add(out[n - distance].toInt()) }
                }
            }
        }
        return out.copyOf(n)
    }
}

/**
 * HUFF/CDIC: Huffman codes for phrases, which may themselves be coded the
 * same way. [records] are the HUFF record and the CDIC records after it.
 */
internal class HuffCdic(records: List<ByteArray>) : TextDecompressor {
    private class Phrase(val bytes: ByteArray, val plain: Boolean)

    /** By the first 8 bits: the code length, whether those bits settle it, and the highest code of that length. */
    private val byFirstByte: LongArray
    private val lowest = LongArray(33)
    private val highest = LongArray(33)
    private val phrases = ArrayList<Phrase>()

    init {
        val huff = records.firstOrNull()?.takeIf { it.hasMagic("HUFF") } ?: damaged()
        val first = huff.int(8)
        val byLength = huff.int(12)
        byFirstByte = LongArray(256) { huff.u32(first + it * 4) }
        for (length in 1..32) {
            lowest[length] = huff.u32(byLength + (length - 1) * 8)
            highest[length] = huff.u32(byLength + (length - 1) * 8 + 4)
        }
        for (cdic in records.drop(1)) {
            if (!cdic.hasMagic("CDIC")) damaged()
            val start = cdic.int(4)
            val total = cdic.int(8)
            val bits = cdic.int(12)
            if (bits > 16) damaged()
            val count = minOf(1 shl bits, total - phrases.size)
            for (i in 0 until count) {
                val at = start + cdic.u16(start + i * 2)
                val header = cdic.u16(at)
                phrases += Phrase(cdic.cut(at + 2, at + 2 + (header and 0x7fff)), plain = header and 0x8000 != 0)
            }
        }
    }

    private var codesRead = 0

    override fun unpack(record: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8192)
        codesRead = 0
        unpack(record, out, 0)
        return out.toByteArray()
    }

    private fun unpack(data: ByteArray, out: ByteArrayOutputStream, depth: Int) {
        // A phrase that leads back to itself would never end.
        if (depth > MAX_DEPTH) damaged()
        val end = data.size * 8
        var bit = 0
        while (bit < end) {
            // Phrases of nothing but empty phrases double the work at every level without any output.
            if (++codesRead > MAX_CODES) damaged()
            val window = window(data, bit)
            val entry = byFirstByte[(window ushr 24).toInt()]
            var length = (entry and 0x1f).toInt()
            if (length == 0) damaged()
            var high = entry ushr 8
            if (entry and 0x80 == 0L) {
                while (length <= 32 && (window ushr (32 - length)) < lowest[length]) length++
                if (length > 32) damaged()
                high = highest[length]
            }
            bit += length
            // The last byte is padded with bits that start a code but don't finish it.
            if (bit > end) break
            val index = high - (window ushr (32 - length))
            val phrase = phrases.getOrNull(if (index in 0..Int.MAX_VALUE) index.toInt() else -1) ?: damaged()
            if (phrase.plain) out.write(phrase.bytes, 0, phrase.bytes.size) else unpack(phrase.bytes, out, depth + 1)
            if (out.size() > TextDecompressor.MAX_RECORD_BYTES) damaged()
        }
    }

    /** The 32 bits from [bit] on, zeros past the end. */
    private fun window(data: ByteArray, bit: Int): Long {
        var value = 0L
        val start = bit shr 3
        for (i in start..start + 4) value = (value shl 8) or (if (i < data.size) data[i].toLong() and 0xff else 0L)
        return (value ushr (8 - (bit and 7))) and 0xffffffffL
    }

    private companion object {
        const val MAX_DEPTH = 32
        /** For one record, which normally unpacks to 4096 bytes. */
        const val MAX_CODES = 1 shl 16
    }
}
