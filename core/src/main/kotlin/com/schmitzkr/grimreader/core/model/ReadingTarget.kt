package com.schmitzkr.grimreader.core.model

/** The reader a book opens in. */
sealed interface ReadingTarget {
    /** The EPUB reader; a null [fileId] leaves the choice of file to it. */
    data class Ebook(val fileId: Long?) : ReadingTarget
    data class Pages(val format: PageFormat) : ReadingTarget
}

/** Where "Read" leads for a book loaded with its files, or null when no reader here can show it. */
val Book.readingTarget: ReadingTarget?
    get() {
        val ebook = fileOfType("EPUB") ?: fileOfType("FB2") ?: kindleToRead?.takeIf { it.isPrimary && it.bookType == "AZW3" }
        if (ebook != null || primaryFileType == "EPUB") return ReadingTarget.Ebook(ebook?.id)
        PageFormat.entries
            .firstOrNull { primaryFileType == it.bookType || fileIdFor(it) != null }
            ?.let { return ReadingTarget.Pages(it) }
        // MOBI last: whether it opens here depends on what is inside.
        return kindleToRead?.let { ReadingTarget.Ebook(it.id) }
    }

/**
 * Whether the app reads [file] itself. A book keeps one place, and it means
 * nothing in another edition of the text, so a Kindle file beside an EPUB
 * or FB2 is left to other apps.
 */
fun Book.reads(file: BookFile): Boolean = file.reader != null && (!file.isKindle || file.id == kindleToRead?.id)

private val Book.kindleToRead: BookFile?
    get() = (fileOfType("AZW3") ?: fileOfType("MOBI")).takeIf { fileOfType("EPUB") == null && fileOfType("FB2") == null }

private fun Book.fileOfType(type: String): BookFile? {
    val matches = files.filter { it.bookType == type }
    return matches.firstOrNull { it.isPrimary } ?: matches.firstOrNull()
}

/**
 * Whether to offer "Continue reading" on a book from a list, which comes
 * without its files. An audiobook listed among books to read has an ebook
 * too, of a kind only the full book tells.
 */
val Book.mayContinueReading: Boolean
    get() = primaryFileType in setOf("EPUB", "FB2", "AZW3", "MOBI", "PDF", "CBX", "AUDIOBOOK")
