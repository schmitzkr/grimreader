package com.schmitzkr.grimreader.ui.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import coil3.PlatformContext
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.maxBitmapSize
import coil3.request.transformations
import coil3.size.Dimension
import coil3.size.Size as CoilSize
import com.schmitzkr.grimreader.data.ComicFit
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The size of two pages side by side, scaled to the taller one's height so
 * they meet at the gutter as a printed book does. Pages decoded at different
 * scales (each to its own half of the screen) still come out in proportion.
 */
fun joinSpread(a: IntSize, b: IntSize): IntSize {
    if (a.width <= 0 || a.height <= 0) return b
    if (b.width <= 0 || b.height <= 0) return a
    val h = max(a.height, b.height)
    val w = a.width.toFloat() * h / a.height + b.width.toFloat() * h / b.height
    return IntSize(w.roundToInt().coerceAtLeast(1), h)
}

/** A portrait page's usual width / height, for a page whose size is not known yet. */
private const val PAGE_RATIO_GUESS = 0.7f

/**
 * Two comic pages side by side as one unit, zoomed and panned together
 * under [zoom]'s fit. [first] is the page read first: on the left, or on
 * the right reading right to left -- the row is simply laid out in the
 * reading direction.
 *
 * Each page is decoded to its own half of what the fit needs, within half
 * of a single page's pixel budget (see [MAX_SPREAD_PAGE_PIXELS]), so a
 * screen of two costs about what a screen of one does however large the
 * book's pages are.
 */
@Composable
fun ComicSpread(
    first: String,
    second: String,
    firstIndex: Int,
    zoom: PageZoomState,
    trim: Boolean,
    rtl: Boolean,
    knownRatios: Map<Int, Float>,
) {
    val context = LocalPlatformContext.current
    val box = zoom.box
    if (box == IntSize.Zero) return
    val firstRequest = remember(first, zoom.fit, box, trim) { spreadPageRequest(context, first, zoom.fit, box, trim) }
    val secondRequest = remember(second, zoom.fit, box, trim) { spreadPageRequest(context, second, zoom.fit, box, trim) }
    var firstSize by remember(firstRequest) { mutableStateOf<IntSize?>(null) }
    var secondSize by remember(secondRequest) { mutableStateOf<IntSize?>(null) }
    LaunchedEffect(firstSize, secondSize) {
        val a = firstSize ?: return@LaunchedEffect
        val b = secondSize ?: return@LaunchedEffect
        zoom.onImage(joinSpread(a, b))
    }
    // Each page's share of the width follows its shape: the decoded one once
    // loaded (trim may have changed it), the server's measurement before.
    fun ratio(size: IntSize?, index: Int) =
        size?.let { it.width.toFloat() / it.height } ?: knownRatios[index] ?: PAGE_RATIO_GUESS
    val firstWeight = ratio(firstSize, firstIndex).coerceAtLeast(0.05f)
    val secondWeight = ratio(secondSize, firstIndex + 1).coerceAtLeast(0.05f)
    val c = zoom.content
    val density = LocalDensity.current
    Box(with(density) { Modifier.requiredSize(c.width.toDp(), c.height.toDp()) }) {
        CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
            Row(Modifier.fillMaxSize()) {
                // Both pages lean on the gutter, so any space left over goes to the outside edges.
                AsyncImage(
                    model = firstRequest,
                    contentDescription = "Page ${firstIndex + 1}",
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterEnd,
                    onSuccess = { s -> s.result.image.let { if (it.width > 0 && it.height > 0) firstSize = IntSize(it.width, it.height) } },
                    modifier = Modifier.weight(firstWeight).fillMaxHeight(),
                )
                AsyncImage(
                    model = secondRequest,
                    contentDescription = "Page ${firstIndex + 2}",
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart,
                    onSuccess = { s -> s.result.image.let { if (it.width > 0 && it.height > 0) secondSize = IntSize(it.width, it.height) } },
                    modifier = Modifier.weight(secondWeight).fillMaxHeight(),
                )
            }
        }
    }
}

/**
 * One page of a pair, decoded for its half of the [box] under [fit]:
 * the screen's half width and full height, the half width alone, the
 * height alone, or the page's own size, each within the pair's budget.
 */
private fun spreadPageRequest(context: PlatformContext, url: String, fit: ComicFit, box: IntSize, trim: Boolean): ImageRequest {
    val b = ImageRequest.Builder(context).data(url)
    if (trim) b.transformations(TrimMarginsTransformation.All)
    val half = (box.width / 2).coerceAtLeast(1)
    when (fit) {
        ComicFit.SCREEN -> b.size(CoilSize(decodeSide(half, trim), decodeSide(box.height, trim)))
        ComicFit.WIDTH -> {
            val w = decodeSide(half, trim)
            b.size(CoilSize(Dimension(w), Dimension.Undefined)).maxBitmapSize(CoilSize(w, spreadOtherSideLimit(w)))
        }
        ComicFit.HEIGHT -> {
            val h = decodeSide(box.height, trim)
            b.size(CoilSize(Dimension.Undefined, Dimension(h))).maxBitmapSize(CoilSize(spreadOtherSideLimit(h, maxSide = 8192), h))
        }
        ComicFit.ORIGINAL -> {
            // The page's own size, within a square of the pair's budget, so no page goes over it.
            val side = sqrt(MAX_SPREAD_PAGE_PIXELS.toFloat()).toInt()
            b.size(CoilSize.ORIGINAL).maxBitmapSize(CoilSize(side, side))
        }
    }
    return b.build()
}
