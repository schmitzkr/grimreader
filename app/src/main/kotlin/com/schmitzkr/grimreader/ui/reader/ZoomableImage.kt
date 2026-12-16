package com.schmitzkr.grimreader.ui.reader

import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.schmitzkr.grimreader.data.ComicFit
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The size, in px, a decoded [image] is laid out at 1× under [fit] in a [box]. */
fun fitSize(fit: ComicFit, image: IntSize, box: IntSize): IntSize {
    if (image.width <= 0 || image.height <= 0 || box.width <= 0 || box.height <= 0) return box
    val sx = box.width.toFloat() / image.width
    val sy = box.height.toFloat() / image.height
    val s = when (fit) {
        ComicFit.SCREEN -> min(sx, sy)
        ComicFit.WIDTH -> sx
        ComicFit.HEIGHT -> sy
        ComicFit.ORIGINAL -> 1f
    }
    return IntSize((image.width * s).roundToInt().coerceAtLeast(1), (image.height * s).roundToInt().coerceAtLeast(1))
}

/**
 * One page's zoom and position. The page is laid out at its [content] size,
 * centred in the [box]; [scale] and [offset] move it from there. Under any
 * fit but the screen the page can be larger than the box at 1×, and then
 * it pans without zooming. Pans are clamped so the page never leaves the
 * box where it covers it, and stays centred where it doesn't.
 *
 * A page is placed at its start (top, and the left -- the right, reading
 * right to left) or its end, see [place]; until its image has loaded and
 * its size is known, that placement waits.
 */
@Stable
class PageZoomState(
    val fit: ComicFit = ComicFit.SCREEN,
    val rtl: Boolean = false,
    atEnd: Boolean = false,
) {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    var box by mutableStateOf(IntSize.Zero)
        private set
    /** The page's decoded size, once loaded; until then it is laid out to the box. */
    var image by mutableStateOf<IntSize?>(null)
        private set
    private var pending: Boolean? = atEnd
    /** The step under way, and where it is heading. */
    private var stepping: Job? = null
    private var goal: Offset? = null

    /** The page's size at 1×. */
    val content: IntSize get() = image?.let { fitSize(fit, it, box) } ?: box

    fun maxX(s: Float = scale): Float = max(0f, (content.width * s - box.width) / 2f)
    fun maxY(s: Float = scale): Float = max(0f, (content.height * s - box.height) / 2f)

    /** Larger than the box on some axis at the current scale, so a drag pans it. */
    val overflows: Boolean get() = maxX() > 0.5f || maxY() > 0.5f

    fun clamp(o: Offset, s: Float = scale): Offset =
        Offset(o.x.coerceIn(-maxX(s), maxX(s)), o.y.coerceIn(-maxY(s), maxY(s)))

    /** Moves the page by hand; a step still under way gives way to it. */
    fun set(s: Float, o: Offset) {
        stopStep()
        scale = s
        offset = clamp(o, s)
    }

    fun onBox(size: IntSize) {
        box = size
        offset = clamp(offset)
        applyPending()
    }

    fun onImage(size: IntSize) {
        image = size
        offset = clamp(offset)
        applyPending()
    }

    /** Back to 1×, at the page's start, or its end when arriving from the page after. */
    fun place(atEnd: Boolean) {
        scale = 1f
        offset = Offset.Zero
        pending = atEnd
        applyPending()
    }

    private fun applyPending() {
        val end = pending ?: return
        stopStep()
        if (box == IntSize.Zero || image == null) return
        pending = null
        offset = edge(end)
    }

    private fun edge(end: Boolean): Offset {
        // Subtracted from 0f rather than negated: -0f would not equal 0f as an Offset.
        val startX = if (rtl) 0f - maxX() else maxX()
        return if (end) Offset(0f - startX, 0f - maxY()) else Offset(startX, maxY())
    }

    /**
     * Moves most of a screen on through the page in reading order: down, then
     * across to the top of the next column; back is the reverse. False when
     * the page has no further to go that way, so the caller turns the page.
     *
     * A step taken while another is under way replaces it (the earlier call
     * is cancelled) and carries on from where that one was heading, so quick
     * taps each count for a full step.
     */
    suspend fun step(forward: Boolean): Boolean {
        val target = stepTarget(forward, from = goal ?: offset) ?: return false
        stopStep()
        coroutineScope {
            val job = coroutineContext.job
            stepping = job
            goal = target
            try {
                animate(Offset.VectorConverter, offset, target) { v, _ -> offset = clamp(v) }
            } finally {
                if (stepping === job) {
                    stepping = null
                    goal = null
                }
            }
        }
        return true
    }

    private fun stopStep() {
        stepping?.cancel()
        stepping = null
        goal = null
    }

    internal fun stepTarget(forward: Boolean, from: Offset = offset): Offset? {
        if (box == IntSize.Zero) return null
        val mx = maxX()
        val my = maxY()
        val dy = box.height * STEP
        val dx = box.width * STEP
        // Moving forward across the page moves it left (right, reading right to left).
        val across = if (rtl) 1f else -1f
        // Forward ends where the last column is in view: x at -mx (at +mx reading right to left).
        return if (forward) {
            when {
                from.y > -my + 0.5f -> Offset(from.x, max(from.y - dy, -my))
                abs(from.x - (if (rtl) mx else -mx)) > 0.5f ->
                    Offset((from.x + across * dx).coerceIn(-mx, mx), my)
                else -> null
            }
        } else {
            when {
                from.y < my - 0.5f -> Offset(from.x, min(from.y + dy, my))
                abs(from.x - (if (rtl) -mx else mx)) > 0.5f ->
                    Offset((from.x - across * dx).coerceIn(-mx, mx), 0f - my)
                else -> null
            }
        }
    }

    private companion object {
        /** How much of a screen a step moves: a little overlap keeps the reader's place. */
        const val STEP = 0.85f
    }
}

/**
 * Pinch to zoom, drag to pan while zoomed (or while the page is larger than
 * the screen), double-tap to toggle 2.5× and back, single tap reported to
 * the caller as the horizontal position it landed at (0f left edge, 1f
 * right edge) so a reader can turn pages from the edges and reserve the
 * middle for its own chrome toggle.
 *
 * Unzoomed, a single-finger drag on a page that overflows the screen is
 * claimed once it passes the touch slop, and only along an axis the page
 * can still pan that way; any other drag is left unconsumed for the pager,
 * so a page wider or taller than the screen still turns with a swipe once
 * its edge is reached.
 *
 * The zoom belongs to this one box. [onZoomChanged] reports *this box's*
 * zoom, including an initial `false` when it (re)enters composition --
 * a caller hosting several boxes (a pager keeps the neighbours composed)
 * must key what it hears by box, never fold it into one shared flag, or a
 * neighbour composing would clobber the zoomed page's state. While
 * [current] is false the box is held at 1×, placed at its end when it lies
 * [before] the current page and at its start otherwise, so a page comes
 * into view at the side the reader arrives from.
 */
@Composable
fun ZoomableBox(
    modifier: Modifier = Modifier,
    onTap: (xFraction: Float) -> Unit,
    onZoomChanged: (Boolean) -> Unit = {},
    current: Boolean = true,
    before: Boolean = false,
    state: PageZoomState = remember { PageZoomState() },
    content: @Composable () -> Unit,
) {
    // The latest handlers, not the first composition's: the gesture detectors outlive recompositions.
    val tap by rememberUpdatedState(onTap)
    val zoomChanged by rememberUpdatedState(onZoomChanged)
    LaunchedEffect(state, state.scale.isZoomed) { zoomChanged(state.scale.isZoomed) }
    LaunchedEffect(state, current, before) {
        if (!current) state.place(atEnd = before)
    }

    Box(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { state.onBox(it) }
            .pointerInput(state) {
                detectTapGestures(
                    onTap = { t -> tap(t.x / state.box.width.toFloat().coerceAtLeast(1f)) },
                    onDoubleTap = { tap ->
                        if (state.scale > 1f) {
                            state.set(1f, state.offset)
                        } else {
                            // Keep the point under the finger where it is.
                            val s = 2.5f
                            val centre = Offset(state.box.width / 2f, state.box.height / 2f)
                            val d = tap - centre
                            state.set(s, d - (d - state.offset) * s)
                        }
                    },
                )
            }
            .pointerInput(state) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    // For an unzoomed overflowing page: null until the drag passes the
                    // slop, then whether it is ours (true) or the pager's (false).
                    var owned: Boolean? = null
                    var travel = Offset.Zero
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed > 1 || state.scale.isZoomed) {
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val newScale = (state.scale * zoom).coerceIn(1f, 6f)
                            state.set(newScale, state.offset + pan)
                            if (zoom != 1f || pan != Offset.Zero) {
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } else if (owned != false && state.overflows) {
                            val pan = event.calculatePan()
                            if (owned == null) {
                                travel += pan
                                if (travel.getDistance() > viewConfiguration.touchSlop) {
                                    owned = if (abs(travel.y) >= abs(travel.x)) {
                                        canPan(state.offset.y, travel.y, state.maxY())
                                    } else {
                                        canPan(state.offset.x, travel.x, state.maxX())
                                    }
                                }
                            }
                            if (owned == true) {
                                state.set(state.scale, state.offset + pan)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = state.scale
                scaleY = state.scale
                translationX = state.offset.x
                translationY = state.offset.y
            },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** Whether a drag of [delta] along an axis can still move a page sitting at [at] within ±[limit]. */
internal fun canPan(at: Float, delta: Float, limit: Float): Boolean = when {
    limit <= 0.5f -> false
    delta > 0 -> at < limit - 0.5f
    delta < 0 -> at > -limit + 0.5f
    else -> false
}

/** True while zoomed in, so a pager can stop swiping between pages. */
val Float.isZoomed: Boolean get() = this > 1.01f
