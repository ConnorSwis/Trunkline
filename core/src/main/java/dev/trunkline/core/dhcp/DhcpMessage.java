package dev.trunkline.core.dhcp;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import java.util.List;

/**
 * One message of the DISCOVER / OFFER / REQUEST / ACK exchange, carried on a segment. {@code portal} is the page of
 * a network which wants a sign-up, or null.
 */
public record DhcpMessage(Type type, int xid, DeviceId client, Ip4 address, int prefix, Ip4 gateway, List<Ip4> dns,
        Ip4 server, long leaseTicks, String portal) {
    public enum Type {
        DISCOVER, OFFER, REQUEST, ACK, NAK, RELEASE
    }

    public static DhcpMessage request(Type type, int xid, DeviceId client, Ip4 address, Ip4 server) {
        return new DhcpMessage(type, xid, client, address, 0, null, List.of(), server, 0, null);
    }
}
