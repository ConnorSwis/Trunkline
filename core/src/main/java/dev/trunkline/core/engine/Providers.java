package dev.trunkline.core.engine;

import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.graph.Topology;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.router.RouterState;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Whose network each segment with an access router is. One provider has it: the one which was there first, also
 * with no customer yet, after a restart and while its port is off. It keeps it until it is removed, stops being an
 * access router or no longer stands on the cable. On that network a router port of another owner (not trusted both ways) is
 * shut: it takes no address, hands none out and gives no route. A home router's internet side is not shut: it is a
 * customer. Derived with the topology; engine lock held.
 */
final class Providers {
    /** The attribute of an access router which remembers since when it has served where it stands. */
    static final String SINCE = "serves";

    private final NetEngine engine;
    /** Segment id to the provider's access port. */
    private final Map<Integer, PortRef> providers = new HashMap<>();
    private final Set<PortRef> shut = new HashSet<>();

    Providers(NetEngine engine) {
        this.engine = engine;
    }

    void clear() {
        providers.clear();
        shut.clear();
    }

    boolean shut(PortRef port) {
        return shut.contains(port);
    }

    /** Whether the segment belongs to a provider. */
    boolean present(Topology.Segment segment) {
        return providers.containsKey(segment.id);
    }

    /** The provider's port on a segment, or null. */
    PortRef of(Topology.Segment segment) {
        return providers.get(segment.id);
    }

    /** The provider's port which gives the segment's customers their addresses, or null. */
    PortRef serving(Topology.Segment segment) {
        var port = providers.get(segment.id);
        if (port == null) return null;
        var owner = port.pos();
        return segment.members.stream()
                .filter(p -> p.face() >= 0 && engine.routers.containsKey(p.pos())
                        && engine.role(p.pos()) == RouterRole.ACCESS && !shut.contains(p) && engine.active(p)
                        && engine.config(p).dhcp() && engine.allied(owner, p.pos()))
                .min(Comparator.comparing((PortRef p) -> engine.devices.get(p.pos()))).orElse(null);
    }

    void derive() {
        clear();
        var bySegment = new LinkedHashMap<Topology.Segment, List<PortRef>>();
        for (var pos : engine.routers.keySet()) {
            if (engine.role(pos) != RouterRole.ACCESS) {
                // Whoever stops being an access router begins again when it is one once more.
                if (!engine.graph.get(pos).attribute(SINCE).isEmpty()) engine.note(pos, SINCE, "");
                continue;
            }
            for (int face = 0; face < RouterState.PORTS; face++) {
                var port = new PortRef(pos, face);
                var segment = engine.topology.segmentOf(port);
                // A port which is off or has no address yet keeps the cable all the same.
                if (segment == null || !engine.topology.linked(port)) continue;
                bySegment.computeIfAbsent(segment, s -> new ArrayList<>(1)).add(port);
            }
        }
        for (var entry : bySegment.entrySet()) {
            // Whoever held a cable before comes first. Of two who did, where cables were joined, the one with
            // customers, then the one which was there first.
            var port = entry.getValue().stream().min(Comparator.comparingInt((PortRef p) -> holds(p) ? 0 : 1)
                    .thenComparingLong(p -> -customers(p))
                    .thenComparingLong(this::since)
                    .thenComparing(p -> engine.devices.get(p.pos()))).orElseThrow();
            providers.put(entry.getKey().id, port);
            for (var member : entry.getKey().members) {
                if (member.face() < 0 || !engine.routers.containsKey(member.pos())) continue;
                if (engine.homes.get(member.pos()) != null) continue;
                if (!engine.allied(port.pos(), member.pos())) shut.add(member);
            }
            for (var access : entry.getValue()) remember(access, engine.allied(port.pos(), access.pos()));
        }
    }

    private long customers(PortRef port) {
        var state = engine.routers.get(port.pos());
        var id = engine.devices.get(port.pos());
        return engine.book.size(id) + state.leases[port.face()].leases().size();
    }

    /** What is remembered for this router where it stands: since when, and on which sides it holds a cable. */
    private long[] served(NodePos pos) {
        var text = engine.graph.get(pos).attribute(SINCE);
        var here = pos + ";";
        if (!text.startsWith(here)) return null;
        var parts = text.substring(here.length()).split(";");
        try {
            return new long[] { Long.parseLong(parts[0]), Long.parseLong(parts[1]) };
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
            return null;
        }
    }

    private boolean holds(PortRef port) {
        var served = served(port.pos());
        return served != null && (served[1] & 1L << port.face()) != 0;
    }

    private long since(PortRef port) {
        var served = served(port.pos());
        return served == null ? Long.MAX_VALUE : served[0];
    }

    private void remember(PortRef port, boolean holding) {
        var served = served(port.pos());
        long sides = served == null ? 0 : served[1];
        long next = holding ? sides | 1L << port.face() : sides & ~(1L << port.face());
        if (served == null ? !holding : next == sides) return;
        engine.note(port.pos(), SINCE, next == 0 ? ""
                : port.pos() + ";" + (served == null ? engine.tickNow() : served[0]) + ";" + next);
    }

    /** A port of an access router which serves nobody because another owner's holds its cable, or null. */
    record Taken(int side, NodePos by) {
    }

    Taken taken(NodePos router) {
        if (engine.role(router) != RouterRole.ACCESS) return null;
        for (int face = 0; face < RouterState.PORTS; face++) {
            var port = new PortRef(router, face);
            if (!shut.contains(port)) continue;
            var segment = engine.topology.segmentOf(port);
            var holder = segment == null ? null : providers.get(segment.id);
            if (holder != null) return new Taken(face, holder.pos());
        }
        return null;
    }
}
