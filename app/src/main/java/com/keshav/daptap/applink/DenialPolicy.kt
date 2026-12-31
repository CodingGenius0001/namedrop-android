package com.keshav.daptap.applink

/**
 * When a refused bind really means "this phone won't allow it". Android updates its per-app network permissions a
 * moment after DapTap is listed, updated or restarted, so a refusal can be temporary, and giving up on one used to
 * send DapTap back to the helper (which needs debugging) until the next update. Now it takes refusals on
 * [LINKS] different links with no successful bind in between, and even then it only lasts [RETRY_AFTER_MS].
 */
class DenialPolicy {
    private val refusedOn = LinkedHashSet<Long>()

    /** A bind to [link] was refused. True when it's time to give up on sending directly. */
    @Synchronized fun refused(link: Long): Boolean { refusedOn += link; return refusedOn.size >= LINKS }

    /** Whether [link] has been refused already. */
    @Synchronized fun knows(link: Long) = link in refusedOn

    @Synchronized fun succeeded() = refusedOn.clear()

    companion object {
        const val LINKS = 2
        const val RETRY_AFTER_MS = 24 * 3_600_000L
        /** Whether a denial recorded at [at] (wall clock) still holds at [now]. A clock set back ends it. */
        fun holds(at: Long, now: Long) = at > 0 && now - at in 0 until RETRY_AFTER_MS
    }
}
