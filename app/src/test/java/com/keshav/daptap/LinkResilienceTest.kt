package com.keshav.daptap

import com.keshav.daptap.applink.DenialPolicy
import com.keshav.daptap.namedrop.SteadyReceive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.DatagramSocket
import java.net.SocketException
import java.net.SocketTimeoutException

class LinkResilienceTest {
    @Test fun oneLinksRefusalsDontGiveUp() {
        val p = DenialPolicy()
        repeat(7) { assertFalse(p.refused(100)) }
        assertTrue(p.refused(101))
    }

    @Test fun aSuccessfulBindClearsRefusals() {
        val p = DenialPolicy()
        assertFalse(p.refused(100))
        p.succeeded()
        assertFalse(p.refused(101))
    }

    @Test fun aDenialExpires() {
        val day = DenialPolicy.RETRY_AFTER_MS
        assertTrue(DenialPolicy.holds(1_000, 1_000 + day - 1))
        assertFalse(DenialPolicy.holds(1_000, 1_000 + day))
        assertFalse(DenialPolicy.holds(0, 5))
        assertFalse("clock set back", DenialPolicy.holds(1_000, 500))
    }

    @Test fun receiveRidesOutErrorsOnAnOpenSocket() {
        DatagramSocket().use { s ->
            var calls = 0
            SteadyReceive(s) {}.run { if (++calls < 3) throw SocketException("Software caused connection abort") }
            assertEquals(3, calls)
        }
    }

    @Test fun receiveStillEndsOnCloseAndTimeout() {
        val s = DatagramSocket()
        try { SteadyReceive(s) {}.run { throw SocketTimeoutException() }; fail() } catch (_: SocketTimeoutException) {}
        s.close()
        try { SteadyReceive(s) {}.run { throw SocketException("Socket closed") }; fail() } catch (_: SocketException) {}
    }
}
