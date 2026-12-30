package dev.trunkline.core.engine;

import dev.trunkline.core.host.Serving;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.host.NetIf;
import dev.trunkline.core.line.LineSession;
import dev.trunkline.core.line.Lines;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.core.service.CustomerBook;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * Which customer is attached where: home routers whose internet side reaches an access router, and wireless devices
 * on one. Also the WAN client of a home router on an ordinary network, and which destinations stay free on a
 * restricted line. Engine lock held.
 */
final class LineTable implements Lines {
    /** A home router's session and the two router ports its traffic crosses. */
    record Wire(LineSession session, PortRef accessPort, PortRef customerPort) {
    }

    private static final long RENEW_TICKS = 1200;

    private final NetEngine engine;
    /** Line id ({@code r:<device>}) to its home router's session. */
    private final Map<String, Wire> wires = new LinkedHashMap<>();
    /** Line id to its mobile session. */
    private final Map<String, LineSession> mobiles = new LinkedHashMap<>();
    private final Map<NodePos, Set<Ip4>> portals = new HashMap<>();
    private long portalsAt = Long.MIN_VALUE / 2;
    /** A sign-in name which does not resolve yet is asked for again after this, the ticks of half a second. */
    private static final long UNRESOLVED_TICKS = 10;

    LineTable(NetEngine engine) {
        this.engine = engine;
    }

    // ---- Lines ----

    @Override
    public List<LineSession> sessions(DeviceId access) {
        return all().stream().filter(s -> s.access().equals(access)).toList();
    }

    @Override
    public LineSession find(DeviceId access, String text) {
        for (var s : all()) {
            if (s.access().equals(access) && (s.id().equals(text) || s.line().equals(text)
                    || s.address().toString().equals(text))) {
                return s;
            }
        }
        return null;
    }

    @Override
    public LineSession ofCustomer(DeviceId homeRouter) {
        for (var s : all()) {
            if (s.customer().equals(homeRouter)) return s;
        }
        return null;
    }

    @Override
    public LineSession byLine(String line) {
        engine.derived.refresh();
        var wire = wires.get(line);
        return wire != null ? wire.session() : mobiles.get(line);
    }

    /** As {@link #byLine}, from inside a refresh. */
    LineSession byLineNow(String line) {
        var wire = wires.get(line);
        return wire != null ? wire.session() : mobiles.get(line);
    }

    private List<LineSession> all() {
        engine.derived.refresh();
        var out = new ArrayList<LineSession>(wires.size() + mobiles.size());
        for (var wire : wires.values()) out.add(wire.session());
        out.addAll(mobiles.values());
        return out;
    }

    // ---- attaching home routers ----

    /** Derives the home routers' sessions and every home router's uplink. Before the address index is built. */
    void attach() {
        var next = new LinkedHashMap<String, Wire>();
        for (var pos : engine.routers.keySet()) {
            var home = engine.homes.get(pos);
            var id = engine.devices.get(pos);
            if (home == null || home.wan < 0 || id == null) continue;
            var port = new PortRef(pos, home.wan);
            var segment = engine.topology.segmentOf(port);
            if (segment == null || !engine.topology.linked(port)) continue;
            var access = engine.providers.serving(segment);
            if (access == null || access.pos().equals(pos)) continue;
            var address = lease(access, id);
            if (address == null) continue;
            var line = "r:" + id;
            var accessId = engine.devices.get(access.pos());
            var old = wires.get(line);
            var session = old != null && old.session().access().equals(accessId)
                    && old.session().port() == access.face() && old.session().address().equals(address.address())
                    ? old.session()
                    : new LineSession(newId(), line, "home", accessId, access.face(), id, address.address(),
                            engine.tickNow());
            next.put(line, new Wire(session, access, port));
        }
        for (var old : wires.values()) {
            var now = next.get(old.session().line());
            if (now == null || now.session() != old.session()) engine.lineChanged(old.session(), false);
        }
        for (var now : next.values()) {
            var old = wires.get(now.session().line());
            if (old == null || old.session() != now.session()) engine.lineChanged(now.session(), true);
        }
        wires.clear();
        wires.putAll(next);
        uplinks();
    }

    /** The address of a line in the access port's range: sticky, and fixed by a reservation for the line. */
    private Cidr lease(PortRef access, DeviceId client) {
        var state = engine.routers.get(access.pos());
        var config = engine.config(access);
        var pool = engine.pool(access);
        var reserved = engine.book.addresses(engine.devices.get(access.pos())).get(client);
        boolean fixed = reserved != null && config.address().contains(reserved)
                && !reserved.equals(config.address().address());
        var first = fixed ? reserved : config.firstLease();
        var last = fixed ? reserved : config.lastLease();
        Predicate<Ip4> taken = a -> a.equals(config.address().address()) || engine.dhcp.setByHand(access, a, client)
                || engine.forwarding.reservedForAnother(engine.devices.get(access.pos()), a, client);
        var limits = engine.limits();
        var offer = pool.offer(client, first, last, engine.tickNow(), limits.dhcpOfferTicks, limits.maxLeases, taken);
        if (offer == null || !pool.acknowledge(client, offer, first, last, engine.tickNow(), limits.dhcpLeaseTicks,
                limits.maxLeases, taken)) {
            return null;
        }
        return new Cidr(offer, config.address().prefix());
    }

    private List<Ip4> upstreamDns(PortRef access) {
        var dns = engine.config(access).dns();
        return dns.isEmpty() ? List.of(Ip4.REGISTRY) : dns;
    }

    private void uplinks() {
        var byCustomer = new HashMap<NodePos, Homes.Uplink>();
        for (var wire : wires.values()) {
            var config = engine.config(wire.accessPort());
            byCustomer.put(wire.customerPort().pos(), new Homes.Uplink(
                    new Cidr(wire.session().address(), config.address().prefix()), config.address().address(),
                    upstreamDns(wire.accessPort()), wire.accessPort(), true));
        }
        for (var pos : engine.routers.keySet()) {
            if (engine.homes.get(pos) == null) continue;
            var uplink = byCustomer.get(pos);
            engine.homes.uplink(pos, uplink != null ? uplink : leased(pos));
        }
    }

    /** With a provider face chosen by hand on an ordinary network, an address from the router port serving it. */
    private Homes.Uplink leased(NodePos pos) {
        var home = engine.homes.get(pos);
        var spec = engine.graph.get(pos);
        if (home.wan < 0 || !spec.attribute("wan").equals(Integer.toString(home.wan))) return null;
        var port = new PortRef(pos, home.wan);
        var segment = engine.topology.segmentOf(port);
        if (segment == null || !engine.topology.linked(port)) return null;
        // A network with a provider is served by a line session or not at all.
        if (engine.providers.present(segment)) return null;
        var server = segment.members.stream()
                .filter(p -> p.face() >= 0 && !p.pos().equals(pos) && engine.routers.containsKey(p.pos())
                        && !engine.homes.inside(p) && engine.active(p) && engine.config(p).dhcp())
                .min(Comparator.comparing((PortRef p) -> engine.devices.get(p.pos()))).orElse(null);
        if (server == null) return null;
        var address = lease(server, engine.devices.get(pos));
        return address == null ? null : new Homes.Uplink(address, engine.config(server).address().address(),
                upstreamDns(server), server, false);
    }

    /** Keeps the leases of attached lines from running out. */
    void tick(long now) {
        if (now % RENEW_TICKS != 0) return;
        for (var wire : wires.values()) lease(wire.accessPort(), wire.session().customer());
        for (var pos : engine.routers.keySet()) {
            var home = engine.homes.get(pos);
            if (home != null && home.uplink != null && !home.uplink.session()) {
                lease(home.uplink.next(), engine.devices.get(pos));
            }
        }
    }

    /** The home router session between these two router ports, either way round, or null. */
    Wire crossing(PortRef from, PortRef to) {
        for (var wire : wires.values()) {
            if (wire.accessPort().equals(from) && wire.customerPort().equals(to)
                    || wire.accessPort().equals(to) && wire.customerPort().equals(from)) {
                return wire;
            }
        }
        return null;
    }

    Iterable<Wire> wires() {
        return wires.values();
    }

    // ---- mobile sessions ----

    /** Derives the mobile sessions from the wireless interfaces. After the address index is built. */
    void attachMobiles() {
        var next = new LinkedHashMap<String, LineSession>();
        for (var host : engine.hosts.values()) {
            for (var iface : host.interfaces.values()) {
                var session = mobile(iface);
                if (session != null) next.put(session.line(), session);
            }
        }
        for (var old : mobiles.values()) {
            if (next.get(old.line()) != old) engine.lineChanged(old, false);
        }
        for (var now : next.values()) {
            if (mobiles.get(now.line()) != now) engine.lineChanged(now, true);
        }
        mobiles.clear();
        mobiles.putAll(next);
    }

    /** One interface got its address. */
    void gained(NetIf iface) {
        var session = mobile(iface);
        if (session != null && mobiles.put(session.line(), session) != session) engine.lineChanged(session, true);
    }

    private LineSession mobile(NetIf iface) {
        if (!iface.wireless || !iface.linked || iface.address == null || iface.gateway == null) return null;
        var segment = engine.topology.segmentOf(iface.port());
        if (segment == null) return null;
        for (var port : segment.members) {
            if (port.face() < 0 || !engine.routers.containsKey(port.pos())
                    || engine.role(port.pos()) != RouterRole.ACCESS || engine.providers.shut(port)) {
                continue;
            }
            var address = engine.config(port).address();
            if (address == null || !address.address().equals(iface.gateway)) continue;
            var access = engine.devices.get(port.pos());
            var line = "m:" + iface.device;
            var old = mobiles.get(line);
            if (old != null && old.access().equals(access) && old.port() == port.face()
                    && old.address().equals(iface.address.address())) {
                return old;
            }
            return new LineSession(newId(), line, "mobile", access, port.face(), iface.device, iface.address.address(),
                    engine.tickNow());
        }
        return null;
    }

    private String newId() {
        var bytes = new byte[8];
        engine.env().random().nextBytes(bytes);
        return Crypto.toHex(bytes);
    }

    // ---- what a line is charged for ----

    /** The line a packet came from, as the access router {@code access} sees it, or null. */
    LineSession from(DeviceId access, PortRef in, NodePos previous, DeviceId sender) {
        if (previous != null) {
            for (var wire : wires.values()) {
                if (wire.customerPort().pos().equals(previous) && wire.accessPort().equals(in)) return wire.session();
            }
            return null;
        }
        if (sender == null) return null;
        var session = mobiles.get("m:" + sender);
        return session != null && session.access().equals(access) ? session : null;
    }

    /** The line a packet goes to, or null. */
    LineSession to(DeviceId access, PortRef out, NetEngine.Receiver target) {
        if (target.router() != null) {
            var wire = crossing(out, target.router());
            return wire != null && wire.accessPort().equals(out) ? wire.session() : null;
        }
        if (target.iface() == null || !target.iface().wireless) return null;
        var session = mobiles.get("m:" + target.iface().device);
        return session != null && session.access().equals(access) ? session : null;
    }

    /** Whether a device without service may still exchange packets with this address at this router. */
    boolean free(NodePos router, RouterState state, Ip4 peer) {
        return Forwarding.listed(state, peer) || portal(router, state).contains(peer);
    }

    /** The provider's sign-in host and the DNS its ports hand out. */
    private Set<Ip4> portal(NodePos router, RouterState state) {
        if (engine.tickNow() - portalsAt >= 100) {
            portals.clear();
            portalsAt = engine.tickNow();
        }
        var known = portals.get(router);
        if (known != null) return known;
        var out = new HashSet<Ip4>();
        for (int face = 0; face < RouterState.PORTS; face++) out.addAll(state.ports[face].dns());
        var url = state.rules.portal();
        if (url != null) {
            var host = url.substring(url.indexOf("://") + 3).split("[/:?#]", 2)[0];
            try {
                out.add(Ip4.parse(host));
            } catch (IllegalArgumentException e) {
                var found = resolve(host);
                out.addAll(found);
                // The name may be published any moment: what is kept without it is soon worked out again.
                if (found.isEmpty()) portalsAt = Math.min(portalsAt, engine.tickNow() - 100 + UNRESOLVED_TICKS);
            }
        }
        portals.put(router, out);
        return out;
    }

    private List<Ip4> resolve(String name) {
        var query = new TreeMap<String, Object>(Map.of("v", 1L, "id", 0L, "q", name, "t", "A"));
        var reply = engine.registry().answer(query, engine.tickNow());
        var out = new ArrayList<Ip4>();
        if (reply != null && reply.get("an") instanceof List<?> answers) {
            for (var answer : answers) {
                if (answer instanceof Map<?, ?> map && map.get("a") instanceof String text) {
                    try {
                        out.add(Ip4.parse(text));
                    } catch (IllegalArgumentException e) {
                        // A record which is no address frees nothing.
                    }
                }
            }
        }
        return out;
    }

    /** What the provider gives the house behind a home router, or null. */
    Serving serving(NodePos router) {
        for (var wire : wires.values()) {
            if (!wire.customerPort().pos().equals(router)) continue;
            return engine.inspect.serving(wire.accessPort().pos(), wire.session().customer());
        }
        return null;
    }

    /** "none", "restricted", "active" or "fault": the state of a home router's provider side. */
    String state(NodePos router) {
        var home = engine.homes.get(router);
        if (home == null) return "none";
        if (home.uplink == null) return home.wan < 0 ? "none" : "fault";
        for (var wire : wires.values()) {
            if (!wire.customerPort().pos().equals(router)) continue;
            var access = wire.accessPort().pos();
            var customer = wire.session().customer();
            // A blocked line has no service either, and its house should be told so rather than find nothing works.
            return engine.routers.get(access).barred.contains(customer)
                    || engine.forwarding.restricted(access, customer, CustomerBook.Kind.DATA) ? "restricted" : "active";
        }
        return "active";
    }
}
