package dev.trunkline.core.engine;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.router.RouterTier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * The derived state of the home routers: which face is the provider side, which one stands for the home network,
 * and what the provider side was given. Engine lock held.
 */
final class Homes {
    private static final PortConfig UNUSED = new PortConfig(null, false, false, null, null, List.of(), true);

    /**
     * What the provider side has. {@code next} is the router port the default route leads to; a line session
     * ({@code session}) has no network of its own on that side.
     */
    record Uplink(Cidr address, Ip4 gateway, List<Ip4> dns, PortRef next, boolean session) {
    }

    static final class Home {
        /** The provider face, or -1. */
        int wan = -1;
        /** The first linked network face, which holds the router's address on the home network, or -1. */
        int lan = -1;
        Uplink uplink;
    }

    private final NetEngine engine;
    private final Map<NodePos, Home> homes = new TreeMap<>();

    Homes(NetEngine engine) {
        this.engine = engine;
    }

    Home get(NodePos pos) {
        return homes.get(pos);
    }

    /** Called when the topology or a node changed; uplinks are set again afterwards. */
    void derive() {
        var before = new TreeMap<>(homes);
        homes.clear();
        for (var entry : engine.routers.entrySet()) {
            var pos = entry.getKey();
            var spec = engine.graph.get(pos);
            if (spec == null || spec.kind() != NodeKind.ROUTER) continue;
            entry.getValue().nat.tier(RouterTier.of(spec));
            if (RouterRole.of(spec) != RouterRole.HOME) {
                if (before.containsKey(pos)) entry.getValue().nat.clear();
                continue;
            }
            var home = new Home();
            home.wan = engine.topology.wanFace(pos);
            for (int face = 0; face < RouterState.PORTS && home.lan < 0; face++) {
                if (face != home.wan && !engine.topology.streetFace(pos, face)
                        && engine.topology.linked(new PortRef(pos, face))) {
                    home.lan = face;
                }
            }
            var old = before.get(pos);
            if (old != null) home.uplink = old.uplink;
            homes.put(pos, home);
        }
    }

    /** Replaces an uplink; a changed address ends every translation. */
    void uplink(NodePos pos, Uplink uplink) {
        var home = homes.get(pos);
        if (home == null) return;
        var was = home.uplink == null ? null : home.uplink.address();
        if (!Objects.equals(was, uplink == null ? null : uplink.address())) engine.routers.get(pos).nat.clear();
        home.uplink = uplink;
    }

    /** What a router port is set to, which for a home router is not what is stored for that face. */
    PortConfig config(PortRef port, RouterState state) {
        var home = homes.get(port.pos());
        if (home == null) return state.ports[port.face()];
        if (port.face() == home.wan) {
            var up = home.uplink;
            return up == null ? UNUSED : new PortConfig(up.address(), false, false, null, null, up.dns(), true);
        }
        return port.face() == home.lan ? state.homeLan : UNUSED;
    }

    /** Whether the port is one of a home network's (not the provider side). */
    boolean inside(PortRef port) {
        var home = homes.get(port.pos());
        return home != null && port.face() != home.wan;
    }

    /** Whether the port is the provider side of a home router. */
    boolean outside(PortRef port) {
        var home = homes.get(port.pos());
        return home != null && port.face() == home.wan;
    }

    /** What a change of routes depends on. */
    Object state() {
        var out = new ArrayList<Object>();
        homes.forEach((pos, home) -> {
            out.add(pos);
            out.add(home.wan * 8 + home.lan);
            out.add(home.uplink == null ? "" : home.uplink);
        });
        return out;
    }
}
