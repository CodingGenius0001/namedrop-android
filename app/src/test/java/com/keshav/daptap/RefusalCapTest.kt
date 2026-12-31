package com.keshav.daptap

import com.keshav.daptap.tap.RefusalCap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefusalCapTest {
    private fun run(cap: RefusalCap, vararg at: Long) = at.map { cap.refuse(it) }

    @Test fun anIphoneThatKeepsAskingIsStillTurnedAway() {
        // Both failed approaches of 2026-12-31: the third ask was served, which ended NameDrop before it began.
        assertEquals(listOf(true, true, true), run(RefusalCap(), 0, 1_400, 2_254))
        assertEquals(listOf(true, true, true), run(RefusalCap(), 0, 1_403, 4_556))
    }

    @Test fun theIphoneServedByMistakeAt13SecondsIsTurnedAway() {
        // 2026-12-31 18:38:30, on 1.0.51.
        assertTrue(run(RefusalCap(), 0, 674, 6_565, 7_239, 10_019, 10_692, 13_472).all { it })
    }

    @Test fun aReaderThatNeverStartsNameDropIsServedInTheEnd() {
        val cap = RefusalCap()
        val asks = (0..30).map { cap.refuse(it * 1_200L) }
        assertEquals(21, asks.indexOf(false)) // the first ask past 25 s
    }

    @Test fun manyQuickAsksAreNotEnough() {
        assertTrue((0..20).map { RefusalCap().refuse(it * 400L) }.all { it })
        val cap = RefusalCap()
        assertTrue((0..20).map { cap.refuse(it * 400L) }.all { it })
    }

    @Test fun beingServedDoesntStick() {
        val cap = RefusalCap()
        var t = 0L
        while (cap.refuse(t)) t += 1_000
        assertFalse("its follow-up read", cap.refuse(t + 1_000))
        assertTrue("asking again later", cap.refuse(t + 4_400))
    }

    @Test fun aNewApproachStartsOver() {
        val cap = RefusalCap()
        run(cap, 0, 2_000, 4_000, 6_000, 8_000)
        run(cap, 20_000)
        assertEquals(1, cap.count)
    }

    @Test fun nameDropResetsTheCount() {
        val cap = RefusalCap()
        run(cap, 0, 1_000)
        cap.reset()
        assertEquals(0, cap.count)
    }
}
