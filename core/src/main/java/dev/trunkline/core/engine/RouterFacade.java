package dev.trunkline.core.engine;

import static dev.trunkline.core.engine.NetEngine.*;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.registry.ProviderLedger;
import dev.trunkline.core.nat.PortForward;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.router.RouterTier;
import dev.trunkline.core.router.Wan;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.firewall.Firewall;
import dev.trunkline.core.firewall.Rule;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.router.AddressAllocator;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.router.RouteEntry;
import dev.trunkline.core.router.Router;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.core.router.Transit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.Objects;

/**
 * What the router screens and programs see of one router, and what they may change. Every call takes the engine
 * lock.
 */
final class RouterFacade implements Router {
    private final NetEngine engine;
    private final NodePos pos;

    RouterFacade(NetEngine engine, NodePos pos) {
        this.engine = engine;
        this.pos = pos;
    }

    private <T> T with(java.util.function.Function<RouterState, T> action) {
        return engine.locked(() -> {
            var state = engine.routers.get(pos);
            if (state == null) throw new NetException("not_found", "the router was removed");
            engine.derived.refresh();
            return action.apply(state);
        });
    }

    @Override
    public DeviceId deviceId() {
        return with(state -> engine.devices.get(pos));
    }

    @Override
    public RouterRole role() {
        return with(state -> RouterRole.of(engine.graph.get(pos)));
    }

    @Override
    public RouterTier tier() {
        return with(state -> RouterTier.of(engine.graph.get(pos)));
    }

    @Override
    public Wan wan() {
        return with(state -> {
            var home = engine.homes.get(pos);
            if (home == null) return Wan.NONE;
            var up = home.uplink;
            return new Wan(engine.lines.state(pos), home.wan, up == null ? null : up.address().address(),
                    up == null ? null : up.gateway(), engine.lines.ofCustomer(engine.devices.get(pos)));
        });
    }

    @Override
    public List<PortForward> forwards() {
        return with(state -> state.nat.forwards());
    }

    @Override
    public void setForwards(List<PortForward> forwards) {
        with(state -> {
            state.nat.tier(RouterTier.of(engine.graph.get(pos)));
            state.nat.setForwards(forwards);
            revise(state);
            return null;
        });
    }

    @Override
    public int natSize() {
        return with(state -> state.nat.size());
    }

    @Override
    public int natLimit() {
        return with(state -> state.nat.limit());
    }

    @Override
    public String name() {
        return with(state -> state.name);
    }

    @Override
    public void setName(String name) {
        var clean = RouterState.checkName(name);
        with(state -> {
            state.name = clean;
            return changed(state);
        });
    }

    @Override
    public String portName(int port) {
        return with(state -> state.portNames[checkPort(port)]);
    }

    @Override
    public void setPortName(int port, String name) {
        var clean = RouterState.checkName(name);
        with(state -> {
            state.portNames[checkPort(port)] = clean;
            return changed(state);
        });
    }

    private int checkPort(int port) {
        if (port < 0 || port >= RouterState.PORTS) throw new NetException("invalid", "no such port");
        return port;
    }

    /** One revision for all the changes made under one lock, so that "save" or its undo counts as one. */
    private void revise(RouterState state) {
        if (!engine.revised.add(state)) return;
        state.revision++;
        engine.tellDevice(engine.devices.get(pos), null, "config");
    }

    private Void changed(RouterState state) {
        revise(state);
        engine.derived.invalidate(Derived.Reason.ROUTER);
        engine.derived.refresh();
        return null;
    }

    private DeviceId id() {
        return engine.devices.get(pos);
    }

    @Override
    public CustomerBook.Record record(DeviceId device) {
        return with(state -> engine.book.record(id(), device));
    }

    @Override
    public List<CustomerBook.Record> records() {
        return with(state -> engine.book.records(id()));
    }

    @Override
    public CustomerBook.Receipt receipt(String requestId) {
        return with(state -> engine.book.receipt(id(), requestId));
    }

    @Override
    public CustomerBook.State status(DeviceId device) {
        return with(state -> {
            var gate = engine.approvals.gates.get(pos);
            var found = engine.book.status(id(), device, state.barred.contains(device),
                    gate != null && gate.waiting.containsKey(device), state.rules.open(), engine.wallClock.getAsLong());
            // The provider's own computers need no service, so they are not shown as kept out.
            if (found == CustomerBook.State.CLOSED && engine.role(pos) == RouterRole.ACCESS) {
                for (int face = 0; face < RouterState.PORTS; face++) {
                    if (engine.ownCard(pos, new PortRef(pos, face), device)) return CustomerBook.State.OPEN;
                }
            }
            return found;
        });
    }

    @Override
    public CustomerBook.Result change(DeviceId device, CustomerBook.Change change, CustomerBook.Options options) {
        Objects.requireNonNull(change);
        return with(state -> {
            var me = id();
            var again = engine.book.repeated(me, device, change, options);
            if (again != null) return again;
            var held = engine.book.record(me, device);
            if (change.address != null && (held == null || !change.address.equals(held.address()))) {
                checkReserved(state, device, change.address);
            }
            if (change.approved != null) {
                if (!engine.approvals.on(pos)) throw new NetException("invalid", "approval is off there");
                var approved = engine.approvals.approved(pos);
                if (change.approved && approved.size() >= Approvals.MAX_APPROVED && !approved.contains(device)) {
                    throw new NetException("limit", "at most " + Approvals.MAX_APPROVED + " approved devices");
                }
            }
            var before = engine.book.record(me, device);
            var followed = engine.book.owner(me, device);
            var result = engine.book.apply(me, device, change, options, engine.wallClock.getAsLong());
            var after = result.record();
            if (change.setAddress
                    && !Objects.equals(before == null ? null : before.address(), after.address())) {
                readdress(state, device, after.address());
            }
            if (change.blocked != null) {
                if (change.blocked) {
                    var owner = engine.customerOwner(pos, device);
                    if (!owner.isEmpty()) engine.book.owner(me, device, owner);
                } else {
                    engine.restore(pos, device, followed);
                }
                engine.derived.bar();
                state.flows.clear();
            }
            if (change.approved != null) {
                if (change.approved) engine.approvals.approve(pos, device);
                else engine.approvals.refuse(pos, device);
            }
            if (change.service() || change.noService) engine.tellDevice(me, device, "service");
            // Nothing of the network is derived from a record: blocks are applied above and an address by
            // readdress, so many changes in one tick rebuild nothing.
            revise(state);
            return result;
        });
    }

    @Override
    public boolean forget(DeviceId device) {
        return with(state -> {
            var me = id();
            var old = engine.book.record(me, device);
            if (old == null) return false;
            var followed = engine.book.owner(me, device);
            engine.book.forget(me, device);
            if (old.address() != null) readdress(state, device, null);
            if (old.blocked()) {
                engine.restore(pos, device, followed);
                state.flows.clear();
            }
            engine.derived.bar();
            if (old.service()) engine.tellDevice(me, device, "service");
            revise(state);
            return true;
        });
    }

    /** Throws unless the address can be reserved for the device on one of this router's networks. */
    private void checkReserved(RouterState state, DeviceId device, Ip4 address) {
        boolean usable = false;
        var home = engine.homes.get(pos);
        var networks = new ArrayList<PortConfig>();
        for (int i = 0; i < RouterState.PORTS; i++) {
            if (home == null) networks.add(state.ports[i]);
        }
        if (home != null) networks.add(state.homeLan);
        for (var config : networks) {
            var subnet = config.address();
            if (subnet == null) continue;
            if (subnet.address().equals(address)) {
                throw new NetException("invalid", "that is the router's own address");
            }
            usable |= subnet.contains(address) && new Cidr(address, subnet.prefix()).isHostAddress();
        }
        if (!usable) throw new NetException("invalid", "that address is not on any of this router's networks");
        for (int i = 0; i < RouterState.PORTS; i++) {
            var port = new PortRef(pos, i);
            var subnet = engine.config(new PortRef(pos, i)).address();
            if (subnet != null && subnet.contains(address) && engine.topology.segmentOf(port) != null
                    && engine.dhcp.setByHand(port, address, device)) {
                throw new NetException("exists", "another computer already uses that address");
            }
        }
        if (engine.forwarding.reservedForAnother(id(), address, device)) {
            throw new NetException("exists", "that address is reserved for another device");
        }
    }

    /** The device, and whoever holds its reserved address, ask for an address again straight away. */
    private void readdress(RouterState state, DeviceId device, Ip4 address) {
        state.homeLeases.remove(device);
        for (var pool : state.leases) {
            pool.remove(device);
            if (address != null) {
                pool.leases().stream().filter(l -> l.address().equals(address)).forEach(l -> pool.remove(l.client()));
            }
        }
        engine.derived.invalidate(Derived.Reason.ROUTER);
        engine.derived.refresh();
        var mine = attachedDevices().stream().map(Router.Device::id).collect(java.util.stream.Collectors.toSet());
        for (var host : engine.hosts.values()) {
            for (var iface : host.interfaces.values()) {
                if (iface.staticMode || iface.address == null || !mine.contains(iface.device)) continue;
                if (iface.device.equals(device) || iface.address.address().equals(address)) engine.dhcp.unbind(iface);
            }
        }
        engine.derived.refresh();
    }

    @Override
    public Set<DeviceId> barred() {
        // Replaced as a whole, never altered: it may be handed out as it is.
        return with(state -> state.barred);
    }

    private List<Router.Device> attachedDevices() {
        var out = new LinkedHashMap<DeviceId, Router.Device>();
        for (int i = 0; i < RouterState.PORTS; i++) {
            var port = new PortRef(pos, i);
            var segment = engine.topology.segmentOf(port);
            if (segment == null || !engine.topology.linked(port)) continue;
            // The segment's interfaces, in the order of the hosts: see rebuildIndex.
            for (var member : engine.members.getOrDefault(segment.id, List.of())) {
                engine.interfaceLooks++;
                if (!member.iface().anycast) out.putIfAbsent(member.iface().device, engine.inspect.listed(member.host(), member.iface(), i));
            }
        }
        return new ArrayList<>(out.values());
    }

    @Override
    public List<Router.Device> devices() {
        return with(state -> {
            var out = attachedDevices();
            var present = out.stream().map(Router.Device::id).collect(java.util.stream.Collectors.toSet());
            for (var record : engine.book.records(id())) {
                var id = record.device();
                if (!present.contains(id)) {
                    out.add(new Router.Device(id, -1, null, 0, null, false, false, false, 0, 0, 0, 0));
                }
            }
            return out;
        });
    }

    @Override
    public Set<DeviceId> trusted() {
        return with(state -> Set.copyOf(state.trusted));
    }

    @Override
    public boolean conflicted(int port) {
        return with(state -> engine.conflictedPorts.contains(new PortRef(pos, checkPort(port))));
    }

    @Override
    public int revision() {
        return with(state -> state.revision);
    }

    @Override
    public List<PortStatus> ports() {
        return with(state -> {
            var out = new ArrayList<PortStatus>();
            for (int i = 0; i < RouterState.PORTS; i++) {
                var c = state.counters[i];
                var ref = new PortRef(pos, i);
                var shown = engine.homes.inside(ref) ? state.homeLan : engine.config(ref);
                out.add(new PortStatus(i, engine.topology.linked(ref), shown, c.rxPackets,
                        c.txPackets, c.rxBytes, c.txBytes, c.drops));
            }
            return out;
        });
    }

    @Override
    public void setPort(int port, PortConfig config) {
        with(state -> {
            if (port < 0 || port >= RouterState.PORTS) throw new NetException("invalid", "no such port");
            var home = engine.homes.get(pos);
            if (home != null && port == home.wan) {
                // The provider gives this side its address; only whether it is on can be set.
                var given = home.uplink == null ? null : home.uplink.address();
                if (config.address() != null && !config.address().equals(given)) {
                    throw new NetException("invalid", "the provider gives this port its address");
                }
                var old = state.ports[port];
                state.ports[port] = new PortConfig(old.address(), old.auto(), old.dhcp(), old.rangeStart(),
                        old.rangeEnd(), old.dns(), config.enabled());
                revise(state);
                engine.derived.invalidate(Derived.Reason.ROUTER);
                engine.derived.refresh();
                return null;
            }
            // "Automatic" on a home network means the usual home address.
            var wanted = config;
            if (home != null && config.address() == null && config.auto()) {
                var usual = RouterState.HOME_LAN;
                wanted = new PortConfig(usual.address(), false, config.dhcp(), usual.rangeStart(),
                        usual.rangeEnd(), config.dns(), config.enabled());
            }
            var address = wanted.address();
            if (address != null) {
                if (address.prefix() < 8 || address.prefix() > 30 || !address.isHostAddress()
                        || AddressAllocator.RESERVED.contains(address.address())
                        || address.address().value() >>> 24 == 127 || address.address().value() >>> 28 >= 14
                        || address.address().value() >>> 24 == 0) {
                    throw new NetException("invalid", "unusable port address");
                }
                for (var bound : new Ip4[] { wanted.rangeStart(), wanted.rangeEnd() }) {
                    if (bound != null && !address.contains(bound)) {
                        throw new NetException("invalid", "DHCP range is outside the subnet");
                    }
                }
                if (wanted.firstLease().compareTo(wanted.lastLease()) > 0) {
                    throw new NetException("invalid", "DHCP range is empty");
                }
            } else if (wanted.rangeStart() != null || wanted.rangeEnd() != null) {
                throw new NetException("invalid", "a DHCP range needs an address");
            }
            if (wanted.dns().size() > 4) throw new NetException("invalid", "too many DNS servers");
            if (address != null && ProviderLedger.PUBLIC.overlaps(address)
                    && !engine.registry.providers().mayUse(engine.graph.get(pos).attribute("owner"), address.canonical())) {
                throw new NetException("denied", "this public block belongs to a provider you do not own");
            }
            if (home != null) {
                // The home network has one setting, whichever of its ports it is named by.
                if (!java.util.Objects.equals(state.homeLan.address(), address)) state.homeLeases.clear();
                state.homeLan = wanted;
                revise(state);
                engine.derived.invalidate(Derived.Reason.ROUTER);
                engine.derived.refresh();
                return null;
            }
            var old = state.ports[port];
            if (!java.util.Objects.equals(old.address(), address)) {
                state.leases[port].clear();
                engine.allocator.release(holder(pos, port));
                // An unavailable prefix is still usable locally, but is not announced to other routers.
                if (address != null) engine.allocator.claim(address, engine.owner(pos), holder(pos, port));
            }
            state.ports[port] = wanted;
            revise(state);
            engine.derived.invalidate(Derived.Reason.ROUTER);
            engine.derived.refresh();
            return null;
        });
    }

    @Override
    public List<RouteEntry> routes() {
        return with(state -> {
            var out = new ArrayList<>(engine.routing.localRoutes(pos));
            out.addAll(engine.automatic.getOrDefault(pos, List.of()));
            return out;
        });
    }

    @Override
    public void addRoute(Cidr prefix, Ip4 via, int metric) {
        if (engine.locked(() -> engine.homes.get(pos) != null)) {
            throw new NetException("denied", "a home router has one route out, by its provider side");
        }
        with(state -> {
            var canonical = prefix.canonical();
            if (metric < 0 || metric > 1000) throw new NetException("invalid", "metric must be 0..1000");
            if (state.staticRoutes.containsKey(canonical)) throw new NetException("exists", "a route for this prefix exists");
            if (state.staticRoutes.size() >= RouterState.MAX_STATIC_ROUTES) throw new NetException("limit", "too many routes");
            state.staticRoutes.put(canonical, new RouterState.StaticRoute(canonical, via, metric));
            revise(state);
            engine.derived.invalidate(Derived.Reason.ROUTER);
            engine.localCache.remove(pos);
            return null;
        });
    }

    @Override
    public void removeRoute(Cidr prefix) {
        with(state -> {
            if (state.staticRoutes.remove(prefix.canonical()) == null) throw new NetException("not_found", "no such route");
            revise(state);
            engine.derived.invalidate(Derived.Reason.ROUTER);
            engine.localCache.remove(pos);
            return null;
        });
    }

    @Override
    public List<Rule> firewall() {
        return with(state -> List.copyOf(state.firewall));
    }

    @Override
    public void setFirewall(List<Rule> rules) {
        with(state -> {
            if (rules.size() > Firewall.MAX_RULES) throw new NetException("limit", "too many rules");
            var copy = List.copyOf(rules);
            state.firewall.clear();
            state.firewall.addAll(copy);
            state.flows.clear();
            revise(state);
            engine.derived.invalidate(Derived.Reason.ROUTER);
            return null;
        });
    }

    @Override
    public List<PortLease> leases() {
        return with(state -> {
            var out = new ArrayList<PortLease>();
            var home = engine.homes.get(pos);
            for (int i = 0; i < RouterState.PORTS; i++) {
                // A home router has one pool, for the home network as a whole.
                if (home != null && i != home.lan) continue;
                var pool = engine.pool(new PortRef(pos, i));
                pool.expire(engine.now);
                for (var lease : pool.leases()) {
                    if (lease.bound()) out.add(new PortLease(i, lease, (lease.expiresTick() - engine.now) / 20));
                }
            }
            return out;
        });
    }

    @Override
    public List<Neighbour> neighbours() {
        return with(state -> {
            var out = new ArrayList<Neighbour>();
            for (int i = 0; i < RouterState.PORTS; i++) {
                var port = new PortRef(pos, i);
                if (!engine.active(port)) continue;
                for (var other : engine.topology.segmentOf(port).members) {
                    if (other.face() >= 0 && !other.pos().equals(pos) && engine.active(other)) {
                        out.add(new Neighbour(engine.devices.get(other.pos()),
                                engine.config(other).address().address(), i));
                    }
                }
            }
            return out;
        });
    }

    @Override
    public void trust(DeviceId other, boolean trusted) {
        with(state -> {
            if (!trusted) state.trusted.remove(other);
            else if (state.trusted.size() >= RouterState.MAX_TRUSTED && !state.trusted.contains(other)) {
                throw new NetException("limit", "too many trusted routers");
            } else state.trusted.add(other);
            revise(state);
            engine.derived.invalidate(Derived.Reason.ROUTER);
            engine.derived.refresh();
            return null;
        });
    }

    @Override
    public AccessRules rules() {
        return with(state -> state.rules);
    }

    @Override
    public void setRules(AccessRules rules) {
        Objects.requireNonNull(rules);
        with(state -> {
            state.rules = rules;
            engine.routesStale = true;
            revise(state);
            engine.dhcp.askForPortal(pos, state);
            return null;
        });
    }

    @Override
    public Transit.Sold sell(DeviceId neighbour, Router.Sale sale, CustomerBook.Options options) {
        Objects.requireNonNull(neighbour);
        return with(state -> {
            var me = id();
            long wall = engine.wallClock.getAsLong();
            var subject = "neighbour:" + neighbour;
            var text = sale.toString();
            var request = options.requestId();
            if (request != null) {
                var receipt = engine.book.repeated(me, request, subject, text);
                if (receipt != null) return new Transit.Sold(sold(me, neighbour, receipt.result()), request, true);
            }
            if (request == null && (sale.addBytes() != 0 || sale.addSeconds() != 0)) {
                throw new NetException("invalid", "addBytes and addSeconds need a requestId");
            }
            if (options.revision() != -1) throw new NetException("invalid", "an agreement has no revision");
            if (request != null) engine.book.room(me, wall);
            var old = engine.transit.sold(me).stream().filter(a -> a.buyer().equals(neighbour)).findFirst()
                    .map(Transit.Agreement::terms).orElse(new Transit.Terms("", 0, -1, 0, List.of()));
            long bytes = sale.bytes() != null ? sale.bytes() : old.bytes();
            long ends = sale.ends() != null ? sale.ends() : old.ends();
            if (sale.addBytes() != 0) bytes = CustomerBook.addBytes(bytes, sale.addBytes());
            if (sale.addSeconds() != 0) ends = CustomerBook.addSeconds(ends, sale.addSeconds(), wall);
            engine.transit.offer(me, neighbour, new Transit.Terms(sale.name() != null ? sale.name() : old.name(),
                    sale.rate() != null ? sale.rate() : old.rate(), bytes, ends,
                    sale.routes() != null ? sale.routes() : old.routes()));
            var agreement = engine.transit.sold(me).stream().filter(a -> a.buyer().equals(neighbour)).findFirst()
                    .orElseThrow();
            if (request != null) {
                var terms = agreement.terms();
                engine.book.keep(me, request, subject, text, new Tree().put("name", terms.name()).put("rate", terms.rate())
                        .put("bytes", terms.bytes()).put("ends", terms.ends())
                        .put("routes", terms.routes().stream().map(Cidr::toString).toList())
                        .put("accepted", agreement.accepted() ? 1 : 0).put("state", agreement.state().name())
                        .put("up", agreement.up()).put("down", agreement.down()), wall);
            }
            return new Transit.Sold(agreement, request, false);
        });
    }

    private Transit.Agreement sold(DeviceId me, DeviceId neighbour, Tree kept) {
        var terms = new Transit.Terms(kept.getString("name"), kept.getLong("rate"), kept.getLong("bytes"),
                kept.getLong("ends"), kept.getStrings("routes").stream().map(Cidr::parse).toList());
        return new Transit.Agreement(me, neighbour, terms, kept.getLong("accepted") != 0,
                Transit.State.valueOf(kept.getString("state")), kept.getLong("up"), kept.getLong("down"));
    }

    @Override
    public DeviceId deviceAt(Ip4 address) {
        return with(state -> attachedDevices().stream().filter(d -> address.equals(d.address()))
                .map(Router.Device::id).findFirst().orElse(null));
    }
}
