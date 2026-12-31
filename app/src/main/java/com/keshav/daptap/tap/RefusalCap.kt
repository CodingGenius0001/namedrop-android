package com.keshav.daptap.tap

/**
 * How long a tag reader is turned away before it gets the card anyway. While DapTap beacons, a reader that might be
 * an iPhone is turned away so the iPhone moves on to NameDrop. This phone's NFC chip never reports the iPhone's Apple
 * frames, and asking again proves nothing: on 2026-12-31 an iPhone asked at +0, +1.4 and +2.25 s, was taken for an
 * Android phone on the third, and never got to NameDrop. The same day iPhones started NameDrop after 5 and 7 refusals
 * (12 s in), and one was served as an Android phone at 13 s, under a cap of 6 and 10 s. So real evidence of an Android phone (our own poll read its
 * tag, see TapEngine.onForeignTag) is what serves it quickly; this is only the last resort for one that never shows
 * any: [maxRefusals] refusals over at least [minSpanMs]. It is then served for [servedMs] and the count starts again,
 * so a wrong guess about an iPhone doesn't stick. Pure, for tests: the caller passes the clock.
 */
class RefusalCap(
    private val maxRefusals: Int = 12,
    private val minSpanMs: Long = 25_000,
    /** A gap this long between reads starts a new approach (the phones were taken apart). */
    private val approachGapMs: Long = 6_000,
    /** Once served, a reader's follow-up reads are too. */
    private val servedMs: Long = 2_000,
) {
    /** Refusals in this approach. */
    var count = 0; private set
    private var first = 0L
    private var last = 0L
    private var servedAt: Long? = null

    /** A reader asks for the tag at [now]; true to turn it away, false to serve it. */
    fun refuse(now: Long): Boolean {
        servedAt?.let { if (now - it <= servedMs) return false }
        servedAt = null
        if (count == 0 || now - last > approachGapMs) { count = 0; first = now }
        last = now
        if (count >= maxRefusals && now - first >= minSpanMs) { count = 0; servedAt = now; return false }
        count++
        return true
    }

    /** An iPhone started NameDrop: the next approach starts fresh. */
    fun reset() { count = 0; servedAt = null }
}
