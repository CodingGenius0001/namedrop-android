package com.keshav.daptap

import com.keshav.daptap.applink.StallWatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StallWatchTest {
    /** Samples every 50 ms from [from] until [to]; packets arrive every [everyMs]. Returns remedies by time. */
    private fun run(w: StallWatch, from: Long, to: Long, everyMs: Long, base: Int = 0) =
        (from..to step 50).mapNotNull { t -> w.sample(t, base + ((t - from) / everyMs).toInt()).takeIf { it > 0 }?.let { t to it } }

    @Test fun aFlowingLinkNeedsNothing() {
        val w = StallWatch()
        assertTrue(run(w, 0, 60_000, 100).isEmpty())
        assertFalse(w.stalled)
    }

    @Test fun theDozingLinkOf20261231GetsEachRemedyOnce() {
        val w = StallWatch()
        run(w, 0, 2_000, 100)
        val r = run(w, 2_050, 50_000, 4_194, base = 20)
        assertEquals(listOf(1, 2), r.map { it.second })
        assertTrue("first within 2.5 s of the stall, was ${r[0].first}", r[0].first <= 4_550)
        assertEquals(7_000L, r[1].first - r[0].first)
        assertTrue(w.stalled)
    }

    @Test fun recoveryClearsTheStall() {
        val w = StallWatch()
        run(w, 0, 3_000, 10_000)
        assertTrue(w.stalled)
        assertTrue(run(w, 3_050, 20_000, 100).isEmpty())
        assertFalse(w.stalled)
    }
}
