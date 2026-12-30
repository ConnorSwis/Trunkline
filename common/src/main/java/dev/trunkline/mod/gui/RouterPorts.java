package dev.trunkline.mod.gui;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.router.PortConfig;
import java.util.List;

/** Changing some settings of a router port and keeping the rest. */
public final class RouterPorts {
    private RouterPorts() {
    }

    /**
     * Null arguments keep what the port has. {@code address} is "auto" or address/prefix; a new address drops a
     * DHCP range which was not given with it. {@code first} and {@code last} go together.
     */
    public static void change(NetEngine engine, NodePos pos, int port, String address, String first, String last,
            List<String> dns, Boolean dhcp, Boolean enabled) {
        var router = engine.router(pos);
        engine.locked(() -> {
            var old = router.ports().get(port).config();
            var next = old.address();
            boolean auto = old.auto();
            var start = old.rangeStart();
            var end = old.rangeEnd();
            if (address != null) {
                auto = address.equals("auto");
                var parsed = auto ? null : Cidr.parse(address);
                if (parsed == null || !parsed.equals(next)) start = end = null;
                next = parsed;
            }
            if (first != null) {
                start = Ip4.parse(first);
                end = Ip4.parse(last);
            }
            router.setPort(port, new PortConfig(next, auto, dhcp == null ? old.dhcp() : dhcp, start, end,
                    dns == null ? old.dns() : dns.stream().map(Ip4::parse).toList(),
                    enabled == null ? old.enabled() : enabled));
            return null;
        });
    }
}
