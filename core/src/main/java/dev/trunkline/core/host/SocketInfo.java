package dev.trunkline.core.host;

import dev.trunkline.core.addr.Ip4;

/** A snapshot of a socket. Type is "datagram", "stream" or "listener"; secure is "handshaking", "open" or null. */
public record SocketInfo(int id, String type, String state, Ip4 localAddress, int localPort, Ip4 remoteAddress,
        int remotePort, boolean readable, boolean writable, String secure,
        String serverName) {
}
