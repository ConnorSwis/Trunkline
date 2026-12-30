package dev.trunkline.core.engine;

import static dev.trunkline.core.engine.NetEngine.*;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.router.RouteEntry;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.router.Transit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.PriorityQueue;

/**
 * Automatic routes: who may carry for whom, the routes of every router and the lookup in them. Engine lock held.
 */
final class Routing {
    private final NetEngine engine;

    Routing(NetEngine engine) {
        this.engine = engine;
    }

    /** Routes are expensive on large networks, so they are computed again only when something they use changed. */
    void updateRoutes() {
        var inputs = new ArrayList<Object>();
        inputs.add(engine.topology);
        for (var entry : engine.routers.entrySet()) {
            var pos = entry.getKey();
            inputs.add(pos);
            inputs.add(engine.devices.get(pos));
            inputs.add(engine.owner(pos));
            inputs.add(java.util.Set.copyOf(entry.getValue().trusted));
            var id = engine.devices.get(pos);
            var chosen = engine.preferences.get(id);
            inputs.add(chosen == null ? List.of() : List.copyOf(chosen.peers()));
            inputs.add(policy(pos));
            for (var sold : engine.transit.sold(id)) {
                inputs.add(sold.buyer());
                inputs.add(engine.transit.usable(id, sold.buyer(), engine.wallClock.getAsLong()));
            }
            for (int i = 0; i < RouterState.PORTS; i++) {
                var port = new PortRef(pos, i);
                inputs.add(engine.active(port) ? engine.config(port).address() : "");
            }
        }
        inputs.add(java.util.Set.copyOf(engine.anycast.keySet()));
        inputs.add(engine.homes.state());
        inputs.add(engine.borders.generation());
        for (var claim : engine.allocator.claims()) inputs.add(claim);
        if (inputs.equals(engine.routeInputs)) return;
        engine.routeInputs = inputs;
        computeRoutes();
    }

    void computeRoutes() {
        engine.routeComputations++;
        engine.automatic.clear();
        var announced = new HashMap<PortRef, Boolean>();
        record Edge(PortRef out, PortRef in, long latency, long cost) {
        }
        var edges = new HashMap<NodePos, List<Edge>>();
        long wall = engine.wallClock.getAsLong();
        for (var pos : engine.routers.keySet()) {
            var list = new ArrayList<Edge>();
            edges.put(pos, list);
            // A home router neither learns nor teaches: it has one route out.
            if (engine.homes.get(pos) != null) continue;
            for (int i = 0; i < RouterState.PORTS; i++) {
                var out = new PortRef(pos, i);
                if (!engine.active(out)) continue;
                for (var in : engine.topology.segmentOf(out).members) {
                    if (in.face() >= 0 && !in.pos().equals(pos) && engine.active(in) && engine.homes.get(in.pos()) == null
                            && !engine.separated(pos, in.pos())) {
                        var me = engine.devices.get(pos);
                        var other = engine.devices.get(in.pos());
                        if (suspended(me, other) || suspended(other, me)) continue;
                        var chosen = engine.preferences.get(me);
                        long cost = 1 + (chosen == null ? 0 : chosen.cost(other))
                                + (carries(in.pos(), me, wall) ? 0 : UNPAID);
                        list.add(new Edge(out, in, engine.topology.latencyUs(out, in), cost));
                    }
                }
            }
        }
        record Reach(long cost, int hops, long latency, NodePos router, Edge first) {
        }
        Comparator<Reach> nearest = (a, b) -> a.cost != b.cost ? Long.compare(a.cost, b.cost)
                : a.hops != b.hops ? Integer.compare(a.hops, b.hops)
                : a.latency != b.latency ? Long.compare(a.latency, b.latency) : a.router.compareTo(b.router);
        for (var source : engine.routers.keySet()) {
            if (engine.homes.get(source) != null) continue;
            var best = new LinkedHashMap<NodePos, Reach>();
            var open = new PriorityQueue<Reach>(nearest);
            // Only a better way to a router is queued; of equal ways the first one found stays.
            var queued = new HashMap<NodePos, Reach>();
            open.add(new Reach(0, 0, 0, source, null));
            while (!open.isEmpty()) {
                var reach = open.poll();
                if (best.putIfAbsent(reach.router, reach) != null) continue;
                for (var edge : edges.get(reach.router)) {
                    if (best.containsKey(edge.in.pos())) continue;
                    var way = new Reach(reach.cost + edge.cost, reach.hops + 1, reach.latency + edge.latency,
                            edge.in.pos(), reach.first == null ? edge : reach.first);
                    var other = queued.get(way.router);
                    if (other == null || nearest.compare(way, other) < 0) {
                        queued.put(way.router, way);
                        open.add(way);
                    }
                }
            }
            var routes = new LinkedHashMap<Cidr, RouteEntry>();
            var mine = engine.routers.get(source);
            var myId = engine.devices.get(source);
            for (var reach : best.values()) {
                if (reach.first == null) continue;
                var target = engine.routers.get(reach.router);
                var targetId = engine.devices.get(reach.router);
                boolean trusted = mine.trusted.contains(targetId) && target.trusted.contains(myId);
                var gateway = engine.config(reach.first.in).address().address();
                for (int i = 0; i < RouterState.PORTS; i++) {
                    var port = new PortRef(reach.router, i);
                    if (!engine.active(port)) continue;
                    var prefix = engine.config(port).address().canonical();
                    if (trusted || announced.computeIfAbsent(port, p -> engine.allocator.holds(engine.owner(p.pos()), prefix))) {
                        routes.putIfAbsent(prefix, new RouteEntry(prefix, gateway, reach.first.out.face(), reach.first.in,
                                reach.hops + 1, RouteEntry.Source.AUTO));
                    }
                    if (engine.anycast.containsKey(engine.topology.segmentOf(port).id)) {
                        var service = new Cidr(Ip4.REGISTRY, 32);
                        routes.putIfAbsent(service, new RouteEntry(service, gateway, reach.first.out.face(),
                                reach.first.in, reach.hops + 1, RouteEntry.Source.AUTO));
                    }
                }
            }
            // Routes learned from peers, carried inside the provider towards the border router which has them.
            for (var reach : best.values()) {
                if (engine.role(reach.router) != RouterRole.BORDER) continue;
                for (var learned : engine.borders.routes(engine.devices.get(reach.router), wall)) {
                    var entry = learned.entry();
                    var peer = engine.borderNetwork.peer(reach.router, entry.port(), entry.nextHop());
                    if (peer == null) continue;
                    var prefix = entry.prefix();
                    routes.putIfAbsent(prefix, reach.first == null
                            ? new RouteEntry(prefix, entry.nextHop(), entry.port(), peer, 1, RouteEntry.Source.AUTO)
                            : new RouteEntry(prefix, engine.config(reach.first.in).address().address(), reach.first.out.face(),
                                    reach.first.in, reach.hops + 2, RouteEntry.Source.AUTO));
                }
            }
            engine.automatic.put(source, new ArrayList<>(routes.values()));
        }
    }

    /** What a router does with traffic for others when no agreement says. */
    Transit.Policy policy(NodePos router) {
        var chosen = engine.transit.policy(engine.devices.get(router));
        if (chosen != Transit.Policy.DEFAULT) return chosen;
        return engine.routers.get(router).rules.open() ? Transit.Policy.OPEN : Transit.Policy.AGREEMENTS;
    }

    /** Whether {@code via} would take on what {@code from} hands it. */
    boolean carries(NodePos via, DeviceId from, long wall) {
        return policy(via) == Transit.Policy.OPEN || engine.transit.usable(engine.devices.get(via), from, wall);
    }

    boolean suspended(DeviceId router, DeviceId neighbour) {
        var chosen = engine.preferences.get(router);
        return chosen != null && chosen.suspended(neighbour);
    }

    List<RouteEntry> localRoutes(NodePos router) {
        var cached = engine.localCache.get(router);
        if (cached == null) engine.localCache.put(router, cached = buildLocalRoutes(router));
        return cached;
    }

    List<RouteEntry> buildLocalRoutes(NodePos router) {
        var out = new ArrayList<RouteEntry>();
        var state = engine.routers.get(router);
        for (int i = 0; i < RouterState.PORTS; i++) {
            var port = new PortRef(router, i);
            if (!engine.active(port)) continue;
            var home = engine.homes.get(router);
            if (home != null && i == home.wan) {
                var up = home.uplink;
                if (!up.session()) {
                    out.add(new RouteEntry(up.address().canonical(), null, i, null, 0, RouteEntry.Source.CONNECTED));
                }
                out.add(new RouteEntry(new Cidr(Ip4.ANY, 0), up.gateway(), i, up.next(), 0, RouteEntry.Source.AUTO));
                continue;
            }
            out.add(new RouteEntry(engine.config(port).address().canonical(), null, i, null, 0, RouteEntry.Source.CONNECTED));
            if (engine.anycast.containsKey(engine.topology.segmentOf(port).id)) {
                out.add(new RouteEntry(new Cidr(Ip4.REGISTRY, 32), null, i, null, 0, RouteEntry.Source.CONNECTED));
            }
        }
        if (engine.homes.get(router) != null) return out;
        for (var route : state.staticRoutes.values()) {
            int face = -1;
            PortRef next = null;
            for (int i = 0; i < RouterState.PORTS && face < 0; i++) {
                var port = new PortRef(router, i);
                if (!engine.active(port)) continue;
                var target = engine.index.get(engine.topology.segmentOf(port).id).get(route.via());
                if (target != null && target.router() != null && !target.router().pos().equals(router)
                        && !engine.separated(router, target.router().pos())) {
                    face = i;
                    next = target.router();
                }
            }
            out.add(new RouteEntry(route.prefix(), route.via(), face, next, route.metric(), RouteEntry.Source.STATIC));
        }
        return out;
    }

    RouteEntry lookup(NodePos router, Ip4 destination) {
        RouteEntry best = null;
        for (var list : List.of(localRoutes(router), engine.automatic.getOrDefault(router, List.of()))) {
            for (var route : list) {
                if (route.face() >= 0 && route.prefix().contains(destination) && route.betterThan(best)) best = route;
            }
        }
        return best;
    }
}
