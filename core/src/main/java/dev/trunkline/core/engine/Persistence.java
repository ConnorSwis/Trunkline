package dev.trunkline.core.engine;

import static dev.trunkline.core.engine.NetEngine.*;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.dhcp.LeasePool;
import dev.trunkline.core.firewall.Rule;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.persist.PersistException;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.router.AddressAllocator;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.router.Preferences;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Writing the network to its saved tree and reading it back. Engine lock held.
 */
final class Persistence {
    private final NetEngine engine;

    Persistence(NetEngine engine) {
        this.engine = engine;
    }

    static List<String> strings(List<Ip4> addresses) {
        return addresses.stream().map(Ip4::toString).toList();
    }

    static List<Ip4> addresses(List<String> strings) {
        return strings.stream().map(Ip4::parse).toList();
    }

    static void putIp(Tree tree, String key, Object value) {
        if (value != null) tree.put(key, value.toString());
    }

    static Ip4 ip(Tree tree, String key) {
        return tree.has(key) ? Ip4.parse(tree.getString(key)) : null;
    }

    static Cidr cidr(Tree tree, String key) {
        return tree.has(key) ? Cidr.parse(tree.getString(key)) : null;
    }

    static String optional(Tree tree, String key) {
        return tree.has(key) ? tree.getString(key) : null;
    }

    static Tree routerTree(NodePos pos, RouterState state) {
        var ports = new ArrayList<Tree>();
        for (int i = 0; i < RouterState.PORTS; i++) {
            ports.add(portTree(state.ports[i]).put("leases", leaseTrees(state.leases[i])));
        }
        var routes = new ArrayList<Tree>();
        for (var route : state.staticRoutes.values()) {
            routes.add(new Tree().put("prefix", route.prefix().toString()).put("via", route.via().toString())
                    .put("metric", route.metric()));
        }
        var rules = new ArrayList<Tree>();
        for (var rule : state.firewall) {
            var tree = new Tree().put("allow", rule.allow() ? 1 : 0).put("low", rule.portLow())
                    .put("high", rule.portHigh());
            putIp(tree, "proto", rule.proto());
            putIp(tree, "from", rule.from());
            putIp(tree, "to", rule.to());
            rules.add(tree);
        }
        var access = new Tree().put("open", state.rules.open() ? 1 : 0)
                .put("free", state.rules.free().stream().map(Cidr::toString).toList());
        putIp(access, "portal", state.rules.portal());
        var homeLan = portTree(state.homeLan).put("leases", leaseTrees(state.homeLeases));
        return new Tree().put("pos", pos.toString()).put("name", state.name)
                .put("homeLan", homeLan).put("forwards", state.nat.save())
                .put("rules", access).put("portNames", List.of(state.portNames))
                .put("ports", ports).put("routes", routes)
                .put("firewall", rules).put("trusted", state.trusted.stream().map(DeviceId::toString).toList());
    }

    private static Tree portTree(PortConfig config) {
        var port = new Tree().put("auto", config.auto() ? 1 : 0).put("dhcp", config.dhcp() ? 1 : 0)
                .put("enabled", config.enabled() ? 1 : 0).put("dns", strings(config.dns()));
        putIp(port, "address", config.address());
        putIp(port, "start", config.rangeStart());
        putIp(port, "end", config.rangeEnd());
        return port;
    }

    private static List<Tree> leaseTrees(LeasePool pool) {
        var leases = new ArrayList<Tree>();
        for (var lease : pool.leases()) {
            leases.add(new Tree().put("client", lease.client().value()).put("address", lease.address().toString())
                    .put("expires", lease.expiresTick()).put("bound", lease.bound() ? 1 : 0));
        }
        return leases;
    }

    private static PortConfig portConfig(Tree port) {
        return new PortConfig(cidr(port, "address"), port.getLong("auto") != 0, port.getLong("dhcp") != 0,
                ip(port, "start"), ip(port, "end"), addresses(port.getStrings("dns")), port.getLong("enabled") != 0);
    }

    private static void restoreLeases(LeasePool pool, Tree port) {
        for (var lease : port.getTrees("leases")) {
            pool.restore(new LeasePool.Lease(new DeviceId(lease.getLong("client")),
                    Ip4.parse(lease.getString("address")), lease.getLong("expires"), lease.getLong("bound") != 0));
        }
    }

    static void restoreRouter(RouterState state, Tree tree) {
        var ports = tree.getTrees("ports");
        for (int i = 0; i < RouterState.PORTS; i++) {
            var port = ports.get(i);
            state.ports[i] = portConfig(port);
            restoreLeases(state.leases[i], port);
        }
        state.homeLan = portConfig(tree.getTree("homeLan"));
        restoreLeases(state.homeLeases, tree.getTree("homeLan"));
        if (tree.has("forwards")) state.nat.load(tree.getTree("forwards"));
        for (var route : tree.getTrees("routes")) {
            var prefix = Cidr.parse(route.getString("prefix"));
            state.staticRoutes.put(prefix,
                    new RouterState.StaticRoute(prefix, Ip4.parse(route.getString("via")), route.getInt("metric")));
        }
        for (var rule : tree.getTrees("firewall")) {
            state.firewall.add(new Rule(rule.getLong("allow") != 0, rule.has("proto") ? rule.getString("proto") : null,
                    cidr(rule, "from"), cidr(rule, "to"), rule.getInt("low"), rule.getInt("high")));
        }
        tree.getStrings("trusted").forEach(id -> state.trusted.add(DeviceId.parse(id)));
        state.name = tree.getString("name");
        var portNames = tree.getStrings("portNames");
        for (int i = 0; i < RouterState.PORTS; i++) state.portNames[i] = portNames.get(i);
        var rules = tree.getTree("rules");
        state.rules = new AccessRules(rules.getLong("open") != 0, optional(rules, "portal"),
                rules.getStrings("free").stream().map(Cidr::parse).toList());
    }

    /**
     * A block as it is saved. The same tree is given again while the block is unchanged, so that saving does not
     * build a large network afresh every time; callers of {@link #save} must not change it.
     */
    Tree nodeTree(NodeSpec spec) {
        var id = engine.devices.get(spec.pos());
        var kept = engine.savedNodes.get(spec.pos());
        if (kept != null && kept.spec().equals(spec) && Objects.equals(kept.id(), id)) return kept.tree();
        var tree = new Tree().put("pos", spec.pos().toString()).put("kind", spec.kind().name())
                .put("medium", spec.medium().name()).put("faces", spec.faceMask());
        var attributes = new ArrayList<String>();
        new TreeMap<>(spec.attributes()).forEach((k, v) -> {
            attributes.add(k);
            attributes.add(v);
        });
        tree.put("attributes", attributes);
        if (id != null) tree.put("device", id.value());
        engine.savedNodes.put(spec.pos(), new SavedNode(spec, id, tree));
        return tree;
    }

    /** A consistent snapshot of everything persistent. */
    public Tree save() {
        return engine.locked(() -> {
            for (var host : engine.hosts.values()) {
                for (var iface : host.interfaces.values()) {
                    // In use, so never trimmed: an unchanged one keeps its stamp, so that an idle world saves alike.
                    var before = engine.saved.get(iface.device);
                    engine.remember(iface);
                    var after = engine.saved.get(iface.device);
                    if (before != null && after != null && before.sameSettings(after)) engine.saved.put(iface.device, before);
                }
            }
            for (var state : engine.routers.values()) {
                for (var pool : state.leases) pool.expire(engine.now);
                state.homeLeases.expire(engine.now);
            }
            var root = MIGRATIONS.header().put("now", engine.now).put("claims", engine.claims);

            var nodes = new ArrayList<Tree>();
            for (var spec : engine.graph.nodes()) nodes.add(nodeTree(spec));
            if (engine.savedNodes.size() > nodes.size()) engine.savedNodes.keySet().removeIf(pos -> engine.graph.get(pos) == null);
            root.put("nodes", nodes);

            var routerTrees = new ArrayList<Tree>();
            engine.routers.forEach((pos, state) -> routerTrees.add(routerTree(pos, state)));
            root.put("routers", routerTrees);

            root.put("prefixes", engine.allocator.claims().stream().map(c -> new Tree().put("prefix", c.prefix().toString())
                    .put("owner", c.owner()).put("holder", c.holder())).toList());

            var interfaces = new ArrayList<Tree>();
            engine.saved.forEach((device, s) -> {
                var tree = new Tree().put("device", device.value()).put("static", s.staticMode() ? 1 : 0)
                        .put("dns", strings(s.dns())).put("ssid", s.ssid()).put("key", s.key()).put("claim", s.claim())
                        .put("used", s.used());
                putIp(tree, "address", s.address());
                putIp(tree, "gateway", s.gateway());
                putIp(tree, "last", s.lastAddress());
                interfaces.add(tree);
            });
            root.put("interfaces", interfaces);

            var lockTrees = new ArrayList<Tree>();
            engine.locks.forEach((pos, l) -> lockTrees.add(new Tree().put("pos", pos.toString()).put("salt", l.salt().clone())
                    .put("hash", l.hash().clone())));
            root.put("locks", lockTrees);

            var homeLockTrees = new ArrayList<Tree>();
            engine.homeLocks.forEach((pos, l) -> homeLockTrees.add(new Tree().put("pos", pos.toString())
                    .put("salt", l.salt().clone()).put("hash", l.hash().clone())));
            root.put("homeLocks", homeLockTrees);

            var provisionTrees = new ArrayList<Tree>();
            engine.provisions.forEach((id, p) -> provisionTrees.add(new Tree().put("host", id.longValue())
                    .put("role", p.role()).put("config", p.config())));
            root.put("provisions", provisionTrees);
            var deviceTrees = new ArrayList<Tree>();
            engine.deviceProvisions.forEach((id, p) -> deviceTrees.add(new Tree().put("device", id.value())
                    .put("role", p.role()).put("config", p.config())));
            root.put("deviceProvisions", deviceTrees);
            var phoneTrees = new ArrayList<Tree>();
            engine.phones.blockConfigs().forEach((pos, config) -> {
                var tree = new Tree().put("pos", pos.toString()).put("number", config.number());
                putIp(tree, "domain", config.domain());
                putIp(tree, "exchange", config.exchange());
                putIp(tree, "account", config.account());
                if (config.password() != null) tree.put("password", config.password());
                phoneTrees.add(tree);
            });
            root.put("phones", phoneTrees);
            root.put("opLog", engine.opLog.save()).put("transit", engine.transit.save()).put("customers", engine.book.save())
                    .put("suggestions", engine.suggestions.save()).put("baseAccess", engine.baseAccess.save());
            var preferenceTrees = new ArrayList<Tree>();
            new TreeMap<>(engine.preferences).forEach((router, chosen) -> {
                if (!chosen.peers().isEmpty()) {
                    preferenceTrees.add(new Tree().put("router", router.value()).put("data", chosen.save()));
                }
            });
            root.put("preferences", preferenceTrees);
            root.put("borders", engine.borders.save()).put("rights", engine.rights.save());
            root.put("approvals", engine.approvals.save());
            root.put("cableOwners", engine.cables.save());
            return root.put("registry", engine.registry.save());
        });
    }

    /**
     * Restores an engine. Throws {@link PersistException} for damaged data or a version this build does not
     * know; the caller must then keep the stored data untouched.
     */
    public static NetEngine load(NetLimits limits, long seed, EventSink sink, Tree stored) {
        var root = MIGRATIONS.upgrade(stored);
        var engine = new NetEngine(limits, seed, sink);
        try {
            engine.run(() -> engine.persistence.restore(root));
        } catch (PersistException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new PersistException("damaged network data: " + e.getMessage());
        }
        return engine;
    }

    void restore(Tree root) {
        engine.now = root.getLong("now");
        engine.loadedAt = engine.now;
        engine.claims = root.getLong("claims");
        engine.registry.load(root.getTree("registry"));
        var registryNodes = new ArrayList<NodePos>();
        for (var tree : root.getTrees("nodes")) {
            var attributes = new LinkedHashMap<String, String>();
            var pairs = tree.getStrings("attributes");
            for (int i = 0; i + 1 < pairs.size(); i += 2) attributes.put(pairs.get(i), pairs.get(i + 1));
            var spec = new NodeSpec(NodePos.parse(tree.getString("pos")), NodeKind.valueOf(tree.getString("kind")),
                    Medium.valueOf(tree.getString("medium")), tree.getInt("faces"), attributes);
            engine.graph.put(spec);
            if (tree.has("device")) {
                var id = new DeviceId(tree.getLong("device"));
                engine.devices.put(spec.pos(), id);
                engine.deviceIds.add(id);
            }
            if (spec.kind() == NodeKind.ROUTER) engine.routers.put(spec.pos(), new RouterState());
            if (spec.kind() == NodeKind.REGISTRY) registryNodes.add(spec.pos());
        }
        for (var tree : root.getTrees("routers")) {
            var state = engine.routers.get(NodePos.parse(tree.getString("pos")));
            if (state == null) throw new PersistException("router state without a router");
            restoreRouter(state, tree);
        }
        for (var tree : root.getTrees("prefixes")) {
            engine.allocator.restore(new AddressAllocator.Claim(Cidr.parse(tree.getString("prefix")), tree.getString("owner"),
                    tree.getString("holder")));
        }
        for (var tree : root.getTrees("interfaces")) {
            engine.saved.put(new DeviceId(tree.getLong("device")), new SavedIf(tree.getLong("static") != 0,
                    cidr(tree, "address"), ip(tree, "gateway"), addresses(tree.getStrings("dns")), tree.getString("ssid"),
                    tree.getString("key"), tree.getLong("claim"), ip(tree, "last"),
                    tree.has("used") ? tree.getLong("used") : engine.now));
        }
        for (var tree : root.getTrees("locks")) {
            engine.locks.put(NodePos.parse(tree.getString("pos")), new Lock(tree.getBytes("salt").clone(), tree.getBytes("hash").clone()));
        }
        if (root.has("homeLocks")) {
            for (var tree : root.getTrees("homeLocks")) {
                engine.homeLocks.put(NodePos.parse(tree.getString("pos")),
                        new Lock(tree.getBytes("salt").clone(), tree.getBytes("hash").clone()));
            }
        }
        for (var tree : root.getTrees("provisions")) {
            engine.provisions.put(tree.getInt("host"), new Provision(tree.getString("role"), tree.getString("config")));
        }
        for (var tree : root.getTrees("deviceProvisions")) {
            engine.deviceProvisions.put(new DeviceId(tree.getLong("device")),
                    new Provision(tree.getString("role"), tree.getString("config")));
        }
        engine.opLog.load(root.getTree("opLog"));
        engine.transit.load(root.getTree("transit"));
        engine.book.load(root.getTree("customers"));
        engine.suggestions.load(root.getTree("suggestions"));
        engine.baseAccess.load(root.getTree("baseAccess"));
        for (var tree : root.getTrees("preferences")) {
            var chosen = new Preferences();
            chosen.load(tree.getTree("data"));
            engine.preferences.put(new DeviceId(tree.getLong("router")), chosen);
        }
        if (root.has("borders")) engine.borders.load(root.getTree("borders"));
        if (root.has("rights")) engine.rights.load(root.getTree("rights"));
        // What ran out while the world was closed is not news now.
        engine.book.ended(engine.wallClock.getAsLong());
        for (var tree : root.getTrees("approvals")) {
            var pos = NodePos.parse(tree.getString("pos"));
            if (engine.graph.get(pos) == null) throw new PersistException("approval without a device");
            engine.approvals.load(pos, tree);
        }
        for (var pos : registryNodes) engine.registryHost(pos);
        engine.cables.load(root.getTrees("cableOwners"));
        engine.derived.refresh();
        for (var tree : root.getTrees("phones")) {
            var pos = NodePos.parse(tree.getString("pos"));
            engine.phones.configure(engine.phones.hostId(pos), new PhoneConfig(tree.getString("number"), optional(tree, "domain"),
                    optional(tree, "exchange"), optional(tree, "account"),
                    tree.has("password") ? tree.getBytes("password") : null));
        }
    }
}
