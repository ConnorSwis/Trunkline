package dev.trunkline.mod.gui.screen;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.router.PortConfig;
import java.util.List;

/** The typed DHCP range of a port form, kept inside the subnet the form currently names. */
public record LeaseRange(String first, String last) {
    /** {@code first} to {@code last} if both lie in {@code subnet}, else the usual range of that subnet. */
    public static LeaseRange within(Cidr subnet, String first, String last) {
        if (inside(subnet, first) && inside(subnet, last)) return new LeaseRange(first, last);
        var usual = new PortConfig(subnet, false, true, null, null, List.of(), true);
        return new LeaseRange(usual.firstLease().toString(), usual.lastLease().toString());
    }

    public static boolean inside(Cidr subnet, String address) {
        try {
            return subnet.contains(Ip4.parse(address.strip()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
