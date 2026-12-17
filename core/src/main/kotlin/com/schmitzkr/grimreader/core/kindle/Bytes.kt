package com.schmitzkr.grimreader.core.kindle

// Big-endian reads that treat anything out of range as a damaged book.

internal fun ByteArray.u8(at: Int): Int = if (at in indices) this[at].toInt() and 0xff else damaged()

internal fun ByteArray.u16(at: Int): Int = (u8(at) shl 8) or u8(at + 1)

internal fun ByteArray.u32(at: Int): Long = (u16(at).toLong() shl 16) or u16(at + 2).toLong()

/** A 32-bit offset or count, which no valid book needs the top bit for. */
internal fun ByteArray.int(at: Int): Int = u32(at).let { if (it > Int.MAX_VALUE) damaged() else it.toInt() }

/** A 32-bit record number, or null for the all-ones that means "none". */
internal fun ByteArray.recordNumber(at: Int): Int? = if (at + 4 > size || u32(at) == 0xffffffffL) null else int(at)

internal fun ByteArray.cut(from: Int, until: Int): ByteArray =
    if (from < 0 || until < from || until > size) damaged() else copyOfRange(from, until)

internal fun ByteArray.hasMagic(magic: String, at: Int = 0): Boolean =
    at >= 0 && at + magic.length <= size && magic.indices.all { this[at + it] == magic[it].code.toByte() }

/** A variable-length number: seven bits a byte, the last byte marked by its top bit. */
internal class VarInts(private val bytes: ByteArray, var position: Int) {
    fun next(): Int {
        var value = 0
        repeat(4) {
            val b = bytes.u8(position++)
            value = (value shl 7) or (b and 0x7f)
            if (b and 0x80 != 0) return value
        }
        return value
    }
}
