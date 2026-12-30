package dev.trunkline.core.host;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;

/** A routing table entry of a computer. {@code source} is "connected", "static" or "dhcp". */
public record HostRoute(Cidr prefix, Ip4 gateway, String interfaceName, int metric, String source) {
}
