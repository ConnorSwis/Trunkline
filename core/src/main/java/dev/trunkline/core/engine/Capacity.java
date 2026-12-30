package dev.trunkline.core.engine;

import dev.trunkline.core.capacity.LinkCapacity;
import dev.trunkline.core.capacity.LinkKey;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.graph.Topology;
import dev.trunkline.core.router.RouterTier;
import java.util.ArrayList;
import java.util.List;

/** Which shared resources a path takes, and how much each carries. Engine lock held. */
final class Capacity {
    /** The resources in the order they are crossed, what each carries a second, and the backbone links among them. */
    record Route(List<LinkKey> keys, List<Long> rates, int backbones) {
        Route() {
            this(new ArrayList<>(), new ArrayList<>(), 0);
        }

        private void add(String id, boolean forward, long rate) {
            keys.add(new LinkKey(id, forward));
            rates.add(rate);
        }

        long[] limits() {
            var out = new long[rates.size()];
            for (int i = 0; i < out.length; i++) out[i] = rates.get(i);
            return out;
        }
    }

    private final NetEngine engine;
    final LinkCapacity links = new LinkCapacity();

    Capacity(NetEngine engine) {
        this.engine = engine;
    }

    /**
     * The resources between two ports. {@code radioFrom} and {@code radioTo} say whether a wireless card is at
     * that end; {@code forwarding} is the router which sends it on, or null.
     */
    Route route(PortRef from, PortRef to, boolean radioFrom, boolean radioTo, NodePos forwarding) {
        var out = new Route();
        int backbones = 0;
        if (forwarding != null) {
            var id = engine.devices.get(forwarding);
            out.add("r:" + id, true, RouterTier.of(engine.graph.get(forwarding)).forwardKiB * 1024L);
        }
        if (radioFrom) out.add("radio:" + from.pos(), true, engine.limits().radioSharedBytes);
        var legs = engine.legs(from, to);
        if (legs != null) {
            for (var leg : legs) {
                var path = engine.topology.path(leg[0], leg[1]);
                if (path.size() < 2) path = List.of(leg[0], leg[1]);
                for (int i = 1; i < path.size(); i++) {
                    var a = path.get(i - 1);
                    var b = path.get(i);
                    var edge = engine.topology.edge(a, b);
                    if (edge == null) continue;
                    backbones += add(out, a, b, edge);
                }
            }
        }
        if (radioTo) out.add("radio:" + to.pos(), true, engine.limits().radioSharedBytes);
        return new Route(out.keys, out.rates, backbones);
    }

    private int add(Route out, PortRef a, PortRef b, Topology.Edge edge) {
        switch (edge.join()) {
            case CABLE, DIRECT -> {
                boolean forward = a.compareTo(b) < 0;
                var low = forward ? a : b;
                var high = forward ? b : a;
                if (edge.attachments() <= 2) {
                    long one = cap(a, edge.medium());
                    long other = cap(b, edge.medium());
                    long rate = Math.min(one, other);
                    out.add("c:" + name(low) + "|" + name(high), forward, rate == Long.MAX_VALUE ? floor(edge.medium()) : rate);
                } else {
                    long sending = cap(a, edge.medium());
                    long receiving = cap(b, edge.medium());
                    out.add("t:" + name(a), true, sending == Long.MAX_VALUE ? floor(edge.medium()) : sending);
                    out.add("r:" + name(b), false, receiving == Long.MAX_VALUE ? floor(edge.medium()) : receiving);
                }
            }
            case RADIO -> {
                out.add("radio:" + a.pos(), true, engine.limits().radioSharedBytes);
                out.add("radio:" + b.pos(), true, engine.limits().radioSharedBytes);
            }
            case BACKBONE -> {
                boolean forward = a.compareTo(b) < 0;
                var spec = engine.graph.get(a.pos());
                var other = engine.graph.get(b.pos());
                boolean fast = spec != null && spec.attribute("tier").equals("enterprise")
                        && other != null && other.attribute("tier").equals("enterprise");
                out.add("bb:" + (forward ? a.pos() + "|" + b.pos() : b.pos() + "|" + a.pos()), forward,
                        fast ? engine.limits().backboneFastBytes : engine.limits().backboneSharedBytes);
                return 1;
            }
            case INSIDE -> {
                // Between the network ports of one home router: its own forwarding limit covers it.
            }
        }
        return 0;
    }

    static String name(PortRef port) {
        return port.pos() + "/" + port.face();
    }

    /** What the device at this end holds a cable to, or no limit: only routers and switches do. */
    private long cap(PortRef port, Medium medium) {
        var spec = engine.graph.get(port.pos());
        if (spec == null || spec.kind() != NodeKind.ROUTER && spec.kind() != NodeKind.SWITCH) return Long.MAX_VALUE;
        var tier = RouterTier.of(spec);
        return (medium == Medium.COPPER ? tier.copperKiB : tier.fiberKiB) * 1024L;
    }

    private static long floor(Medium medium) {
        return (medium == Medium.COPPER ? RouterTier.STANDARD.copperKiB : RouterTier.STANDARD.fiberKiB) * 1024L;
    }
}
