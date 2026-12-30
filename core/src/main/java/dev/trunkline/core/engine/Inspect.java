package dev.trunkline.core.engine;

import dev.trunkline.core.host.Serving;
import static dev.trunkline.core.engine.NetEngine.*;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.NetIf;
import dev.trunkline.core.router.Router;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.core.router.Transit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * What screens, commands and diagnoses read of the network without changing it. Engine lock held by each call.
 */
final class Inspect {
    private final NetEngine engine;

    Inspect(NetEngine engine) {
        this.engine = engine;
    }

    /** What the network holds and how full it is, for {@code /trunkline stats}. Cheap: nothing is searched. */
    public List<Stats.Gauge> gauges() {
        return engine.locked(() -> {
            var out = new ArrayList<Stats.Gauge>();
            out.add(new Stats.Gauge("hosts", engine.hosts.size(), 0, "count"));
            out.add(new Stats.Gauge("hosts_scheduled", engine.alarmAt.size(), engine.hosts.size(), "count"));
            out.add(new Stats.Gauge("devices", engine.devices.size(), 0, "count"));
            out.add(new Stats.Gauge("cables_and_devices", engine.graph.size(), 0, "count"));
            out.add(new Stats.Gauge("packets_in_flight", engine.inFlight, engine.limits.maxInFlight, "count"));
            out.add(new Stats.Gauge("saved_interfaces", engine.saved.size(), 0, "count"));
            out.add(new Stats.Gauge("topology_pending", engine.pending.size(), 0, "count"));
            var total = new HashMap<>(engine.hopsBefore);
            engine.hopsBy.forEach((host, count) -> total.merge(host, count, Integer::sum));
            total.entrySet().stream().sorted((a, b) -> Integer.compare(b.getValue(), a.getValue())).limit(BUSIEST)
                    .forEach(e -> out.add(new Stats.Gauge(
                            (e.getKey() < 0 ? "busiest.service_" + -e.getKey() : "busiest.computer_" + e.getKey()),
                            e.getValue(), 0, "hops")));
            return out;
        });
    }

    /**
     * The player a computer belongs to: who placed its network interface, or else whose card it uses; never the
     * owner of an access point. "" when nobody knows.
     */
    public String ownerOfHost(int hostId) {
        return engine.locked(() -> {
            var host = engine.hosts.get(hostId);
            var onCard = "";
            if (host != null) {
                for (var iface : host.interfaces.values()) {
                    if (iface.wireless) {
                        if (!iface.owner.isEmpty()) onCard = iface.owner;
                        continue;
                    }
                    var spec = engine.graph.get(iface.pos);
                    if (spec != null && !spec.attribute("owner").isEmpty()) return spec.attribute("owner");
                }
            }
            return onCard;
        });
    }

    boolean ownerUnknownOnRadio(int hostId) {
        return engine.locked(() -> {
            var host = engine.hosts.get(hostId);
            return host != null && ownerOfHost(hostId).isEmpty() && !host.interfaces.isEmpty()
                    && host.interfaces.values().stream().allMatch(iface -> iface.wireless);
        });
    }

    /**
     * Counters of a device: frames crossing a switch, access point, tower or backbone terminal; the sum of a
     * router's ports; the interface of a NIC, phone or registry.
     */
    public Traffic deviceCounters(NodePos pos) {
        return engine.locked(() -> {
            var spec = engine.graph.get(pos);
            if (spec == null) throw new NetException("not_found", "no device there");
            var sum = new long[5];
            var state = engine.routers.get(pos);
            if (state != null) {
                for (var c : state.counters) add(sum, c.rxPackets, c.txPackets, c.rxBytes, c.txBytes, c.drops);
            } else if (spec.kind().isLeaf()) {
                var iface = engine.wired.get(pos);
                if (iface != null) add(sum, iface.rxPackets, iface.txPackets, iface.rxBytes, iface.txBytes, iface.drops);
            } else {
                var c = engine.traffic.get(pos);
                if (c != null) add(sum, c.rxPackets, c.txPackets, c.rxBytes, c.txBytes, c.drops);
            }
            return new Traffic(sum[0], sum[1], sum[2], sum[3], sum[4]);
        });
    }

    static void add(long[] sum, long... values) {
        for (int i = 0; i < sum.length; i++) sum[i] += values[i];
    }

    /** An interface as screens and programs list it. */
    Router.Device listed(HostStack host, NetIf iface, int port) {
        var spec = iface.wireless ? null : engine.graph.get(iface.pos);
        return new Router.Device(iface.device, port, iface.address == null ? null : iface.address.address(), host.id,
                spec == null ? null : spec.kind(), iface.wireless, host.running() || host.id < 0, true,
                iface.rxPackets, iface.txPackets, iface.rxBytes, iface.txBytes);
    }

    public Segment segmentOf(NodePos pos) {
        return engine.locked(() -> {
            engine.derived.refresh();
            var segment = engine.graph.get(pos) == null ? null : engine.topology.segmentOf(PortRef.device(pos));
            var devices = new ArrayList<Router.Device>();
            var names = new HashMap<DeviceId, String>();
            if (segment == null) return new Segment(devices, names);
            for (var member : engine.members.getOrDefault(segment.id, List.of())) {
                if (!member.iface().anycast) devices.add(listed(member.host(), member.iface(), -1));
            }
            for (var port : segment.members) {
                if (port.face() < 0 || !engine.routers.containsKey(port.pos())) continue;
                for (var record : engine.book.records(engine.devices.get(port.pos()))) {
                    if (!record.name().isEmpty()) names.put(record.device(), record.name());
                }
            }
            return new Segment(devices, names);
        });
    }

    /** Whether a cabled network interface which {@code pos} reaches has no computer running beside it. */
    public boolean idleInterface(NodePos pos) {
        return engine.locked(() -> {
            engine.derived.refresh();
            if (engine.graph.get(pos) == null) return false;
            for (int face = -1; face < 6; face++) {
                var segment = engine.topology.segmentOf(face < 0 ? PortRef.device(pos) : new PortRef(pos, face));
                if (segment == null) continue;
                for (var port : segment.members) {
                    var spec = engine.graph.get(port.pos());
                    if (spec == null || spec.kind() != NodeKind.NIC) continue;
                    var iface = engine.wired.get(port.pos());
                    var host = iface == null ? null : engine.hosts.get(iface.hostId);
                    if (host == null || !host.running()) return true;
                }
            }
            return false;
        });
    }

    /** Where the routers are. */
    public List<NodePos> routerPositions() {
        return engine.locked(() -> List.copyOf(engine.routers.keySet()));
    }

    public boolean hasDevicePassword(NodePos pos) {
        return engine.locked(() -> engine.locks.containsKey(pos));
    }

    /** Wireless clients of an access point or tower. */
    public List<Client> clients(NodePos pos) {
        return engine.locked(() -> {
            engine.derived.refresh();
            return List.copyOf(engine.clientsAt.getOrDefault(pos, List.of()));
        });
    }

    /** What joins a device to others: one entry for each connected port. */
    public List<LinkView> links(DeviceId device) {
        return engine.locked(() -> {
            engine.derived.refresh();
            var pos = engine.positionOf(device);
            var out = new ArrayList<LinkView>();
            if (pos == null) return out;
            if (engine.routers.containsKey(pos)) {
                for (int face = 0; face < RouterState.PORTS; face++) linkView(out, new PortRef(pos, face));
            } else {
                linkView(out, PortRef.device(pos));
            }
            return out;
        });
    }

    private void linkView(List<LinkView> out, PortRef port) {
        var segment = engine.topology.segmentOf(port);
        if (segment == null || !engine.topology.linked(port)) return;
        // The nearest other device: the second stop on a way to another member of the network.
        PortRef neighbour = null;
        PortRef first = null;
        for (var member : segment.members) {
            if (member.pos().equals(port.pos())) continue;
            var path = engine.topology.path(port, member);
            if (path.size() >= 2 && (first == null || path.size() == 2)) {
                neighbour = member;
                first = path.get(1);
                if (path.size() == 2) break;
            }
        }
        long limit = engine.forwarding.bytesPerTick(port, false) * 20;
        dev.trunkline.core.capacity.Sample sent = null;
        dev.trunkline.core.capacity.Sample received = null;
        if (engine.limits.sharedCapacity && first != null) {
            var there = engine.capacity.route(port, first, false, false, null);
            var back = engine.capacity.route(first, port, false, false, null);
            if (!there.keys().isEmpty()) {
                limit = there.rates().getFirst();
                sent = sample(there.keys().getFirst());
            }
            if (!back.keys().isEmpty()) received = sample(back.keys().getFirst());
        }
        out.add(new LinkView(port.face(), Capacity.name(port), engine.topology.medium(port),
                neighbour == null ? "" : String.valueOf(engine.devices.get(neighbour.pos())), true, limit, sent, received));
    }

    private dev.trunkline.core.capacity.Sample sample(dev.trunkline.core.capacity.LinkKey key) {
        var sample = engine.capacity.links.sample(key);
        return sample.limit() == 0 && sample.bytesPerSecond() == 0 && sample.drops() == 0 ? null : sample;
    }

    /** Walks the path without sending anything. {@code port} 0 skips the program check. */
    public List<Check> diagnose(int fromHost, Ip4 destination, int port) {
        return engine.locked(() -> {
            engine.derived.refresh();
            var host = engine.host(fromHost);
            var out = new ArrayList<Check>();
            var ifaces = List.copyOf(host.interfaces.values());
            out.add(new Check("interface", !ifaces.isEmpty(), ifaces.size() + " interface(s)"));
            if (ifaces.isEmpty()) return out;
            boolean link = ifaces.stream().anyMatch(i -> i.up);
            out.add(new Check("link", link, link ? "up" : ifaces.getFirst().reason));
            if (!link) {
                if (ifaces.stream().anyMatch(i -> i.wireless && i.associated == null)) {
                    out.add(new Check("path", false,
                            DropReason.NO_COVERAGE.code + ": " + DropReason.NO_COVERAGE.message));
                }
                return out;
            }
            var address = ifaces.stream().filter(i -> i.usableAddress() != null).findFirst();
            out.add(new Check("address", address.isPresent(),
                    address.map(i -> i.address.toString()).orElse(String.valueOf(ifaces.getFirst().reason))));
            if (address.isEmpty()) return out;
            var walk = engine.pathWalk.walk(host, destination, port, null);
            if (walk.reason != null) {
                out.add(new Check("path", false, walk.path + walk.reason.code + ": " + walk.reason.message));
                return out;
            }
            if (walk.router) {
                out.add(new Check("path", true, walk.path + "router"));
                out.add(new Check("host", true, "destination is a router"));
                return out;
            }
            // The reason stands last, as for every failed path: screens read the code from it.
            out.add(engine.pathWalk.busy(walk)
                    ? new Check("path", false, walk.path + DropReason.QUEUE_FULL.code + ": a link on the way is full")
                    : new Check("path", true, walk.path + destination.toString()));
            var target = walk.end;
            boolean running = target.host().running();
            out.add(new Check("host", running, running ? "computer is running" : "destination computer is off or unloaded"));
            if (port > 0) {
                boolean listening = running && target.host().listening(port);
                out.add(new Check("program", listening,
                        listening ? "a program is using port " + port : "nothing is listening on port " + port));
            }
            return out;
        });
    }

    /**
     * Why a router would not carry a packet between two of its neighbours, or from one, or null: what
     * {@code forward} decides about suspensions, agreements and transit policy. {@code from} is null for a packet
     * from a card, {@code next} for one delivered on the router's own network.
     */
    DropReason carriage(RouterState state, DeviceId me, DeviceId from, DeviceId next, Ip4 source,
            Ip4 destination) {
        if (from != null && (engine.routing.suspended(me, from) || engine.routing.suspended(from, me))
                || next != null && (engine.routing.suspended(me, next) || engine.routing.suspended(next, me))) {
            return DropReason.SUSPENDED;
        }
        if (!state.rules.open() && (Forwarding.listed(state, source) || Forwarding.listed(state, destination))) {
            return null;
        }
        boolean carried = false;
        for (var agreement : new Transit.Agreement[] { engine.forwarding.agreement(me, from), engine.forwarding.agreement(me, next) }) {
            if (agreement == null) continue;
            if (agreement.state() == Transit.State.SUSPENDED) return DropReason.SUSPENDED;
            if (agreement.state() != Transit.State.ACTIVE) return DropReason.TRANSIT;
            carried = true;
        }
        // Only what passes from router to router is transit.
        if (carried || from == null || next == null) return null;
        var chosen = engine.transit.policy(me);
        if (chosen == Transit.Policy.AGREEMENTS) return DropReason.TRANSIT;
        return chosen == Transit.Policy.OPEN || state.rules.open() ? null : DropReason.RESTRICTED;
    }

    /** The checks behind a peripheral's {@code diagnose()}. */
    public List<Check> diagnoseDevice(NodePos pos) {
        return engine.locked(() -> {
            engine.derived.refresh();
            var out = new ArrayList<Check>();
            var spec = engine.graph.get(pos);
            if (spec == null) {
                out.add(new Check("device", false, "not part of the network"));
                return out;
            }
            out.add(new Check("device", true, spec.kind().name().toLowerCase(java.util.Locale.ROOT)));
            var state = engine.routers.get(pos);
            if (state != null) {
                for (var face : Face.values()) {
                    var port = new PortRef(pos, face.ordinal());
                    if (!engine.topology.linked(port)) continue;
                    var config = engine.config(port);
                    var name = "port " + face.name().toLowerCase(java.util.Locale.ROOT);
                    String detail = !config.enabled() ? "disabled"
                            : config.address() == null ? "no address"
                            : engine.conflictedPorts.contains(port) ? "duplicate address " + config.address()
                            : config.address() + (config.dhcp() ? ", DHCP on" : ", DHCP off");
                    out.add(new Check(name, engine.active(port), detail));
                }
                if (out.size() == 1) out.add(new Check("link", false, "no port is connected"));
                return out;
            }
            var port = PortRef.device(pos);
            boolean linked = engine.topology.linked(port);
            out.add(new Check("link", linked, linked ? "connected" : "nothing connected"));
            var iface = engine.wired.get(pos);
            if (spec.kind().isLeaf()) {
                out.add(new Check("computer", iface != null && engine.hosts.get(iface.hostId).running(),
                        iface == null ? "no computer attached" : "computer " + iface.hostId));
                if (iface != null) {
                    out.add(new Check("address", iface.usableAddress() != null,
                            iface.usableAddress() != null ? iface.address.toString() : String.valueOf(iface.reason)));
                }
            }
            return out;
        });
    }

    /** Whether the router this interface uses lets it reach only the free addresses. */
    /** What the router of this interface's gateway gives its device, or null where nothing is said of it. */
    Serving serving(NetIf iface) {
        if (!iface.up || iface.gateway == null) return null;
        var segment = engine.topology.segmentOf(iface.port());
        if (segment == null) return null;
        for (var port : segment.members) {
            if (port.face() < 0 || !engine.routers.containsKey(port.pos())) continue;
            var address = engine.config(port).address();
            if (address != null && address.address().equals(iface.gateway)) return serving(port.pos(), iface.device);
        }
        return null;
    }

    /** What a router gives one device; null for one it keeps nothing about and lets through. */
    Serving serving(NodePos router, DeviceId device) {
        if (device == null || !engine.routers.containsKey(router)) return null;
        var state = new RouterFacade(engine, router).status(device).word();
        var record = engine.book.record(engine.devices.get(router), device);
        long down = record == null || !record.service() ? 0 : record.down();
        long up = record == null || !record.service() ? 0 : record.up();
        return state.equals("open") && down == 0 && up == 0 ? null : new Serving(state, down, up);
    }

    boolean restricted(NetIf iface) {
        if (!iface.up || iface.gateway == null) return false;
        var segment = engine.topology.segmentOf(iface.port());
        if (segment == null) return false;
        for (var port : segment.members) {
            var state = port.face() < 0 ? null : engine.routers.get(port.pos());
            if (state == null) continue;
            var address = engine.config(port).address();
            if (address != null && address.address().equals(iface.gateway)) {
                var session = iface.wireless && engine.role(port.pos()) == RouterRole.ACCESS
                        ? engine.lines.byLineNow("m:" + iface.device) : null;
                if (session == null && engine.role(port.pos()) == RouterRole.ACCESS && engine.ownCard(port.pos(), port, iface.device)
                        && !engine.book.hasService(engine.devices.get(port.pos()), iface.device)) {
                    return false;
                }
                return engine.forwarding.restricted(port.pos(), iface.device, CustomerBook.Kind.DATA);
            }
        }
        return false;
    }
}
