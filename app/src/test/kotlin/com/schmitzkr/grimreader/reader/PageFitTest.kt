package com.schmitzkr.grimreader.reader

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.schmitzkr.grimreader.data.ComicFit
import com.schmitzkr.grimreader.ui.reader.PageZoomState
import com.schmitzkr.grimreader.ui.reader.canPan
import com.schmitzkr.grimreader.ui.reader.fitSize
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PageFitTest {
    private val phone = IntSize(1000, 2000)

    @Test fun `each fit sizes a page against the screen`() {
        val page = IntSize(1500, 2000) // wider than the screen's shape
        assertEquals(IntSize(1000, 1333), fitSize(ComicFit.SCREEN, page, phone))
        assertEquals(IntSize(1000, 1333), fitSize(ComicFit.WIDTH, page, phone))
        assertEquals(IntSize(1500, 2000), fitSize(ComicFit.HEIGHT, page, phone))
        assertEquals(IntSize(1500, 2000), fitSize(ComicFit.ORIGINAL, page, phone))
        val spread = IntSize(3000, 2000)
        assertEquals(IntSize(3000, 2000), fitSize(ComicFit.HEIGHT, spread, phone))
        assertEquals(phone, fitSize(ComicFit.WIDTH, IntSize.Zero, phone))
    }

    @Test fun `a drag pans only while the page can still move that way`() {
        assertTrue(canPan(at = 0f, delta = -5f, limit = 100f))
        assertFalse(canPan(at = -100f, delta = -5f, limit = 100f)) // at the edge: the pager's swipe
        assertTrue(canPan(at = -100f, delta = 5f, limit = 100f))
        assertFalse(canPan(at = 0f, delta = 5f, limit = 0f)) // no overflow on this axis
    }

    private fun page(fit: ComicFit, image: IntSize, rtl: Boolean = false, atEnd: Boolean = false) =
        PageZoomState(fit, rtl, atEnd).apply { onBox(phone); onImage(image) }

    @Test fun `a tall page opens at its top and steps down, then hands over to the page turn`() {
        val p = page(ComicFit.WIDTH, IntSize(1000, 4000)) // 2000 px taller than the screen
        assertEquals(Offset(0f, 1000f), p.offset) // top in view
        assertEquals(Offset(0f, -700f), p.stepTarget(forward = true)) // 85% of a screen down
        p.set(1f, Offset(0f, -1000f))
        assertNull(p.stepTarget(forward = true)) // bottom reached: turn the page
        assertEquals(Offset(0f, 700f), p.stepTarget(forward = false)) // and back up
    }

    @Test fun `a page arrived at from the one after opens at its end`() {
        val p = page(ComicFit.WIDTH, IntSize(1000, 4000), atEnd = true)
        assertEquals(Offset(0f, -1000f), p.offset)
    }

    @Test fun `a wide spread is read across in the reading direction`() {
        val ltr = page(ComicFit.HEIGHT, IntSize(3000, 2000)) // 2000 px wider than the screen
        assertEquals(Offset(1000f, 0f), ltr.offset) // left side first
        assertEquals(Offset(150f, 0f), ltr.stepTarget(forward = true)) // moves left by 85%
        val rtl = page(ComicFit.HEIGHT, IntSize(3000, 2000), rtl = true)
        assertEquals(Offset(-1000f, 0f), rtl.offset) // right side first
        assertEquals(Offset(-150f, 0f), rtl.stepTarget(forward = true))
        rtl.set(1f, Offset(1000f, 0f))
        assertNull(rtl.stepTarget(forward = true))
    }

    @Test fun `a page that fits the screen never steps`() {
        val p = page(ComicFit.SCREEN, IntSize(1000, 1500))
        assertFalse(p.overflows)
        assertNull(p.stepTarget(forward = true))
        assertNull(p.stepTarget(forward = false))
    }

    /** Runs frames 16 ms apart until every animation has settled. */
    private fun TestScope.settle(clock: BroadcastFrameClock, from: Int = 0) {
        for (i in from until from + 300) {
            clock.sendFrame(i * 16_000_000L)
            runCurrent()
        }
    }

    @Test fun `a quick second step replaces the first and goes on from its target`() = runTest {
        val clock = BroadcastFrameClock()
        val p = page(ComicFit.WIDTH, IntSize(1000, 8000)) // from 3000 down to -3000
        val first = launch(clock) { p.step(forward = true) }
        runCurrent()
        repeat(3) { clock.sendFrame(it * 16_000_000L); runCurrent() }
        assertTrue(first.isActive)
        val second = launch(clock) { p.step(forward = true) }
        runCurrent()
        assertTrue(first.isCancelled)
        settle(clock, from = 3)
        assertTrue(second.isCompleted && !second.isCancelled)
        assertEquals(3000f - 2 * 1700f, p.offset.y, 0.5f) // two whole steps
    }

    @Test fun `a drag stops the step under way`() = runTest {
        val clock = BroadcastFrameClock()
        val p = page(ComicFit.WIDTH, IntSize(1000, 8000))
        val step = launch(clock) { p.step(forward = true) }
        runCurrent()
        repeat(3) { clock.sendFrame(it * 16_000_000L); runCurrent() }
        p.set(1f, Offset(0f, 500f))
        settle(clock, from = 3)
        assertTrue(step.isCancelled)
        assertEquals(500f, p.offset.y, 0f)
    }
}
