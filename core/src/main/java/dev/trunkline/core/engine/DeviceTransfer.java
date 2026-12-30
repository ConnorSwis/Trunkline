package dev.trunkline.core.engine;

import static dev.trunkline.core.engine.NetEngine.*;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.host.NetIf;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.router.Preferences;
import dev.trunkline.core.router.Suggestions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A device which is taken along (internet contract section 14): what it keeps, reading it back, and putting it
 * back to new. Engine lock held by each call.
 */
final class DeviceTransfer {
    private final NetEngine engine;

    DeviceTransfer(NetEngine engine) {
        this.engine = engine;
    }

    /**
     * Everything the network keeps about the device block at {@code pos}, by whatever it is keyed: its device id,
     * settings, router records and grants, leases of a base, password, provisioning and interface settings. What
     * is only live (DHCP leases, flows, calls, subscribers, counters of links) is left out. Nothing is changed.
     */
    public Tree exportDevice(NodePos pos) {
        return engine.locked(() -> {
            var kept = new Tree();
            var spec = engine.graph.get(pos);
            var id = engine.devices.get(pos);
            if (spec == null || id == null) return kept;
            kept.put("device", id.value());
            var attributes = new ArrayList<String>();
            new TreeMap<>(spec.attributes()).forEach((key, value) -> {
                if (key.equals("owner")) return;
                attributes.add(key);
                attributes.add(value);
            });
            kept.put("attributes", attributes);
            var state = engine.routers.get(pos);
            if (state != null) {
                var tree = Persistence.routerTree(pos, state);
                for (var port : tree.getTrees("ports")) port.put("leases", List.of());
                kept.put("router", tree).put("transit", engine.transit.save(id)).put("customers", engine.book.save(id));
                var chosen = engine.preferences.get(id);
                if (chosen != null) kept.put("preferences", chosen.save());
                if (engine.borders.holds(id)) kept.put("borders", engine.borders.save(id));
                var suggestion = engine.suggestions.of(id);
                kept.put("suggestion", new Tree().put("home", suggestion.home()).put("search", suggestion.search())
                        .put("directory", suggestion.directory()));
            }
            if (radio(spec) && spec.kind() != NodeKind.TOWER_MAST) kept.put("base", engine.baseAccess.save(pos));
            if (engine.rights.holds(id)) kept.put("rights", engine.rights.save(id));
            var gate = engine.approvals.gates.get(pos);
            if (gate != null) kept.put("approval", Approvals.save(gate));
            var lock = engine.locks.get(pos);
            if (lock != null) {
                kept.put("lock", new Tree().put("salt", lock.salt().clone()).put("hash", lock.hash().clone()));
            }
            var homeLock = engine.homeLocks.get(pos);
            if (homeLock != null) {
                kept.put("homeLock", new Tree().put("salt", homeLock.salt().clone()).put("hash", homeLock.hash().clone()));
            }
            var provision = engine.deviceProvisions.get(id);
            if (provision != null) {
                kept.put("provision", new Tree().put("role", provision.role()).put("config", provision.config()));
            }
            var iface = engine.wired.get(pos);
            if (iface != null && !iface.anycast) engine.remember(iface);
            var settings = engine.saved.get(id);
            if (settings != null) {
                var tree = new Tree().put("static", settings.staticMode() ? 1 : 0).put("dns", Persistence.strings(settings.dns()))
                        .put("ssid", settings.ssid()).put("key", settings.key()).put("claim", settings.claim());
                Persistence.putIp(tree, "address", settings.address());
                Persistence.putIp(tree, "gateway", settings.gateway());
                kept.put("interface", tree);
            }
            return kept;
        });
    }

    /**
     * Applies what {@link #exportDevice} gave to the device block at {@code pos}, which is already a node. It gets
     * its old device id back unless another block has it, so that records, preferences and the rest which name it go
     * on applying. Its owner is that of the node. What the export does not have is left as it is.
     */
    public void importDevice(NodePos pos, Tree kept) {
        engine.run(() -> {
            var spec = engine.graph.get(pos);
            var current = engine.devices.get(pos);
            if (spec == null || current == null || !kept.has("device")) return;
            var was = new DeviceId(kept.getLong("device"));
            var id = engine.deviceIds.contains(was) ? current : was;
            if (kept.has("interface")) {
                var tree = kept.getTree("interface");
                engine.saved.put(id, new SavedIf(tree.getLong("static") != 0, Persistence.cidr(tree, "address"), Persistence.ip(tree, "gateway"),
                        Persistence.addresses(tree.getStrings("dns")), tree.getString("ssid"), tree.getString("key"),
                        tree.getLong("claim"), null, engine.now));
            }
            if (!id.equals(current)) renumber(pos, current, id);
            if (kept.has("attributes")) {
                var attributes = new LinkedHashMap<String, String>();
                var pairs = kept.getStrings("attributes");
                for (int i = 0; i + 1 < pairs.size(); i += 2) attributes.put(pairs.get(i), pairs.get(i + 1));
                var owner = spec.attribute("owner");
                if (!owner.isEmpty()) attributes.put("owner", owner);
                engine.put(new NodeSpec(pos, spec.kind(), spec.medium(), spec.faceMask(), attributes));
            }
            var state = engine.routers.get(pos);
            if (state != null && kept.has("router")) {
                var fresh = new RouterState();
                Persistence.restoreRouter(fresh, kept.getTree("router"));
                fresh.revision = state.revision + 1;
                engine.routers.put(pos, fresh);
                for (int port = 0; port < RouterState.PORTS; port++) {
                    engine.allocator.release(holder(pos, port));
                    var config = fresh.ports[port];
                    if (config.address() == null) continue;
                    // An address the router chose itself may have been given to another meanwhile.
                    if (!engine.allocator.claim(config.address(), engine.owner(pos), holder(pos, port)) && config.auto()) {
                        fresh.ports[port] = new PortConfig(null, true, config.dhcp(), config.rangeStart(),
                                config.rangeEnd(), config.dns(), config.enabled());
                    }
                }
                engine.book.load(id, kept.getTree("customers"));
                engine.transit.load(id, was, kept.getTree("transit"));
                if (kept.has("preferences")) {
                    var chosen = new Preferences(() -> engine.routesStale = true);
                    chosen.load(kept.getTree("preferences"));
                    engine.preferences.put(id, chosen);
                }
                var suggestion = kept.getTree("suggestion");
                engine.suggestions.set(id, new Suggestions.Suggestion(suggestion.getString("home"),
                        suggestion.getString("search"), suggestion.getString("directory")));
                if (kept.has("borders")) engine.borders.load(id, kept.getTree("borders"));
                engine.routesStale = true;
            }
            if (kept.has("rights")) engine.rights.load(id, kept.getTree("rights"));
            if (kept.has("approval")) engine.approvals.load(pos, kept.getTree("approval"));
            if (kept.has("base")) engine.baseAccess.load(pos, kept.getTree("base"));
            if (kept.has("lock")) {
                var tree = kept.getTree("lock");
                engine.locks.put(pos, new Lock(tree.getBytes("salt").clone(), tree.getBytes("hash").clone()));
            }
            if (kept.has("homeLock")) {
                var tree = kept.getTree("homeLock");
                engine.homeLocks.put(pos, new Lock(tree.getBytes("salt").clone(), tree.getBytes("hash").clone()));
            }
            if (kept.has("provision")) {
                var tree = kept.getTree("provision");
                engine.deviceProvisions.put(id, new Provision(tree.getString("role"), tree.getString("config")));
            }
            engine.basesDirty = true;
            engine.derived.invalidate(Derived.Reason.DEVICE);
        });
    }

    /** A node which was just placed takes back a device id. A telephone's service starts again on next use. */
    void renumber(NodePos pos, DeviceId old, DeviceId id) {
        var builtin = engine.builtins.remove(pos);
        if (builtin != null) {
            engine.faxes.remove(builtin.id);
            engine.phones.remove(builtin.id);
            engine.lockers.remove(builtin.id);
            engine.relays.remove(builtin.id);
            engine.hosts.remove(builtin.id);
            engine.listening.remove(builtin);
            engine.alarmAt.remove(builtin.id);
            var own = engine.wired.remove(pos);
            if (own != null) {
                engine.notBefore.remove(own);
                engine.portQueues.remove(own);
            }
        }
        var computer = engine.wired.get(pos);
        if (computer != null) engine.detach(computer.hostId, computer.name);
        engine.devices.put(pos, id);
        engine.deviceIds.remove(old);
        engine.deviceIds.add(id);
        engine.saved.remove(old);
        if (computer != null) engine.attachNic(computer.hostId, computer.name, pos);
        if (engine.graph.get(pos).kind() == NodeKind.REGISTRY) engine.registryHost(pos);
        engine.derived.invalidate(Derived.Reason.DEVICE);
    }

    /**
     * Whether nothing is set up about the device at {@code pos}: its settings are {@code defaults} (the owner
     * aside) and nothing is kept under its position or device id. Addresses a router chose itself, counters and an
     * offer of transit it has not accepted are not settings.
     */
    public boolean keepsNothing(NodePos pos, Map<String, String> defaults) {
        return engine.locked(() -> {
            var spec = engine.graph.get(pos);
            var id = engine.devices.get(pos);
            if (spec == null) return true;
            var attributes = new LinkedHashMap<>(spec.attributes());
            attributes.remove("owner");
            // What the engine remembers by itself, about this position, is no setting.
            attributes.remove("street");
            attributes.remove(Providers.SINCE);
            if (!attributes.equals(defaults) || engine.baseAccess.configured(pos) || secured(pos)
                    || engine.approvals.on(pos)) {
                return false;
            }
            if (id != null && (engine.book.holds(id) || engine.borders.holds(id) || engine.rights.holds(id))) return false;
            // The name an access point made from its first position would be another one elsewhere: it is kept
            // once somebody has chosen it (internet contract section 14).
            if (spec.kind() == NodeKind.ACCESS_POINT && chosen(Wireless.ssid(spec))) return false;
            var iface = engine.wired.get(pos);
            var settings = id == null ? null : engine.saved.get(id);
            boolean byHand = iface != null && !iface.anycast ? iface.staticMode
                    : settings != null && (settings.staticMode() || !settings.ssid().isEmpty());
            if (byHand) return false;
            var state = engine.routers.get(pos);
            return state == null || untouched(state) && !engine.transit.concerns(id)
                    && (engine.preferences.get(id) == null || engine.preferences.get(id).peers().isEmpty())
                    && engine.suggestions.of(id).equals(Suggestions.Suggestion.NONE);
        });
    }

    /** Whether any wireless interface, in use or remembered, is set to join the network of this name. */
    boolean chosen(String ssid) {
        if (ssid.isEmpty()) return false;
        for (var host : engine.hosts.values()) {
            for (var iface : host.interfaces.values()) {
                if (iface.wireless && ssid.equals(iface.ssid)) return true;
            }
        }
        // What an interface in use chose is in its own field; the saved copy of it may be older.
        var attached = engine.attachedDeviceIds();
        return engine.saved.entrySet().stream()
                .anyMatch(e -> ssid.equals(e.getValue().ssid()) && !attached.contains(e.getKey()));
    }

    /** Whether the device at {@code pos} has an admin password or was provisioned. */
    public boolean secured(NodePos pos) {
        return engine.locked(() -> engine.locks.containsKey(pos) || engine.homeLocks.containsKey(pos)
                || engine.devices.get(pos) != null && engine.deviceProvisions.containsKey(engine.devices.get(pos)));
    }

    static boolean untouched(RouterState state) {
        for (int i = 0; i < RouterState.PORTS; i++) {
            var config = state.ports[i];
            if (!config.enabled() || !config.auto() || !config.dhcp() || config.rangeStart() != null
                    || config.rangeEnd() != null || !config.dns().isEmpty() || !state.portNames[i].isEmpty()) {
                return false;
            }
        }
        return state.name.isEmpty() && state.staticRoutes.isEmpty() && state.firewall.isEmpty()
                && state.trusted.isEmpty() && state.rules.equals(AccessRules.OPEN)
                && state.homeLan.equals(RouterState.HOME_LAN) && state.nat.forwards().isEmpty();
    }

    /** Removes the admin password and provisioning of the device at {@code pos}. */
    public void unsecure(NodePos pos) {
        engine.run(() -> {
            engine.locks.remove(pos);
            engine.unlocked.values().forEach(list -> list.remove(pos));
            engine.homeLocks.remove(pos);
            engine.homeUnlocked.values().forEach(list -> list.remove(pos));
            var id = engine.devices.get(pos);
            if (id != null) engine.deviceProvisions.remove(id);
        });
    }

    /**
     * Factory reset of the device block at {@code pos}: the settings become {@code defaults}, and everything kept
     * under its position or id goes. The owner and the device id stay: the id is the hardware.
     */
    public void resetDevice(NodePos pos, Map<String, String> defaults) {
        engine.run(() -> {
            var spec = engine.graph.get(pos);
            var id = engine.devices.get(pos);
            if (spec == null || id == null) return;
            unsecure(pos);
            engine.approvals.forget(pos);
            engine.forgetBase(pos);
            engine.forgetService(id);
            engine.saved.remove(id);
            var iface = engine.wired.get(pos);
            if (iface != null && !iface.anycast && iface.staticMode) {
                iface.staticMode = false;
                iface.staticAddress = iface.address = null;
                iface.staticGateway = iface.gateway = null;
                iface.staticDns = iface.dns = List.of();
                iface.dhcp = NetIf.Dhcp.IDLE;
            }
            var attributes = new LinkedHashMap<>(defaults);
            var owner = spec.attribute("owner");
            if (!owner.isEmpty()) attributes.put("owner", owner);
            engine.put(new NodeSpec(pos, spec.kind(), spec.medium(), spec.faceMask(), attributes));
            var state = engine.routers.get(pos);
            if (state != null) {
                var fresh = new RouterState();
                fresh.revision = state.revision + 1;
                engine.routers.put(pos, fresh);
                for (int port = 0; port < RouterState.PORTS; port++) {
                    engine.allocator.release(holder(pos, port));
                    engine.portQueues.remove(new PortRef(pos, port));
                }
                engine.transit.forget(id);
                engine.suggestions.forget(id);
                engine.preferences.remove(id);
                engine.opLog.forget(id.toString());
                engine.routesStale = true;
                engine.tellDevice(id, null, "config");
            }
            engine.basesDirty = true;
            engine.derived.invalidate(Derived.Reason.DEVICE);
        });
    }

    /**
     * A record of a device with this id is gone for good: agreements which others still hold with it go too,
     * unless a block has the id.
     */
    public void discardDevice(DeviceId id) {
        engine.run(() -> {
            if (engine.deviceIds.contains(id)) return;
            engine.transit.forget(id);
            engine.suggestions.forget(id);
            engine.preferences.remove(id);
            engine.opLog.forget(id.toString());
            engine.forgetService(id);
        });
    }
}
