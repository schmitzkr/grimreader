package com.schmitzkr.grimreader.ui.reader

/**
 * Who may undo a change made to something the readers share, such as the
 * window's flags and system bars.
 *
 * Opening the next comic replaces one reader with another, and for the
 * length of the transition both are composed: the new one sets the window
 * up, and only then is the old one disposed. Each claims what it sets, and
 * undoes it on the way out only if nobody has claimed it since. Main
 * thread only.
 */
class LatestOwner {
    private var owner: Any? = null

    fun claim(by: Any) { owner = by }

    /** True when [by] still held the claim, and so should undo what it set. */
    fun release(by: Any): Boolean {
        if (owner !== by) return false
        owner = null
        return true
    }
}
