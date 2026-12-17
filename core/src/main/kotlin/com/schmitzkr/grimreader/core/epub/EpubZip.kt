package com.schmitzkr.grimreader.core.epub

import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The fixed start of every EPUB; its package document then goes to [EPUB_PACKAGE]. */
internal fun ZipOutputStream.startEpub() {
    val mimetype = "application/epub+zip".toByteArray()
    putNextEntry(ZipEntry("mimetype").apply {
        method = ZipEntry.STORED
        size = mimetype.size.toLong()
        compressedSize = size
        crc = CRC32().apply { update(mimetype) }.value
    })
    write(mimetype)
    closeEntry()
    put("META-INF/container.xml", CONTAINER)
}

internal fun ZipOutputStream.put(name: String, text: String) = put(name, text.toByteArray())

internal fun ZipOutputStream.put(name: String, bytes: ByteArray) {
    putNextEntry(ZipEntry(name))
    write(bytes)
    closeEntry()
}

/** Characters XML can't hold at all, even escaped, are left out. */
internal fun escapeXml(s: String): String = buildString(s.length) {
    for (ch in s) when (ch) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '"' -> append("&quot;")
        else -> if (ch >= ' ' && ch < '\uFFFE' || ch in "\t\n\r") append(ch)
    }
}

internal const val EPUB_PACKAGE = "OEBPS/content.opf"

private const val CONTAINER = """<?xml version="1.0" encoding="utf-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>
"""
