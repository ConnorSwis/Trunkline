package dev.trunkline.core.router;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.dhcp.LeasePool;
import dev.trunkline.core.firewall.Rule;
import dev.trunkline.core.service.AccessRules;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Everything a router remembers. Guarded by the engine lock. */
public final class RouterState {
    /** A conversation the firewall let through, so that its answers may return. Not saved. */
    public record Flow(dev.trunkline.core.engine.Proto proto, Ip4 source, int sourcePort, Ip4 destination,
            int destinationPort) {
    }

    /** Flow to the tick at which it is forgotten, oldest entry first. */
    public final java.util.LinkedHashMap<Flow, Long> flows = new java.util.LinkedHashMap<>();

    public static final int PORTS = 6;
    public static final int MAX_STATIC_ROUTES = 32;
    public static final int MAX_TRUSTED = 32;

    public static final int MAX_NAME = 32;

    public AccessRules rules = AccessRules.OPEN;

    /** What the owner calls the router and its ports; empty means unnamed. */
    public String name = "";
    public final String[] portNames = new String[PORTS];
    /** Everything refused now: the blocked, and the other routers of blocked players. Derived. */
    public Set<DeviceId> barred = Set.of();
    /** Counts configuration changes, so that an edit of something already changed is refused. Not saved. */
    public int revision;

    /** A name as stored: trimmed, at most {@link #MAX_NAME} characters, no control or formatting characters. */
    public static String checkName(String name) {
        var clean = name == null ? "" : name.strip();
        if (clean.length() > MAX_NAME) {
            throw new dev.trunkline.core.engine.NetException("invalid", "names are at most " + MAX_NAME + " characters");
        }
        if (clean.chars().anyMatch(c -> Character.isISOControl(c) || c == 0xA7)) {
            throw new dev.trunkline.core.engine.NetException("invalid", "that name has characters which cannot be shown");
        }
        return clean;
    }

    public record StaticRoute(Cidr prefix, Ip4 via, int metric) {
    }

    public static final class Counters {
        public long rxPackets, txPackets, rxBytes, txBytes, drops;
    }

    public final PortConfig[] ports = new PortConfig[PORTS];
    public final LeasePool[] leases = new LeasePool[PORTS];
    public final Counters[] counters = new Counters[PORTS];
    public final Map<Cidr, StaticRoute> staticRoutes = new LinkedHashMap<>();
    public final List<Rule> firewall = new ArrayList<>();
    public final TreeSet<DeviceId> trusted = new TreeSet<>();

    /** Address translation and port forwards of a home router; mappings are not saved. */
    public final dev.trunkline.core.nat.NatTable nat = new dev.trunkline.core.nat.NatTable();

    /** The home network of a router with the home role: one address and one pool for all its network ports. */
    public PortConfig homeLan = HOME_LAN;
    public final LeasePool homeLeases = new LeasePool();

    public static final PortConfig HOME_LAN = new PortConfig(Cidr.parse("192.168.1.1/24"), false, true,
            Ip4.parse("192.168.1.10"), Ip4.parse("192.168.1.199"), List.of(), true);

    public RouterState() {
        for (int i = 0; i < PORTS; i++) {
            ports[i] = PortConfig.DEFAULT;
            leases[i] = new LeasePool();
            counters[i] = new Counters();
            portNames[i] = "";
        }
    }
}
