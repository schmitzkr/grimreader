package com.schmitzkr.grimreader.ui.reader

import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Most pixels a decoded page may have. Android refuses to draw a bitmap
 * over 100 MB, which at 4 bytes a pixel is 26.2 million; this stays under.
 */
const val MAX_PAGE_PIXELS = 25_000_000

/** Longest side a decoded page may have, the usual limit of a GPU texture. */
const val MAX_PAGE_SIDE = 16384

/** How far the other side of a page decoded [side] px along one may go, within both limits. */
fun otherSideLimit(side: Int, maxSide: Int = MAX_PAGE_SIDE): Int =
    min(maxSide, MAX_PAGE_PIXELS / side.coerceAtLeast(1)).coerceAtLeast(1)

/**
 * The size to decode a page at to fill [shown] px. A page about to lose its
 * margins is decoded a little larger, as what is left is then enlarged to
 * fill the same space and would look soft.
 */
fun decodeSide(shown: Int, trim: Boolean): Int = if (trim) (shown * TRIM_OVERSAMPLE).roundToInt() else shown

/** Makes up for margins of a tenth of the page on either side. */
private const val TRIM_OVERSAMPLE = 1.25f

/**
 * Most pixels each page of a pair may have: two pages share one page's
 * budget, so a screen of two costs no more memory than a screen of one.
 */
const val MAX_SPREAD_PAGE_PIXELS = MAX_PAGE_PIXELS / 2

/** As [otherSideLimit], for one page of a pair. */
fun spreadOtherSideLimit(side: Int, maxSide: Int = MAX_PAGE_SIDE): Int =
    min(maxSide, MAX_SPREAD_PAGE_PIXELS / side.coerceAtLeast(1)).coerceAtLeast(1)
