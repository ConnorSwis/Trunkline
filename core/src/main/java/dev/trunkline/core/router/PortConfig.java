package dev.trunkline.core.router;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import java.util.List;

/**
 * Configuration of one router port. A null address means "allocate automatically when the port is linked".
 * Null range bounds mean the default range; an empty DNS list means the registry.
 */
public record PortConfig(Cidr address, boolean auto, boolean dhcp, Ip4 rangeStart, Ip4 rangeEnd, List<Ip4> dns,
        boolean enabled) {
    public static final PortConfig DEFAULT = new PortConfig(null, true, true, null, null, List.of(), true);

    public PortConfig {
        dns = List.copyOf(dns);
    }

    /** First address DHCP hands out. Low addresses are left for static use. */
    public Ip4 firstLease() {
        if (rangeStart != null) return rangeStart;
        int size = size();
        return new Ip4(address.network().value() + (size > 20 ? 10 : 1));
    }

    public Ip4 lastLease() {
        if (rangeEnd != null) return rangeEnd;
        int size = size();
        return new Ip4(address.network().value() + (size > 250 ? 250 : size - 2));
    }

    private int size() {
        return address.prefix() < 8 ? 1 << 24 : 1 << (32 - address.prefix());
    }
}
