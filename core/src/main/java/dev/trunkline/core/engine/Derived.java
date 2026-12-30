package dev.trunkline.core.engine;

import static dev.trunkline.core.engine.NetEngine.*;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.graph.Topology;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.NetIf;
import dev.trunkline.core.router.Router;
import dev.trunkline.core.router.RouterState;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.BiPredicate;

/**
 * Everything worked out from the blocks, hosts and records, and the one order it is worked out in. A change only
 * marks it stale; the next call which needs it does all of it again. Engine lock held.
 */
final class Derived {
    private final NetEngine engine;

    Derived(NetEngine engine) {
        this.engine = engine;
    }

    /** Why what is derived no longer holds; counted for diagnostics. */
    enum Reason {
        TOPOLOGY, DEVICE, HOST, WIRELESS, ADDRESS, ROUTER, APPROVAL, CABLE, MEASUREMENT
    }

    /** Whether something changed since the last refresh. Nothing has been derived at the start. */
    private boolean dirty = true;

    /** Marks everything derived as stale; the next {@link #refresh} does all of it again. */
    void invalidate(Reason reason) {
        dirty = true;
        engine.counters.invalidated(reason);
    }

    boolean stale() {
        return dirty;
    }

    boolean topologyDue() {
        return engine.topology == null || engine.builtMode != engine.backbone.mode()
                || !engine.pending.isEmpty() && (engine.urgent || engine.now >= engine.quietAt || engine.now >= engine.firstPending + engine.limits.topologyMaxDelayTicks);
    }

    void rebuildTopology() {
        var mode = engine.backbone.mode();
        BiPredicate<NodePos, NodePos> pairs = (a, b) -> engine.backbone.mode() != BackboneBudget.Mode.OFF
                && engine.backbone.allows(a, b);
        Topology next = null;
        // A change of the backbone rule may affect any pair.
        if (engine.topology != null && mode == engine.builtMode) {
            try {
                next = engine.topology.update(engine.graph, engine.limits.topology(), pairs, engine.pending);
            } catch (RuntimeException e) {
                log("Updating the topology failed; building it whole", e);
            }
        }
        if (next == null) {
            next = Topology.build(engine.graph, engine.limits.topology(), pairs);
            Stats.shared().count("topology.full", 1);
        } else {
            engine.partialBuilds++;
            Stats.shared().count("topology.partial", 1);
        }
        engine.topology = next;
        engine.builtMode = mode;
        engine.pending.clear();
        engine.urgent = false;
        engine.topologyBuilds++;
        engine.topologySerial++;
        invalidate(Reason.TOPOLOGY);
    }

    void refresh() {
        long started = System.nanoTime();
        if (topologyDue()) rebuildTopology();
        if (!dirty) return;
        dirty = false;
        engine.refreshes++;
        engine.counters.begin(started);
        engine.counters.phase(RefreshCounters.Phase.TOPOLOGY);
        for (var host : engine.hosts.values()) {
            for (var iface : host.interfaces.values()) {
                if (iface.wireless) iface.associated = engine.wireless.association(iface);
                var port = iface.port();
                iface.linked = port != null && engine.topology.segmentOf(port) != null && (iface.wireless || engine.topology.linked(port));
            }
        }
        engine.counters.phase(RefreshCounters.Phase.ASSOCIATION);
        engine.providers.clear();
        engine.homes.derive();
        engine.addressing.allocatePorts();
        engine.providers.derive();
        rememberStreets();
        engine.lines.attach();
        engine.counters.phase(RefreshCounters.Phase.OWNERSHIP);
        engine.addressing.rebuildIndex();
        warn();
        engine.counters.phase(RefreshCounters.Phase.INDEX);
        serversBySegment = new HashMap<>();
        try {
            // Drop leases that no longer fit the network the interface is on, so that it asks again.
            boolean dropped = false;
            for (var host : engine.hosts.values()) {
                for (var iface : host.interfaces.values()) {
                    if (!iface.staticMode && iface.linked && iface.address != null && foreignLease(iface)) {
                        iface.address = null;
                        iface.gateway = null;
                        iface.dns = List.of();
                        iface.dhcp = NetIf.Dhcp.IDLE;
                        dropped = true;
                    }
                }
            }
            if (dropped) engine.addressing.rebuildIndex();
            engine.lines.attachMobiles();
            bar();
            engine.counters.phase(RefreshCounters.Phase.LEASES);
            engine.approvals.derive();
            engine.taps.derive();
            engine.counters.phase(RefreshCounters.Phase.APPROVALS);
            engine.routing.updateRoutes();
            engine.counters.phase(RefreshCounters.Phase.ROUTES);
            for (var host : engine.hosts.values()) {
                for (var iface : host.interfaces.values()) updateLink(host, iface);
                if (!host.interfaces.isEmpty()) engine.alarm(host, engine.dhcp.dhcpNext(host));
            }
        } finally {
            serversBySegment = null;
        }
        reportLinks();
        engine.counters.phase(RefreshCounters.Phase.LINKS);
        engine.counters.end();
    }

    /** Tells the statistics which links of routers, bases and backbone terminals went up or down. */
    void reportLinks() {
        var seen = new HashSet<LinkStats.Key>();
        for (var pos : engine.routers.keySet()) {
            for (int i = 0; i < RouterState.PORTS; i++) {
                var port = new PortRef(pos, i);
                if (engine.devices.containsKey(pos)) report(seen, portKey(port), engine.active(port));
            }
        }
        for (var kind : List.of(NodeKind.ACCESS_POINT, NodeKind.TOWER, NodeKind.BACKBONE)) {
            for (var pos : engine.graph.ofKind(kind)) {
                var key = kind == NodeKind.BACKBONE ? backboneKey(pos) : baseKey(pos);
                report(seen, key, engine.topology.linked(PortRef.device(pos)));
            }
        }
        for (var entry : List.copyOf(engine.linkStates.entrySet())) {
            if (seen.contains(entry.getKey())) continue;
            if (entry.getValue()) engine.linkStats.state(entry.getKey(), false);
            engine.linkStates.remove(entry.getKey());
        }
    }

    /** Only changes are told, and a link which was never up is not news. */
    void report(Set<LinkStats.Key> seen, LinkStats.Key key, boolean up) {
        seen.add(key);
        var old = engine.linkStates.get(key);
        if (old == null ? !up : old == up) return;
        engine.linkStats.state(key, up);
        engine.linkStates.put(key, up);
        if (key.kind() == LinkStats.Kind.PORT) {
            for (var entry : engine.portKeys.entrySet()) {
                if (entry.getValue().equals(key)) {
                    engine.notice(engine.devices.get(entry.getKey().pos()), "link", Integer.toString(entry.getKey().face()),
                            up ? "up" : "down");
                }
            }
        }
    }

    LinkStats.Key portKey(PortRef port) {
        return engine.portKeys.computeIfAbsent(port, p -> new LinkStats.Key(LinkStats.Kind.PORT,
                String.valueOf(engine.devices.get(p.pos())), Integer.toString(p.face())));
    }

    static LinkStats.Key baseKey(NodePos base) {
        return new LinkStats.Key(LinkStats.Kind.BASE, base.toString(), "");
    }

    LinkStats.Key backboneKey(NodePos terminal) {
        var spec = engine.graph.get(terminal);
        return new LinkStats.Key(LinkStats.Kind.BACKBONE, terminal.toString(), spec == null ? "" : spec.attribute("pair"));
    }

    static LinkStats.Key transitKey(DeviceId seller, DeviceId buyer) {
        return new LinkStats.Key(LinkStats.Kind.TRANSIT, seller.toString(), buyer.toString());
    }

    void updateLink(HostStack host, NetIf iface) {
        boolean up = iface.linked && !iface.conflict;
        String reason = !iface.linked ? "no_link"
                : iface.conflict ? "address_conflict"
                : iface.address != null ? null
                : dhcpServers(iface).isEmpty() ? "no_dhcp_server"
                : engine.approvals.heldBack(iface) ? "not_approved" : "acquiring";
        boolean changed = up != iface.up || !Objects.equals(reason, iface.reason);
        iface.up = up;
        iface.reason = reason;
        if (changed && host.running()) {
            if (reason == null) engine.env.emit(host, "trunkline_link", iface.name, up);
            else engine.env.emit(host, "trunkline_link", iface.name, up, reason);
        }
    }

    boolean foreignLease(NetIf iface) {
        var servers = dhcpServers(iface);
        return !servers.isEmpty() && servers.stream()
                .noneMatch(p -> engine.config(p).address().contains(iface.address.address()));
    }

    /**
     * The answers of {@link #dhcpServers} by segment, kept only for the part of a refresh after the router ports
     * are settled, so that many interfaces on one cable ask once; null at any other time.
     */
    private Map<Topology.Segment, List<PortRef>> serversBySegment;

    /** Router ports on the interface's segment that serve DHCP, ordered by router device id. */
    List<PortRef> dhcpServers(NetIf iface) {
        var port = iface.port();
        var segment = port == null ? null : engine.topology.segmentOf(port);
        if (segment == null) return List.of();
        if (serversBySegment == null) return dhcpServers(segment);
        return serversBySegment.computeIfAbsent(segment, this::dhcpServers);
    }

    private List<PortRef> dhcpServers(Topology.Segment segment) {
        return segment.members.stream()
                .filter(p -> p.face() >= 0 && engine.active(p) && engine.config(p).dhcp())
                .sorted((a, b) -> engine.devices.get(a.pos()).compareTo(engine.devices.get(b.pos())))
                .toList();
    }

    /** What a home router's internet side once faced, kept so that a house never joins the street by itself. */
    private void rememberStreets() {
        for (var pos : engine.routers.keySet()) {
            var home = engine.homes.get(pos);
            if (home == null || home.wan < 0) continue;
            var segment = engine.topology.segmentOf(new PortRef(pos, home.wan));
            var spec = engine.graph.get(pos);
            if (segment == null || !engine.providers.present(segment) || spec.attribute("wan").equals(Integer.toString(home.wan))) {
                continue;
            }
            engine.note(pos, "street", pos + ";" + home.wan);
        }
    }

    /** Works out what each router refuses now. */
    void bar() {
        Map<String, Set<String>> players = null;
        var follows = new HashMap<NodePos, java.util.Collection<String>>();
        for (var entry : engine.routers.entrySet()) {
            var blocked = engine.book.blocked(engine.devices.get(entry.getKey()));
            entry.getValue().barred = blocked.isEmpty() ? Set.of() : Set.copyOf(blocked.keySet());
            if (engine.role(entry.getKey()) != RouterRole.ACCESS) continue;
            var owners = blocked.values().stream().filter(o -> !o.isEmpty()).toList();
            if (owners.isEmpty()) continue;
            follows.put(entry.getKey(), owners);
            if (players == null) players = new HashMap<>();
            players.computeIfAbsent(engine.owner(entry.getKey()), k -> new HashSet<>()).addAll(owners);
        }
        if (players == null) return;
        for (var entry : engine.routers.entrySet()) {
            var access = entry.getKey();
            if (engine.role(access) != RouterRole.ACCESS) continue;
            var state = entry.getValue();
            var barredPlayers = engine.owner(access).isEmpty()
                    ? follows.get(access) : players.get(engine.owner(access));
            if (barredPlayers == null) continue;
            Set<DeviceId> more = null;
            for (var pos : engine.routers.keySet()) {
                if (engine.role(pos) != RouterRole.HOME || engine.managed(pos)
                        || !barredPlayers.contains(engine.graph.get(pos).attribute("owner"))) {
                    continue;
                }
                if (more == null) more = new HashSet<>(state.barred);
                more.add(engine.devices.get(pos));
            }
            if (more != null) state.barred = Set.copyOf(more);
        }
    }

    private final Map<NodePos, SecondAddressGiver> crowded = new TreeMap<>();

    /** What was last told of, per router and kind. */
    private Map<String, DeviceId[]> warned = new TreeMap<>();

    /** Why this access router serves nobody on one of its cables, or null. */
    public ProviderTaken providerTaken(NodePos router) {
        return engine.locked(() -> {
            refresh();
            if (!engine.routers.containsKey(router)) return null;
            var taken = engine.providers.taken(router);
            return taken == null ? null : new ProviderTaken(taken.side(), engine.owner(taken.by()), taken.by());
        });
    }

    /** The other router giving out addresses on a network of this one, or null. */
    public SecondAddressGiver secondAddressGiver(NodePos router) {
        return engine.locked(() -> {
            refresh();
            return crowded.get(router);
        });
    }

    /** Finds networks with two routers giving out addresses, and tells of warnings which begin or end. */
    private void warn() {
        var bySegment = new LinkedHashMap<Integer, List<PortRef>>();
        for (var pos : engine.routers.keySet()) {
            for (int face = 0; face < RouterState.PORTS; face++) {
                var port = new PortRef(pos, face);
                var segment = engine.topology.segmentOf(port);
                if (segment == null || !engine.topology.linked(port) || engine.providers.shut(port)) continue;
                // Also a side which the duplicate address rule has switched off: that is the very same mistake.
                var config = engine.config(port);
                if (!config.enabled() || !config.dhcp() || config.address() == null) continue;
                bySegment.computeIfAbsent(segment.id, k -> new ArrayList<>(2)).add(port);
            }
        }
        crowded.clear();
        for (var ports : bySegment.values()) {
            for (var port : ports) {
                for (var other : ports) {
                    if (other.pos().equals(port.pos()) || crowded.containsKey(port.pos())) continue;
                    var mine = engine.owner(port.pos());
                    crowded.put(port.pos(), new SecondAddressGiver(port.face(), other.pos(),
                            engine.routers.get(other.pos()).name, !mine.isEmpty() && mine.equals(engine.owner(other.pos()))));
                }
            }
        }
        var next = new TreeMap<String, DeviceId[]>();
        for (var pos : engine.routers.keySet()) {
            var id = engine.devices.get(pos);
            if (id == null) continue;
            var second = crowded.get(pos);
            if (second != null) next.put("two_dhcp " + id, new DeviceId[] { id, engine.devices.get(second.other()) });
            var taken = engine.providers.taken(pos);
            if (taken != null) next.put("provider_conflict " + id, new DeviceId[] { id, engine.devices.get(taken.by()) });
        }
        warned.forEach((key, ids) -> {
            if (!next.containsKey(key)) engine.tellDevice(ids[0], ids[1], key.substring(0, key.indexOf(' ')) + "_ended");
        });
        next.forEach((key, ids) -> {
            if (!warned.containsKey(key)) engine.tellDevice(ids[0], ids[1], key.substring(0, key.indexOf(' ')));
        });
        warned = next;
    }
}
