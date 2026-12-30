package dev.trunkline.core.firewall;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;

/** One firewall rule. {@code proto} is null, "stream", "datagram" or "icmp"; ports 0,0 mean any. */
public record Rule(boolean allow, String proto, Cidr from, Cidr to, int portLow, int portHigh) {
    public Rule {
        if (proto != null && !proto.equals("stream") && !proto.equals("datagram") && !proto.equals("icmp")) {
            throw new IllegalArgumentException("unknown protocol");
        }
        boolean anyPort = portLow == 0 && portHigh == 0;
        if (!anyPort && (portLow < 1 || portHigh > 65535 || portLow > portHigh)) {
            throw new IllegalArgumentException("invalid port range");
        }
    }

    public boolean matches(String packetProto, Ip4 source, Ip4 destination, int destinationPort) {
        if (proto != null && !proto.equals(packetProto)) return false;
        if (from != null && !from.contains(source)) return false;
        if (to != null && !to.contains(destination)) return false;
        return portLow == 0 || (!"icmp".equals(packetProto) && destinationPort >= portLow && destinationPort <= portHigh);
    }
}
