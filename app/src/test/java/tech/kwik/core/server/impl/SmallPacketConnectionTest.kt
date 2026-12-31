package tech.kwik.core.server.impl

import org.junit.Assert.assertTrue
import org.junit.Test
import tech.kwik.core.impl.Role
import tech.kwik.core.impl.TransportParameters
import tech.kwik.core.impl.Version
import tech.kwik.core.tls.QuicTransportParametersExtension

class SmallPacketConnectionTest {
    /** max_udp_payload_size (0x03), 2 bytes long, 1200 as a QUIC varint: what the iPhone reads. */
    @Test fun asksForPacketsOf1200Bytes() {
        val params = SmallPacketConnection.limit(TransportParameters().apply {
            initialSourceConnectionId = ByteArray(8); originalDestinationConnectionId = ByteArray(8)
        })
        val hex = QuicTransportParametersExtension(Version.QUIC_version_1, params, Role.Server).bytes.joinToString("") { "%02x".format(it) }
        assertTrue(hex, hex.contains("030244b0"))
    }

    /** create() reads these by name. */
    @Test fun theFactoryStillHasTheFieldsWeCopy() {
        for (f in listOf("serverSocket", "tlsServerEngineFactory", "configuration", "applicationProtocolRegistry", "connectionRegistry", "closeCallback", "log"))
            tech.kwik.core.server.ServerConnectionFactory::class.java.getDeclaredField(f)
    }
}
