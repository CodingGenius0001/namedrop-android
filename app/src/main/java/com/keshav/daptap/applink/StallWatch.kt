package com.keshav.daptap.applink

/**
 * Notices when the iPhone's packets stop getting through mid-swap, and says when to try the next remedy. On
 * 2026-12-31 the link went from normal to one tiny packet every 4.19 s (then 2.10 s: 4096 and 2048 Wi-Fi time units,
 * a radio dozing between wake-ups) about 2 s after it came up, and the 18 KB card the iPhone had sent never arrived.
 * With keep-awake pings running, a healthy link answers many times a second. Pure, for tests.
 */
class StallWatch {
    private val samples = ArrayDeque<Pair<Long, Int>>()
    private var stalledSince: Long? = null
    private var fired = 0
    val stalled get() = stalledSince != null

    /** [received] is the running total. Returns a remedy's number (1, 2, …) the moment it's due, else 0. */
    fun sample(now: Long, received: Int): Int {
        samples.addLast(now to received)
        while (samples.size > 1 && now - samples[1].first >= WINDOW_MS) samples.removeFirst()
        val (t, n) = samples.first()
        if (now - t < WINDOW_MS) return 0
        if (received - n > QUIET_PACKETS) { stalledSince = null; return 0 }
        val since = stalledSince ?: now.also { stalledSince = it }
        if (fired < REMEDY_AT_MS.size && now - since >= REMEDY_AT_MS[fired]) return ++fired
        return 0
    }

    companion object {
        const val WINDOW_MS = 2_000L
        /** At most this many packets in [WINDOW_MS] is a stall. */
        const val QUIET_PACKETS = 2
        /** How long into a stall each remedy is tried. */
        val REMEDY_AT_MS = longArrayOf(0, 7_000)
    }
}
