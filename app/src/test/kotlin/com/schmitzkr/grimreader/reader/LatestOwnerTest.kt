package com.schmitzkr.grimreader.reader

import com.schmitzkr.grimreader.ui.reader.LatestOwner
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LatestOwnerTest {
    private val old = Any()
    private val new = Any()

    @Test fun `a reader closed on its own undoes what it set`() {
        val o = LatestOwner()
        o.claim(old)
        assertTrue(o.release(old))
    }

    @Test fun `a reader replaced by another leaves the window to the new one`() {
        val o = LatestOwner()
        o.claim(old)
        o.claim(new) // composed while the old one is still leaving
        assertFalse(o.release(old))
        assertTrue(o.release(new))
    }
}
