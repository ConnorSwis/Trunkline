package dev.trunkline.core.host;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import java.util.List;

/**
 * A snapshot of an interface. {@code leaseSeconds} is the time left, or null without a lease. {@code portal} is the
 * page the network offers for signing up, or null; {@code restricted} is true while the router lets this device
 * reach nothing but the free addresses because it has no running service. {@code serving} says why, and how fast; it
 * is null on a network which keeps no account of this device.
 */
public record InterfaceInfo(String name, boolean wireless, boolean up, DeviceId deviceId, boolean staticMode,
        Cidr address, Ip4 gateway, List<Ip4> dns, Long leaseSeconds, long rxPackets, long txPackets, long rxBytes,
        long txBytes, long drops, String reason, String portal, boolean restricted, Serving serving) {
}
