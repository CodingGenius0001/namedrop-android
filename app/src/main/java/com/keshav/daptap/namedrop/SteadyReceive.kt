package com.keshav.daptap.namedrop

import java.io.IOException
import java.net.DatagramSocket
import java.net.SocketTimeoutException

/**
 * Runs a blocking receive, riding out passing errors on an open socket. kwik's server answers any receive error by
 * calling System.exit: one hiccup (Android resetting a socket as the Apple link goes) would end DapTap mid-swap.
 */
internal class SteadyReceive(private val socket: DatagramSocket, private val log: (String) -> Unit) {
    fun run(receive: () -> Unit) {
        var failures = 0
        while (true) {
            try {
                receive()
                return
            } catch (e: SocketTimeoutException) {
                throw e
            } catch (e: IOException) {
                if (socket.isClosed) throw e
                failures++
                if (failures == 1 || failures % 100 == 0) log("NameDrop server: receive failed, still listening ($failures in a row: ${e.message})")
                Thread.sleep(minOf(20L * failures, 500L))
            }
        }
    }
}
