package com.keshav.daptap

import com.keshav.daptap.applink.StallWatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StallWatchTest {
    /** Samples every 50 ms from [from] until [to]; packets arrive every [everyMs]. Returns when the state changed. */
    private fun run(w: StallWatch, from: Long, to: Long, everyMs: Long, base: Int = 0) =
        (from..to step 50).filter { t -> w.sample(t, base + ((t - from) / everyMs).toInt()) }

    @Test fun aFlowingLinkIsNotAStall() {
        val w = StallWatch()
        assertTrue(run(w, 0, 60_000, 100).isEmpty())
        assertFalse(w.stalled)
    }

    @Test fun aLinkGoneQuietIsNoticedOnceWithin2500Ms() {
        val w = StallWatch()
        run(w, 0, 2_000, 100)
        val changes = run(w, 2_050, 50_000, 4_194, base = 20)
        assertEquals(1, changes.size)
        assertTrue("noticed at ${changes[0]}", changes[0] <= 4_550)
        assertTrue(w.stalled)
    }

    @Test fun recoveryClearsTheStall() {
        val w = StallWatch()
        run(w, 0, 3_000, 10_000)
        assertTrue(w.stalled)
        assertEquals(1, run(w, 3_050, 20_000, 100).size)
        assertFalse(w.stalled)
    }
}
