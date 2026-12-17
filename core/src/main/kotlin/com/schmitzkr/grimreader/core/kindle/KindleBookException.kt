package com.schmitzkr.grimreader.core.kindle

/**
 * Why a Kindle book can't be opened here, in words for the reader. Not an
 * IOException: the app reports those as a lost connection.
 */
class KindleBookException(val reason: Reason, cause: Throwable? = null) : Exception(reason.message, cause) {
    enum class Reason(val message: String) {
        PROTECTED("This book is copy-protected, so GrimReader can't open it."),
        DAMAGED("This book's file looks damaged, so GrimReader can't open it."),
        OLD_FORMAT("This book is in the older MOBI format, which GrimReader can't open yet."),
        TOO_LARGE("This book has too much text for GrimReader to open."),
    }
}

internal fun damaged(): Nothing = throw KindleBookException(KindleBookException.Reason.DAMAGED)
