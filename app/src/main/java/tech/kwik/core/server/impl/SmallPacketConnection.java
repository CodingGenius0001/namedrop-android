package tech.kwik.core.server.impl;

import tech.kwik.agent15.engine.TlsServerEngineFactory;
import tech.kwik.core.crypto.CryptoStream;
import tech.kwik.core.impl.TransportParameters;
import tech.kwik.core.impl.Version;
import tech.kwik.core.log.Logger;
import tech.kwik.core.server.ServerConnectionConfig;
import tech.kwik.core.server.ServerConnectionFactory;
import tech.kwik.core.server.ServerConnectionRegistry;

import java.lang.reflect.Field;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.function.Consumer;

/**
 * DapTap: a server connection that asks its peer for datagrams of at most {@link #MAX_UDP_PAYLOAD} bytes. kwik 0.10.3
 * always advertises 1500. On 2026-12-31 a real iPhone sent 1449-byte ones (1497 with headers, over mosey0's MTU of
 * 1450), and round after round its card was lost while the tiny packets sent with it arrived. Lives in kwik's package
 * to override a package-private method. Re-check when kwik is upgraded.
 */
final class SmallPacketConnection extends ServerConnectionImpl {
    /** QUIC's minimum, and the size of the iPhone's first packets, which have always arrived. */
    static final int MAX_UDP_PAYLOAD = 1200;

    private SmallPacketConnection(Version version, DatagramSocket socket, InetSocketAddress client, byte[] peerCid, byte[] originalDcid,
                                  TlsServerEngineFactory tls, ServerConnectionConfig config, ApplicationProtocolRegistry protocols,
                                  ServerConnectionRegistry registry, Consumer<ServerConnectionImpl> closeCallback, Logger log) {
        super(version, socket, client, peerCid, originalDcid, (CryptoStream) null, tls, config, protocols, registry, closeCallback, log);
    }

    @Override
    TransportParameters initTransportParameters() {
        return limit(super.initTransportParameters());
    }

    static TransportParameters limit(TransportParameters parameters) {
        parameters.setMaxUdpPayloadSize(MAX_UDP_PAYLOAD);
        return parameters;
    }

    /** What the factory's createNewConnection makes, but asking for small packets; its own kind if that can't be built. */
    @SuppressWarnings("unchecked")
    static ServerConnectionImpl create(ServerConnectionFactory factory, Version version, InetSocketAddress client,
                                       byte[] peerCid, byte[] originalDcid, Logger log) {
        try {
            return new SmallPacketConnection(version, (DatagramSocket) field(factory, "serverSocket"), client, peerCid, originalDcid,
                    (TlsServerEngineFactory) field(factory, "tlsServerEngineFactory"), (ServerConnectionConfig) field(factory, "configuration"),
                    (ApplicationProtocolRegistry) field(factory, "applicationProtocolRegistry"),
                    (ServerConnectionRegistry) field(factory, "connectionRegistry"),
                    (Consumer<ServerConnectionImpl>) field(factory, "closeCallback"), (Logger) field(factory, "log"));
        }
        catch (ReflectiveOperationException e) {
            log.warn("small packets unavailable (" + e + ")");
            return factory.createNewConnection(version, client, peerCid, originalDcid, null);
        }
    }

    private static Object field(ServerConnectionFactory factory, String name) throws ReflectiveOperationException {
        Field f = ServerConnectionFactory.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(factory);
    }
}
