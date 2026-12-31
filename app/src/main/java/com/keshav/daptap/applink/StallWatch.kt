package com.keshav.daptap.applink

/**
 * Notices when the iPhone's packets stop getting through mid-swap, for the log. With keep-awake pings running, a
 * healthy link answers many times a second. Pure, for tests.
 */
class StallWatch {
    private val samples = ArrayDeque<Pair<Long, Int>>()
    var stalled = false
        private set

    /** [received] is the running total. Returns whether [stalled] just changed. */
    fun sample(now: Long, received: Int): Boolean {
        samples.addLast(now to received)
        while (samples.size > 1 && now - samples[1].first >= WINDOW_MS) samples.removeFirst()
        val (t, n) = samples.first()
        if (now - t < WINDOW_MS) return false
        val quiet = received - n <= QUIET_PACKETS
        return (quiet != stalled).also { stalled = quiet }
    }

    companion object {
        const val WINDOW_MS = 2_000L
        /** At most this many packets in [WINDOW_MS] is a stall. */
        const val QUIET_PACKETS = 2
    }
}
