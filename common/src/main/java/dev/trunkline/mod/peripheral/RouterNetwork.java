package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.border.BorderTable;
import dev.trunkline.core.capacity.Sample;
import dev.trunkline.core.engine.LinkStats;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.Proto;
import dev.trunkline.core.firewall.Firewall;
import dev.trunkline.core.firewall.Rule;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.nat.PortForward;
import dev.trunkline.core.router.Preferences;
import dev.trunkline.core.router.Router;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.router.Transit;
import dev.trunkline.core.security.ComputerRights;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.gui.RouterPorts;
import dev.trunkline.mod.gui.screen.RouterChanges;
import dev.trunkline.mod.gui.screen.SwitchScreen;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** The ports, rules, routes and neighbouring routers of a router. */
abstract class RouterNetwork extends RouterDevices {
    RouterNetwork(DeviceBlockEntity entity) {
        super(entity);
    }

    static void limits(Map<String, Object> out, long rate, long bytes, long ends) {
        out.put("down", rate == 0 ? (Object) false : rate);
        out.put("up", rate == 0 ? (Object) false : rate);
        out.put("bytes", bytes < 0 ? (Object) false : bytes);
        out.put("ends", ends == 0 ? (Object) false : ends);
    }

    // ---- ports ----

    private static Map<String, Object> sample(Sample sample) {
        return Map.of("bytesPerSecond", sample.bytesPerSecond(), "limit", sample.limit(),
                "queueUs", sample.queueUs(), "drops", sample.drops());
    }

    @LuaFunction
    public final Object[] ports(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            requireHomeLook(engine, computer);
            // Without more than a look: what a stranger sees on the screen, with no addresses and no counts.
            boolean read = mayHomeRead(engine, computer);
            var out = new ArrayList<Map<String, Object>>();
            int hidden = homeOnly(engine, computer) ? wanPort(engine) : -1;
            var router = engine.router(pos);
            var devices = router.devices();
            var links = engine.locked(() -> engine.links(router(engine)));
            for (var status : router.ports()) {
                if (status.port() == hidden) continue;
                var config = status.config();
                var table = read ? traffic(status.rxPackets(), status.txPackets(), status.rxBytes(), status.txBytes(),
                        status.drops()) : new LinkedHashMap<String, Object>();
                table.put("side", side(status.port()));
                var portName = router.portName(status.port());
                if (!portName.isEmpty()) table.put("name", portName);
                var spec = engine.node(pos.offset(Face.values()[status.port()]));
                table.put("attached", !status.linked() || spec == null ? "nothing"
                        : word(SwitchScreen.attached(spec.kind())));
                table.put("linked", status.linked());
                table.put("enabled", config.enabled());
                table.put("auto", config.auto());
                table.put("dhcp", config.dhcp());
                if (!read) {
                    out.add(table);
                    continue;
                }
                table.put("devices", (int) devices.stream()
                        .filter(d -> d.attached() && d.port() == status.port()).count());
                table.put("conflict", router.conflicted(status.port()));
                table.put("dns", config.dns().stream().map(Ip4::toString).toList());
                if (config.address() != null) {
                    table.put("address", config.address().toString());
                    table.put("dhcpRange", List.of(config.firstLease().toString(), config.lastLease().toString()));
                }
                links.stream().filter(link -> link.port() == status.port()).findFirst().ifPresent(link -> {
                    table.put("medium", word(link.medium()));
                    table.put("neighbour", link.neighbour());
                    table.put("limit", link.limit());
                    var load = new LinkedHashMap<String, Object>();
                    if (link.out() != null) load.put("out", sample(link.out()));
                    if (link.in() != null) load.put("in", sample(link.in()));
                    table.put("load", load);
                });
                out.add(table);
            }
            return one(out);
        });
    }

    /** {@code setPort(side, changes)} changes the named fields; {@code setPort(side, false)} resets the port. */
    @LuaFunction(mainThread = true)
    public final Object[] setPort(IComputerAccess computer, IArguments args) throws LuaException {
        var side = args.getString(0);
        boolean reset = Boolean.FALSE.equals(args.get(1));
        Map<?, ?> table = reset ? Map.of() : args.getTable(1);
        fields(table, Set.of("address", "dhcp", "dhcpRange", "dns", "enabled", "name"));
        return reply((service, engine) -> {
            requireHome(engine, computer);
            var at = port(side);
            if (homeOnly(engine, computer) && at == wanPort(engine)) {
                throw new NetException("denied", "that side is the provider's; the home password does not reach it");
            }
            if (reset) {
                budget(engine, computer);
                RouterChanges.resetPort(service, pos, at);
                return one(true);
            }
            var address = table.containsKey("address") ? text(table, "address") : null;
            var range = table.containsKey("dhcpRange") ? strings(table.get("dhcpRange"), "dhcpRange") : null;
            var servers = table.containsKey("dns") ? strings(table.get("dns"), "dns") : null;
            if (range != null && range.size() != 2) throw new NetException("invalid", "dhcpRange is {first, last}");
            var name = table.containsKey("name") ? RouterState.checkName(text(table, "name")) : null;
            var dhcp = table.containsKey("dhcp") ? Boolean.valueOf(bool(table, "dhcp", false)) : null;
            var enabled = table.containsKey("enabled") ? Boolean.valueOf(bool(table, "enabled", false)) : null;
            budget(engine, computer);
            engine.locked(() -> {
                RouterPorts.change(engine, pos, at, address, range == null ? null : range.get(0),
                        range == null ? null : range.get(1), servers, dhcp, enabled);
                if (name != null) engine.router(pos).setPortName(at, name);
                return null;
            });
            return one(true);
        });
    }

    // ---- use over time ----

    /** {@code history({side=} or {neighbour=} [, minutes])}: counts by minute of a port or of an agreement. */
    @LuaFunction
    public final Object[] history(IComputerAccess computer, IArguments args) throws LuaException {
        var table = args.getTable(0);
        fields(table, Set.of("side", "neighbour"));
        int minutes = args.optInt(1, LinkStats.MINUTES);
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            if (table.containsKey("side") == table.containsKey("neighbour")) {
                throw new NetException("invalid", "name either a side or a neighbour");
            }
            var side = table.containsKey("side") ? port(text(table, "side")) : -1;
            var other = side < 0 ? DeviceId.parse(text(table, "neighbour")) : null;
            return one(engine.locked(() -> {
                var id = engine.router(pos).deviceId();
                LinkStats.Key key;
                if (other == null) {
                    key = new LinkStats.Key(LinkStats.Kind.PORT, id.toString(), Integer.toString(side));
                } else if (engine.transit().sold(id).stream().anyMatch(a -> a.buyer().equals(other))) {
                    key = new LinkStats.Key(LinkStats.Kind.TRANSIT, id.toString(), other.toString());
                } else if (engine.transit().sold(other).stream().anyMatch(a -> a.buyer().equals(id))) {
                    key = new LinkStats.Key(LinkStats.Kind.TRANSIT, other.toString(), id.toString());
                } else {
                    throw new NetException("not_found", "no agreement with that router");
                }
                return Monitoring.table(engine.linkStats(), key, minutes);
            }));
        });
    }

    // ---- rules ----

    private static Map<String, Object> ruleTable(Rule rule) {
        var out = new LinkedHashMap<String, Object>();
        out.put("action", rule.allow() ? "allow" : "deny");
        if (rule.proto() != null) out.put("proto", rule.proto());
        if (rule.from() != null) out.put("from", rule.from().toString());
        if (rule.to() != null) out.put("to", rule.to().toString());
        if (rule.portLow() != 0) {
            out.put("port", rule.portLow() == rule.portHigh() ? (Object) rule.portLow()
                    : List.of(rule.portLow(), rule.portHigh()));
        }
        return out;
    }

    private static Map<String, Object> forwardTable(PortForward f) {
        var out = new LinkedHashMap<String, Object>();
        out.put("proto", word(f.proto()));
        out.put("first", f.first());
        out.put("last", f.last());
        out.put("to", f.to().toString());
        out.put("toPort", f.toPort());
        out.put("name", f.name());
        return out;
    }

    /** {@code {open, portal?, free, firewall, forwards, transit?}}. */
    @LuaFunction
    public final Object[] rules(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            requireHomeRead(engine, computer);
            return one(engine.locked(() -> {
                var router = engine.router(pos);
                var rules = router.rules();
                var out = new LinkedHashMap<String, Object>();
                out.put("open", rules.open());
                if (rules.portal() != null) out.put("portal", rules.portal());
                out.put("free", rules.free().stream().map(Cidr::toString).toList());
                out.put("firewall", router.firewall().stream().map(RouterNetwork::ruleTable).toList());
                out.put("forwards", router.forwards().stream().map(RouterNetwork::forwardTable).toList());
                if (mayRead(engine, computer)) out.put("transit", word(engine.transit().policy(router.deviceId())));
                return out;
            }));
        });
    }

    private static Cidr range(String text) {
        return text.indexOf('/') < 0 ? new Cidr(Ip4.parse(text), 32) : Cidr.parse(text);
    }

    private static List<PortForward> forwards(List<Object> entries) throws LuaException {
        var forwards = new ArrayList<PortForward>();
        for (var entry : entries) {
            if (!(entry instanceof Map<?, ?> table)) throw new NetException("invalid", "a forward is a table");
            var proto = switch (String.valueOf(table.get("proto"))) {
                case "stream" -> Proto.STREAM;
                case "datagram" -> Proto.DATAGRAM;
                default -> throw new NetException("invalid", "proto is stream or datagram");
            };
            int first = whole(table.get("first"));
            int last = table.containsKey("last") ? whole(table.get("last")) : first;
            int toPort = table.containsKey("toPort") ? whole(table.get("toPort")) : first;
            if (!(table.get("to") instanceof String to)) throw new NetException("invalid", "to is an address");
            forwards.add(new PortForward(proto, first, last, Ip4.parse(to), toPort,
                    table.get("name") instanceof String name ? name : ""));
        }
        return forwards;
    }

    private static List<BorderTable.TransitRule> borderRules(List<Object> rows) throws LuaException {
        var rules = new ArrayList<BorderTable.TransitRule>();
        for (var row : rows) {
            if (!(row instanceof Map<?, ?> table) || !(table.get("id") instanceof String id)
                    || !(table.get("fromPeer") instanceof String from)
                    || !(table.get("toPeer") instanceof String to)
                    || !(table.get("prefixes") instanceof Map<?, ?> listed)) {
                throw new NetException("invalid", "a rule has an id, fromPeer, toPeer and prefixes");
            }
            var prefixes = new ArrayList<Cidr>();
            for (var prefix : strings(listed, "prefixes")) prefixes.add(Cidr.parse(prefix));
            rules.add(new BorderTable.TransitRule(id, from, to, prefixes, amount(table, "rate", 0),
                    amount(table, "until", 0), bool(table, "bothWays", false)));
        }
        return rules;
    }

    /**
     * Changes the rules; a given list replaces the old one. {@code transit} is "default", "open" or "agreements" for
     * the agreements between routers, or {@code {revision=, rules=}} for who may pass through a border router.
     */
    @LuaFunction(mainThread = true)
    public final Object[] setRules(IComputerAccess computer, IArguments args) throws LuaException {
        Map<?, ?> table = args.getTable(0);
        fields(table, Set.of("open", "portal", "free", "firewall", "forwards", "transit"));
        var firewall = table.containsKey("firewall")
                ? list(table(table.get("firewall"), "firewall"), "firewall") : null;
        var forwarded = table.containsKey("forwards")
                ? list(table(table.get("forwards"), "forwards"), "forwards") : null;
        var freeList = table.containsKey("free") ? strings(table.get("free"), "free") : null;
        return reply((service, engine) -> {
            boolean access = table.containsKey("open") || table.containsKey("portal") || table.containsKey("free");
            var transit = table.get("transit");
            if (access || transit instanceof String) requireUnlocked(engine, computer);
            if (transit instanceof Map<?, ?>) requireRight(engine, computer, ComputerRights.ROUTES);
            else if (transit != null && !(transit instanceof String)) {
                throw new NetException("invalid", "transit is default, open, agreements or {revision, rules}");
            }
            if (firewall != null || forwarded != null || table.isEmpty()) requireHome(engine, computer);

            var rules = new ArrayList<Rule>();
            if (firewall != null) {
                if (firewall.size() > Firewall.MAX_RULES) throw new NetException("limit", "too many rules");
                for (var value : firewall) rules.add(rule(table(value, "firewall")));
            }
            var forwards = forwarded == null ? null : forwards(forwarded);
            var free = new ArrayList<Cidr>();
            if (freeList != null) {
                for (var text : freeList) free.add(range(text));
            }
            Transit.Policy policy = null;
            List<BorderTable.TransitRule> border = null;
            long revision = 0;
            if (transit instanceof String word) {
                policy = switch (word) {
                    case "default" -> Transit.Policy.DEFAULT;
                    case "open" -> Transit.Policy.OPEN;
                    case "agreements" -> Transit.Policy.AGREEMENTS;
                    default -> throw new NetException("invalid", "the policy is default, open or agreements");
                };
            } else if (transit instanceof Map<?, ?> map) {
                fields(map, Set.of("revision", "rules"));
                revision = amount(map, "revision", 0);
                border = borderRules(list(table(map.get("rules"), "rules"), "rules"));
            }
            var current = engine.router(pos).rules();
            AccessRules next = null;
            if (access) {
                var portal = !table.containsKey("portal") ? current.portal()
                        : Boolean.FALSE.equals(table.get("portal")) ? null : text(table, "portal");
                next = new AccessRules(bool(table, "open", current.open()), portal,
                        freeList == null ? current.free() : free);
            }
            budget(engine, computer);
            var chosen = next;
            var toPolicy = policy;
            var toBorder = border;
            long expected = revision;
            var applied = engine.locked(() -> {
                var router = engine.router(pos);
                // First what the engine may still refuse; nothing else has changed then.
                Long borderRevision = toBorder == null ? null : engine.borders()
                        .setTransitPolicy(router.deviceId(), toBorder, expected, engine.wallClock()).revision();
                if (forwards != null) router.setForwards(forwards);
                if (firewall != null) router.setFirewall(rules);
                if (chosen != null) router.setRules(chosen);
                if (toPolicy != null) engine.transit().setPolicy(router.deviceId(), toPolicy);
                return java.util.Optional.ofNullable(borderRevision);
            });
            if (forwards != null || border != null) service.settingsChanged();
            return one(applied.<Object>map(r -> Map.of("revision", r)).orElse(true));
        });
    }

    // ---- routes ----

    /** {@code routes()}: the router's routes; {@code routes(peer)}: what a border peer announced, with its use. */
    @LuaFunction
    public final Object[] routes(IComputerAccess computer, IArguments args) throws LuaException {
        var peer = args.optString(0, null);
        return reply((service, engine) -> {
            if (peer == null) {
                requireRead(engine, computer);
                return one(engine.router(pos).routes().stream().map(route -> {
                    var out = new LinkedHashMap<String, Object>();
                    out.put("prefix", route.prefix().toString());
                    if (route.gateway() != null) out.put("gateway", route.gateway().toString());
                    if (route.face() >= 0) out.put("side", side(route.face()));
                    out.put("metric", route.metric());
                    out.put("source", word(route.source()));
                    return out;
                }).toList());
            }
            requireRight(engine, computer, ComputerRights.ROUTES);
            return one(engine.locked(() -> {
                var id = router(engine);
                var use = engine.borders().peerUsage(id, peer);
                var out = new LinkedHashMap<String, Object>();
                out.put("routes", engine.borders().peerRoutes(id, peer, engine.wallClock()).stream().map(e -> {
                    var row = new LinkedHashMap<String, Object>();
                    row.put("prefix", e.prefix().toString());
                    row.put("nextHop", e.nextHop().toString());
                    row.put("port", side(e.port()));
                    row.put("originAsn", e.originAsn());
                    row.put("path", e.path());
                    row.put("preference", e.preference());
                    row.put("until", e.until());
                    return row;
                }).toList());
                out.put("in", use.in());
                out.put("out", use.out());
                out.put("packetsIn", use.packetsIn());
                out.put("packetsOut", use.packetsOut());
                out.put("dropped", use.dropped());
                return out;
            }));
        });
    }

    /** {@code setRoute(prefix, {via=, metric=})} sets a static route, {@code setRoute(prefix, false)} removes it. */
    @LuaFunction(mainThread = true)
    public final Object[] setRoute(IComputerAccess computer, IArguments args) throws LuaException {
        var prefix = args.getString(0);
        boolean remove = Boolean.FALSE.equals(args.get(1));
        Map<?, ?> table = remove ? Map.of() : args.getTable(1);
        fields(table, Set.of("via", "metric"));
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            var range = Cidr.parse(prefix);
            var via = remove ? null : Ip4.parse(text(table, "via"));
            int metric = (int) Math.min(Integer.MAX_VALUE, amount(table, "metric", 1));
            if (metric > 1000) throw new NetException("invalid", "metric must be 0..1000");
            budget(engine, computer);
            engine.locked(() -> {
                var router = engine.router(pos);
                boolean set = router.routes().stream().anyMatch(r -> r.prefix().equals(range.canonical())
                        && r.source() == dev.trunkline.core.router.RouteEntry.Source.STATIC);
                if (remove) {
                    router.removeRoute(range);
                } else {
                    if (set) router.removeRoute(range);
                    router.addRoute(range, via, metric);
                }
                return null;
            });
            return one(true);
        });
    }

    private static long number(Object value, String name) {
        if (value instanceof Double d && d == Math.rint(d) && d > 0 && d < 1L << 32) return d.longValue();
        throw new NetException("invalid", name + " is a provider number");
    }

    @LuaFunction(mainThread = true)
    public final Object[] replaceRoutes(IComputerAccess computer, IArguments args) throws LuaException {
        var peer = args.getString(0);
        long revision = args.getLong(1);
        var rows = list(args.getTable(2), "routes");
        return reply((service, engine) -> {
            requireRight(engine, computer, ComputerRights.ROUTES);
            var entries = new ArrayList<BorderTable.Entry>();
            for (var row : rows) {
                if (!(row instanceof Map<?, ?> table) || !(table.get("prefix") instanceof String prefix)
                        || !(table.get("nextHop") instanceof String hop)
                        || !(table.get("port") instanceof String port) || !(table.get("path") instanceof Map<?, ?> way)) {
                    throw new NetException("invalid", "a route has a prefix, nextHop, port, originAsn and path");
                }
                var path = new ArrayList<Long>();
                for (int i = 1; i <= way.size(); i++) path.add(number(way.get((double) i), "path"));
                entries.add(new BorderTable.Entry(Cidr.parse(prefix), Ip4.parse(hop), port(port),
                        number(table.get("originAsn"), "originAsn"), path,
                        (int) Math.min(Integer.MAX_VALUE, amount(table, "preference", 0)),
                        amount(table, "until", 0)));
            }
            var applied = engine.locked(() -> engine.borders()
                    .replacePeerRoutes(router(engine), peer, revision, entries, engine.wallClock()));
            service.settingsChanged();
            return one(Map.of("revision", applied.revision(), "installed", applied.installed()));
        });
    }

    // ---- neighbouring routers ----

    /** The name of another router, if the computer may know it. */
    private static String heard(NetEngine engine, IComputerAccess computer, DeviceId id) {
        return engine.locked(() -> {
            for (var at : engine.routerPositions()) {
                if (!id.equals(engine.deviceId(at))) continue;
                boolean closed = engine.hasDevicePassword(at) || engine.managed(at);
                return closed && !engine.isUnlocked(computer.getID(), at) ? "" : engine.router(at).name();
            }
            return "";
        });
    }

    private static Map<String, Object> agreement(Transit.Agreement agreement) {
        var terms = agreement.terms();
        var out = new LinkedHashMap<String, Object>();
        out.put("name", terms.name());
        limits(out, terms.rate(), terms.bytes(), terms.ends());
        if (!terms.routes().isEmpty()) out.put("routes", terms.routes().stream().map(Cidr::toString).toList());
        out.put("accepted", agreement.accepted());
        out.put("state", word(agreement.state()));
        out.put("used", Map.of("down", agreement.down(), "up", agreement.up()));
        return out;
    }

    /**
     * Every router next to this one, trusted, preferred or in an agreement. What it prefers and what is agreed is for
     * whoever manages the router.
     */
    @LuaFunction(mainThread = true)
    public final Object[] neighbours(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            requireRead(engine, computer);
            boolean all = mayManage(engine, computer);
            return one(engine.locked(() -> {
                var router = engine.router(pos);
                var id = router.deviceId();
                var near = new LinkedHashMap<DeviceId, Router.Neighbour>();
                router.neighbours().forEach(n -> near.putIfAbsent(n.id(), n));
                var trusted = router.trusted();
                var preferences = engine.preferences(id);
                var sold = engine.transit().sold(id);
                var bought = engine.transit().bought(id);
                var ids = new LinkedHashSet<>(near.keySet());
                trusted.stream().sorted().forEach(ids::add);
                if (all) {
                    preferences.peers().forEach(p -> ids.add(p.id()));
                    sold.forEach(a -> ids.add(a.buyer()));
                    bought.forEach(a -> ids.add(a.seller()));
                }
                var used = router.routes().stream().map(route -> route.gateway()).filter(Objects::nonNull)
                        .collect(Collectors.toSet());
                var out = new ArrayList<Map<String, Object>>();
                for (var other : ids) {
                    var row = new LinkedHashMap<String, Object>();
                    row.put("id", other.toString());
                    var name = heard(engine, computer, other);
                    if (!name.isEmpty()) row.put("name", name);
                    var at = near.get(other);
                    row.put("present", at != null);
                    if (at != null) {
                        row.put("address", at.address().toString());
                        row.put("side", side(at.port()));
                    }
                    row.put("trusted", trusted.contains(other));
                    if (all) {
                        row.put("cost", preferences.cost(other));
                        row.put("suspended", preferences.suspended(other));
                        row.put("inUse", at != null && used.contains(at.address()));
                        row.put("carriesUs", engine.transit().usable(other, id, engine.wallClock()));
                        sold.stream().filter(a -> a.buyer().equals(other)).findFirst()
                                .ifPresent(a -> row.put("sells", agreement(a)));
                        bought.stream().filter(a -> a.seller().equals(other)).findFirst()
                                .ifPresent(a -> row.put("buys", agreement(a)));
                    }
                    out.add(row);
                }
                return out;
            }));
        });
    }

    private static Router.Sale sale(Map<?, ?> table) throws LuaException {
        fields(table, Set.of("name", "down", "up", "bytes", "ends", "routes", "addBytes", "addSeconds"));
        Long rate = table.containsKey("down") ? limit(table, "down", 0) : null;
        if (table.containsKey("up")) {
            long up = limit(table, "up", 0);
            if (rate != null && rate != up) {
                throw new NetException("invalid", "an agreement has one meter for both directions: give one speed");
            }
            rate = up;
        }
        List<Cidr> routes = null;
        if (table.containsKey("routes")) {
            routes = new ArrayList<>();
            for (var text : strings(table.get("routes"), "routes")) routes.add(range(text));
        }
        return new Router.Sale(table.containsKey("name") ? text(table, "name") : null, rate,
                table.containsKey("bytes") ? limit(table, "bytes", -1) : null,
                table.containsKey("ends") ? limit(table, "ends", 0) : null, routes,
                amount(table, "addBytes", 0), amount(table, "addSeconds", 0));
    }

    /**
     * {@code setNeighbour(id, {trust=, cost=, suspended=, accept=, sell=table|false} [, {requestId=}])}; all of it or
     * none. {@code sell} offers or changes transit, {@code accept} takes what the neighbour offers. {@code false}
     * instead of the table forgets everything about the neighbour.
     */
    @LuaFunction(mainThread = true)
    public final Object[] setNeighbour(IComputerAccess computer, IArguments args) throws LuaException {
        var neighbour = args.getString(0);
        boolean forget = Boolean.FALSE.equals(args.get(1));
        Map<?, ?> table = forget ? Map.of() : args.getTable(1);
        fields(table, Set.of("trust", "cost", "suspended", "accept", "sell"));
        Map<?, ?> options = args.optTable(2).orElse(Map.of());
        fields(options, Set.of("requestId"));
        var request = options.containsKey("requestId")
                ? CustomerBook.checkRequestId(text(options, "requestId")) : null;
        var sell = table.get("sell");
        var sale = sell == null || Boolean.FALSE.equals(sell) ? null : sale(table(sell, "sell"));
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            if (request != null && sale == null) throw new NetException("invalid", "only a sale takes a requestId");
            var other = DeviceId.parse(neighbour);
            var trust = table.containsKey("trust") ? Boolean.valueOf(bool(table, "trust", false)) : null;
            var suspended = table.containsKey("suspended")
                    ? Boolean.valueOf(bool(table, "suspended", false)) : null;
            var accept = table.containsKey("accept") ? Boolean.valueOf(bool(table, "accept", false)) : null;
            Long cost = table.containsKey("cost") ? amount(table, "cost", 0) : null;
            if (cost != null && cost > Preferences.MAX_COST) {
                throw new NetException("invalid", "cost is 0.." + Preferences.MAX_COST);
            }
            spend(service, engine, computer, request);
            var sold = engine.locked(() -> {
                var router = engine.router(pos);
                var id = router.deviceId();
                var preferences = engine.preferences(id);
                var offered = engine.transit().bought(id).stream().filter(a -> a.seller().equals(other)).findFirst();
                if (accept != null && offered.isEmpty()) {
                    throw new NetException("not_found", "that router offers nothing");
                }
                if (Boolean.TRUE.equals(trust) && !router.trusted().contains(other)
                        && router.trusted().size() >= RouterState.MAX_TRUSTED) {
                    throw new NetException("limit", "too many trusted routers");
                }
                boolean preferred = preferences.peers().stream().anyMatch(p -> p.id().equals(other));
                if ((cost != null && cost != 0 || Boolean.TRUE.equals(suspended)) && !preferred
                        && preferences.peers().size() >= Preferences.MAX_PEERS) {
                    throw new NetException("limit", "at most " + Preferences.MAX_PEERS + " routers with a preference");
                }
                boolean selling = engine.transit().sold(id).stream().anyMatch(a -> a.buyer().equals(other));
                if (Boolean.FALSE.equals(sell) && !selling) throw new NetException("not_found", "no such agreement");
                if (forget) {
                    if (router.trusted().contains(other)) router.trust(other, false);
                    preferences.set(other, 0, false);
                    if (selling) engine.transit().remove(id, other);
                    offered.ifPresent(a -> engine.transit().accept(id, other, false));
                    engine.transit().routesChanged();
                    return null;
                }
                if (accept != null) engine.transit().accept(id, other, accept);
                Transit.Sold result = null;
                if (sale != null) {
                    try {
                        result = router.sell(other, sale, new CustomerBook.Options(request, -1));
                    } catch (NetException e) {
                        offered.ifPresent(a -> {
                            if (accept != null) engine.transit().accept(id, other, a.accepted());
                        });
                        throw e;
                    }
                }
                if (Boolean.FALSE.equals(sell)) engine.transit().remove(id, other);
                if (trust != null) router.trust(other, trust);
                if (cost != null || suspended != null) {
                    preferences.set(other, cost != null ? cost.intValue() : preferences.cost(other),
                            suspended != null ? suspended : preferences.suspended(other));
                    if (suspended != null && engine.transit().sold(id).stream().anyMatch(a -> a.buyer().equals(other))) {
                        engine.transit().suspend(id, other, suspended);
                    }
                    engine.transit().routesChanged();
                }
                return result;
            });
            if (sold == null) return one(true);
            var out = agreement(sold.agreement());
            if (request == null) return one(out);
            out.put("requestId", request);
            out.put("repeated", sold.repeated());
            return onDisk(service, request, sold.repeated(), out);
        });
    }
}
