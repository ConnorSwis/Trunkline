package dev.trunkline.core.engine;

import static dev.trunkline.core.engine.NetEngine.*;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.line.LineSession;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.firewall.Firewall;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.graph.Topology;
import dev.trunkline.core.host.HostRoute;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.NetIf;
import dev.trunkline.core.router.RouteEntry;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.core.router.Transit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The packet path: sending from a computer, the links between ports, receiving and forwarding in a router, and the
 * drops on the way. Engine lock held.
 */
final class Forwarding {
    private final NetEngine engine;

    Forwarding(NetEngine engine) {
        this.engine = engine;
    }

    /** Why nothing on this network answers to an address. */
    DropReason missing(Ip4 address) {
        // An interface which is attached somewhere else is not switched off: the path to it is what is missing.
        for (var host : engine.hosts.values()) {
            for (var iface : host.interfaces.values()) {
                if (!iface.anycast && address.equals(iface.address != null ? iface.address.address() : iface.dhcpOffer)) {
                    return DropReason.UNREACHABLE;
                }
            }
        }
        return engine.saved.holds(address) ? DropReason.HOST_DOWN : DropReason.UNREACHABLE;
    }

    /** Where a computer sends a unicast packet. {@code source} restricts the interface unless it is ANY. */
    Choice route(HostStack host, Ip4 destination, Ip4 source) {
        if (destination.equals(Ip4.LOOPBACK)
                || host.interfaces.values().stream().anyMatch(i -> destination.equals(i.usableAddress()))) {
            return new Choice(null, new Receiver(host, null, null), null);
        }
        if (host.interfaces.isEmpty()) return new Choice(null, null, DropReason.NO_INTERFACE);
        var candidates = new ArrayList<NetIf>();
        boolean anyLink = false;
        for (var iface : host.interfaces.values()) {
            anyLink |= iface.up;
            if (iface.usableAddress() != null && (source.equals(Ip4.ANY) || source.equals(iface.usableAddress()))) {
                candidates.add(iface);
            }
        }
        if (candidates.isEmpty()) return new Choice(null, null, anyLink ? DropReason.NO_ADDRESS : DropReason.LINK_DOWN);

        NetIf connected = null;
        for (var iface : candidates) {
            if (!iface.anycast && iface.address.contains(destination)
                    && (connected == null || iface.address.prefix() > connected.address.prefix())) {
                connected = iface;
            }
        }
        if (connected != null) return towards(connected, destination);
        for (var iface : candidates) {
            var segment = engine.topology.segmentOf(iface.port()).id;
            if (iface.anycast) {
                var direct = engine.index.get(segment).get(destination);
                if (direct != null) return new Choice(iface, direct, null);
                var gateway = bestRouter(engine.topology.segmentOf(iface.port()), destination);
                if (gateway != null) return new Choice(iface, Receiver.of(gateway), null);
            } else if (destination.equals(Ip4.REGISTRY) && engine.anycast.containsKey(segment)) {
                return new Choice(iface, engine.anycast.get(segment), null);
            }
        }
        HostRoute best = null;
        for (var entry : host.staticRoutes) {
            if (entry.prefix().contains(destination) && candidates.stream().anyMatch(i -> i.name.equals(entry.interfaceName()))
                    && (best == null || entry.prefix().prefix() > best.prefix().prefix()
                            || entry.prefix().prefix() == best.prefix().prefix() && entry.metric() < best.metric())) {
                best = entry;
            }
        }
        if (best != null) return towards(host.interfaces.get(best.interfaceName()), best.gateway());
        for (var iface : candidates) {
            if (iface.gateway != null) return towards(iface, iface.gateway);
        }
        return new Choice(null, null, DropReason.NO_ROUTE);
    }

    Choice towards(NetIf iface, Ip4 nextHop) {
        var target = engine.index.get(engine.topology.segmentOf(iface.port()).id).get(nextHop);
        return target == null ? new Choice(iface, null, missing(nextHop)) : new Choice(iface, target, null);
    }

    /** Who answers to an address on the network of a port, or null. */
    Receiver receiverOn(PortRef port, Ip4 address) {
        int segment = engine.topology.segmentOf(port).id;
        return address.equals(Ip4.REGISTRY) ? engine.anycast.get(segment) : engine.index.get(segment).get(address);
    }

    PortRef bestRouter(Topology.Segment segment, Ip4 destination) {
        for (var port : segment.members) {
            if (port.face() >= 0 && engine.active(port) && engine.routing.lookup(port.pos(), destination) != null) return port;
        }
        return null;
    }

    void count(DropReason reason) {
        engine.drops.merge(reason, 1L, Long::sum);
    }

    void refill(HostStack host) {
        if (host.tokensAt == engine.now) return;
        long elapsed = engine.now - host.tokensAt;
        // Built-in services answer many computers, so they get a larger budget.
        int scale = host.id < 0 ? 8 : 1;
        host.sendTokens = Math.min(engine.limits.hostPacketBurst * scale,
                host.sendTokens + elapsed * (double) engine.limits.hostPacketsPerTick * scale);
        host.broadcastTokens = Math.min(engine.limits.broadcastBurst,
                host.broadcastTokens + elapsed * engine.limits.broadcastPerSecond / 20.0);
        host.tokensAt = engine.now;
    }

    DropReason send(HostStack host, Packet packet) {
        engine.derived.refresh();
        if (!host.running()) return DropReason.HOST_DOWN;
        refill(host);
        if (host.sendTokens < 1) {
            count(DropReason.RATE_LIMITED);
            return DropReason.RATE_LIMITED;
        }
        host.sendTokens--;
        packet.origin = host.id;
        if (packet.dst.equals(Ip4.BROADCAST)) return broadcast(host, packet);
        var choice = route(host, packet.dst, packet.src);
        if (choice.drop() != null) {
            count(choice.drop());
            if (choice.iface() != null) choice.iface().drops++;
            return choice.drop();
        }
        if (choice.iface() == null) { // to ourselves
            if (packet.src.equals(Ip4.ANY)) packet.src = packet.dst;
            enqueue(packet, null, choice.target(), engine.now * TICK_US + Topology.WIRE_US);
            return null;
        }
        if (packet.src.equals(Ip4.ANY)) packet.src = choice.iface().usableAddress();
        var drop = transmit(choice.iface(), choice.iface().port(), choice.target(), packet, engine.now * TICK_US);
        if (drop != null) {
            count(drop);
            choice.iface().drops++;
        }
        return drop;
    }

    /** What the copies of one broadcast have already been charged for: each link carries the frame once. */
    static final class Flood {
        boolean sent;
        long departure;
        long extraUs;
        final Map<dev.trunkline.core.capacity.LinkKey, Long> leaves = new HashMap<>();
        final Set<String> backbones = new HashSet<>();
        final Set<NodePos> tapped = new HashSet<>();
    }

    DropReason broadcast(HostStack host, Packet packet) {
        if (packet.proto == Proto.STREAM) return DropReason.MALFORMED;
        if (host.interfaces.isEmpty()) return DropReason.NO_INTERFACE;
        var links = host.interfaces.values().stream().filter(i -> i.up).toList();
        if (links.isEmpty()) return DropReason.LINK_DOWN;
        if (host.broadcastTokens < 1) {
            count(DropReason.RATE_LIMITED);
            return DropReason.RATE_LIMITED;
        }
        host.broadcastTokens--;
        for (var iface : links) {
            var from = iface.port();
            var copy = packet.copy();
            copy.src = iface.usableAddress() != null ? iface.usableAddress() : Ip4.ANY;
            var segment = engine.topology.segmentOf(from);
            var targets = new ArrayList<Receiver>();
            for (var member : engine.members.getOrDefault(segment.id, List.of())) {
                if (member.host() != host && member.iface().up) targets.add(new Receiver(member.host(), member.iface(), null));
            }
            var reached = new LinkedHashSet<NodePos>();
            var flood = new Flood();
            for (var target : targets) {
                reached.addAll(passThrough(from, target.port()));
                transmit(iface, from, target, copy, engine.now * TICK_US, 0, flood);
            }
            for (var passed : reached) {
                var counters = engine.traffic.computeIfAbsent(passed, k -> new RouterState.Counters());
                counters.rxPackets++;
                counters.rxBytes += copy.size();
                counters.txPackets++;
                counters.txBytes += copy.size();
            }
        }
        return null;
    }

    long bytesPerTick(PortRef port, boolean wireless) {
        if (wireless) return engine.limits.radioBytesPerTick;
        return engine.topology.medium(port) == Medium.COPPER ? engine.limits.copperBytesPerTick : engine.limits.fiberBytesPerTick;
    }

    /** Sends over one hop: bandwidth, bounded queue, latency and injected faults. */
    DropReason transmit(Object egress, PortRef from, Receiver to, Packet packet, long startUs) {
        return transmit(egress, from, to, packet, startUs, 0);
    }

    /** {@code heldUs} delays the arrival without keeping the port busy: a rate limit holds up one device only. */
    DropReason transmit(Object egress, PortRef from, Receiver to, Packet packet, long startUs, long heldUs) {
        return transmit(egress, from, to, packet, startUs, heldUs, null);
    }

    /** {@code flood} is set for the copies of one broadcast, or null. */
    DropReason transmit(Object egress, PortRef from, Receiver to, Packet packet, long startUs, long heldUs,
            Flood flood) {
        var toPort = to.port();
        if (engine.approvals.switches && !crosses(egress, from, to)) {
            return dropped(from, toPort, packet, DropReason.NOT_APPROVED);
        }
        if (!admits(packet.origin)) return dropped(from, toPort, packet, DropReason.QUEUE_FULL);
        boolean wirelessFrom = egress instanceof NetIf i && i.wireless;
        boolean wirelessTo = to.iface() != null && to.iface().wireless;
        long wall = wirelessFrom || wirelessTo ? engine.wallClock.getAsLong() : 0;
        if (wirelessFrom && !carrierAllows((NetIf) egress, from.pos(), wall)
                || wirelessTo && !carrierAllows(to.iface(), toPort.pos(), wall)) {
            return dropped(from, toPort, packet, DropReason.CARRIER);
        }
        boolean first = flood == null || !flood.sent;
        var portQueue = first ? engine.portQueues.computeIfAbsent(egress, k -> new PortQueue()) : null;
        if (first) {
            while (!portQueue.departures.isEmpty() && portQueue.departures.peek() <= startUs) {
                portQueue.departures.poll();
            }
        }
        if (first && portQueue.departures.size() >= engine.limits.portQueuePackets
                || !backboneTakes(from, toPort, packet.size(), flood)) {
            if (!(egress instanceof NetIf)) engine.linkStats.drop(engine.derived.portKey(from), DropReason.QUEUE_FULL);
            return dropped(from, toPort, packet, DropReason.QUEUE_FULL);
        }
        long departure;
        if (first) {
            long rate = bytesPerTick(from, wirelessFrom);
            long burstUs = engine.limits.portBurstBytes * TICK_US / rate;
            portQueue.busyUntilUs = Math.max(startUs - burstUs, portQueue.busyUntilUs)
                    + packet.size() * TICK_US / rate;
            departure = Math.max(startUs, portQueue.busyUntilUs);
            if (departure > startUs) portQueue.departures.add(departure);
        } else {
            departure = flood.departure;
        }
        long portDeparture = departure;
        long extraUs = 0;
        if (engine.limits.sharedCapacity) {
            var forwarding = egress instanceof PortRef && packet.proto != Proto.DHCP ? from.pos() : null;
            var shared = engine.capacity.route(from, toPort, wirelessFrom, wirelessTo, forwarding);
            var wire = engine.lines.crossing(from, toPort);
            var flow = wire != null ? wire.session().line() : "h:" + packet.origin;
            var keys = shared.keys();
            var rates = shared.limits();
            if (flood != null) {
                // Only the links which no earlier copy crossed.
                var fresh = new ArrayList<dev.trunkline.core.capacity.LinkKey>();
                var freshRates = new long[rates.length];
                for (int i = 0; i < keys.size(); i++) {
                    var had = flood.leaves.get(keys.get(i));
                    if (had != null) {
                        departure = Math.max(departure, had);
                        continue;
                    }
                    freshRates[fresh.size()] = rates[i];
                    fresh.add(keys.get(i));
                }
                keys = fresh;
                rates = java.util.Arrays.copyOf(freshRates, fresh.size());
            }
            long leaves = engine.capacity.links.reserve(keys, rates, flow, packet.size(), startUs);
            if (leaves < 0) {
                if (!(egress instanceof NetIf)) engine.linkStats.drop(engine.derived.portKey(from), DropReason.QUEUE_FULL);
                return dropped(from, toPort, packet, DropReason.QUEUE_FULL);
            }
            if (flood != null) {
                for (var key : keys) flood.leaves.put(key, leaves);
            }
            departure = Math.max(departure, leaves);
            extraUs = (long) shared.backbones() * engine.limits.backboneExtraUs;
        }
        if (egress instanceof NetIf iface) {
            packet.sender = iface.device;
            if (first) {
                iface.txPackets++;
                iface.txBytes += packet.size();
            }
        } else {
            var counters = engine.routers.get(from.pos()).counters[from.face()];
            counters.txPackets++;
            counters.txBytes += packet.size();
            engine.linkStats.traffic(engine.derived.portKey(from), 0, packet.size());
        }
        if (flood != null && first) {
            flood.sent = true;
            flood.departure = portDeparture;
        }
        var fromPos = egress instanceof NetIf i && i.wireless ? i.pos : from.pos();
        var toPos = wirelessTo ? to.iface().pos : toPort.pos();
        if (engine.faults.separated(fromPos, toPos)) return dropped(from, toPort, packet, DropReason.PARTITIONED);
        if (engine.faults.lose()) return dropped(from, toPort, packet, DropReason.LOSS);
        if (!engine.taps.running.isEmpty()) engine.taps.see(engine.legs(from, toPort), packet, flood == null ? null : flood.tapped);
        long latency = extraUs + (wirelessFrom ? Topology.RADIO_US : 0) + (wirelessTo ? Topology.RADIO_US : 0);
        var legs = engine.legs(from, toPort);
        if (legs == null) latency += Topology.WIRE_US;
        else for (var leg : legs) latency += engine.topology.latencyUs(leg[0], leg[1]);
        // A program's broadcast is one frame on the wire: broadcast() counts it once. DHCP is counted here.
        if (packet.proto == Proto.DHCP || !packet.dst.equals(Ip4.BROADCAST)) {
            for (var passed : passThrough(from, toPort)) {
                var counters = engine.traffic.computeIfAbsent(passed, k -> new RouterState.Counters());
                counters.rxPackets++;
                counters.rxBytes += packet.size();
                counters.txPackets++;
                counters.txBytes += packet.size();
            }
        }
        if (wirelessFrom && first) radio((NetIf) egress, from.pos(), packet.size(), true, wall);
        if (wirelessTo) radio(to.iface(), toPort.pos(), packet.size(), false, wall);
        for (int copies = engine.faults.copies(); copies > 0; copies--) {
            enqueue(packet.copy(), from, to, departure + latency + engine.faults.extraDelayUs() + heldUs);
        }
        return null;
    }

    /** Whether the switches with approval on let a frame from this sender reach that receiver. */
    private boolean crosses(Object egress, PortRef from, Receiver to) {
        var one = egress instanceof NetIf i ? i.device : engine.devices.get(from.pos());
        var toPort = to.port();
        var other = to.iface() != null ? to.iface().device : engine.devices.get(toPort.pos());
        var legs = engine.legs(from, toPort);
        if (legs != null) {
            for (var leg : legs) {
                if (!engine.approvals.passes(leg[0], leg[1], one, other)) return false;
            }
        }
        return true;
    }

    /** A base which admits by carrier stops serving a card the moment its carrier does not. */
    boolean carrierAllows(NetIf card, NodePos base, long wall) {
        if (engine.baseAccess.mode(base) != BaseAccess.Mode.CARRIERS
                || engine.baseAccess.admits(card.hostId, card.name, base, wall)) {
            return true;
        }
        engine.linkStats.drop(Derived.baseKey(base), DropReason.CARRIER);
        engine.derived.invalidate(Derived.Reason.WIRELESS); // it looks for another base
        return false;
    }

    void radio(NetIf card, NodePos base, int bytes, boolean up, long wall) {
        engine.baseAccess.charged(card.hostId, card.name, base, bytes, up, wall);
        engine.linkStats.traffic(Derived.baseKey(base), up ? bytes : 0, up ? 0 : bytes);
    }

    /** Traffic between dimensions is budgeted; asked only while the backbone is limited. */
    boolean backboneTakes(PortRef from, PortRef to, int bytes, Flood flood) {
        NodeSpec previous = null;
        boolean limited = engine.backbone.mode() == BackboneBudget.Mode.LIMITED;
        for (var port : engine.path(from, to)) {
            var spec = port.face() < 0 ? engine.graph.get(port.pos()) : null;
            if (spec == null || spec.kind() != NodeKind.BACKBONE) {
                previous = null;
                continue;
            }
            if (previous != null && !previous.pos().dim().equals(spec.pos().dim())
                    && (flood == null || flood.backbones.add(previous.pos() + ">" + spec.pos()))) {
                var owner = previous.attribute("owner");
                if (limited && !engine.backbone.take(owner.isEmpty() ? previous.pos().toString() : owner,
                        BackboneBudget.dimPair(previous.pos().dim(), spec.pos().dim()), bytes, engine.now)) {
                    engine.linkStats.drop(engine.derived.backboneKey(previous.pos()), DropReason.QUEUE_FULL);
                    return false;
                }
                engine.linkStats.traffic(engine.derived.backboneKey(previous.pos()), bytes, 0);
                engine.linkStats.traffic(engine.derived.backboneKey(spec.pos()), 0, bytes);
            }
            previous = spec;
        }
        return true;
    }

    /** The switches, access points, towers and backbone terminals a frame crosses, in order. */
    List<NodePos> passThrough(PortRef from, PortRef to) {
        var out = new ArrayList<NodePos>();
        for (var port : engine.path(from, to)) {
            var spec = port.face() < 0 ? engine.graph.get(port.pos()) : null;
            if (spec != null && !spec.kind().isLeaf()) out.add(port.pos());
        }
        return out;
    }

    /** Counts a drop at the first device that the frame entered. */
    DropReason dropped(PortRef from, PortRef to, Packet packet, DropReason reason) {
        var passed = passThrough(from, to);
        if (!passed.isEmpty()) {
            var counters = engine.traffic.computeIfAbsent(passed.getFirst(), k -> new RouterState.Counters());
            counters.rxPackets++;
            counters.rxBytes += packet.size();
            counters.drops++;
        }
        return reason;
    }

    /** No sender may hold more than its share, and a full network still takes a little from quiet senders. */
    boolean admits(int origin) {
        int held = engine.inFlightBy.getOrDefault(origin, 0);
        // Built-in services answer many computers, so they get a larger share.
        if (held >= (long) engine.limits.maxInFlightPerHost * (origin < 0 ? 8 : 1)) return false;
        if (engine.inFlight < engine.limits.maxInFlight) return true;
        return held < RESERVED_PER_HOST && engine.inFlight < engine.limits.maxInFlight + engine.limits.maxInFlight / 4;
    }

    void enqueue(Packet packet, PortRef from, Receiver to, long readyUs) {
        engine.queue.add(new Hop(packet, from, to, readyUs, engine.order++));
        engine.inFlight++;
        engine.inFlightBy.merge(packet.origin, 1, Integer::sum);
    }

    /** Handles due hops, one for each sender in turn, until the budget of the tick is used up. */
    void deliverDue(long nowUs, long started) {
        int done = 0;
        for (int budget = engine.limits.hopsPerTick; budget > 0;) {
            while (!engine.queue.isEmpty() && engine.queue.peek().readyUs() <= nowUs) {
                var hop = engine.queue.poll();
                engine.ready.computeIfAbsent(hop.packet().origin, k -> new ArrayDeque<>()).add(hop);
            }
            if (engine.ready.isEmpty()) return;
            for (var origin : new ArrayList<>(engine.ready.keySet())) {
                if (budget-- <= 0 || ++done % HOPS_PER_CLOCK == 0 && overTime(started)) return;
                engine.hopsBy.merge(origin, 1, Integer::sum);
                var waiting = engine.ready.remove(origin);
                var hop = waiting.poll();
                if (!waiting.isEmpty()) engine.ready.put(origin, waiting); // to the back of the line
                engine.inFlight--;
                engine.inFlightBy.computeIfPresent(origin, (k, held) -> held == 1 ? null : held - 1);
                try {
                    arrive(hop);
                } catch (RuntimeException e) {
                    log("Delivering a packet failed", e);
                }
                engine.derived.refresh();
            }
        }
    }

    boolean overTime(long started) {
        return engine.nanos.getAsLong() - started >= engine.limits.netMillisPerTick * 1_000_000L;
    }

    void arrive(Hop hop) {
        engine.hops++;
        var packet = hop.packet();
        var to = hop.to();
        if (hop.from() != null) {
            var port = to.port();
            if (port == null || engine.legs(hop.from(), port) == null
                    || to.iface() != null && to.host().interfaces.get(to.iface().name) != to.iface()) {
                count(DropReason.LINK_DOWN);
                return;
            }
        }
        if (to.router() != null) {
            // Straight from a card on the network, not passed on by another router.
            boolean direct = hop.from() != null && hop.from().face() < 0;
            var previous = hop.from() != null && hop.from().face() >= 0 ? hop.from().pos() : null;
            routerReceive(to.router(), packet, hop.readyUs(), direct, previous);
            return;
        }
        if (to.iface() != null) {
            to.iface().rxPackets++;
            to.iface().rxBytes += packet.size();
        }
        if (!to.host().running() || engine.hosts.get(to.host().id) != to.host()) {
            count(DropReason.HOST_DOWN);
            if (to.iface() != null) {
                to.iface().drops++;
                localError(to, packet, DropReason.HOST_DOWN);
            }
            return;
        }
        if (packet.proto == Proto.DHCP) {
            if (to.iface() != null) engine.dhcp.dhcpClient(to.host(), to.iface(), packet.dhcp);
            return;
        }
        if (to.iface() != null && !packet.dst.equals(Ip4.BROADCAST) && !packet.dst.equals(to.iface().usableAddress())) {
            count(DropReason.UNREACHABLE);
            return;
        }
        var result = to.host().deliver(packet);
        if (result == null) {
            engine.delivered++;
        } else {
            count(result);
            if (to.iface() != null) to.iface().drops++;
        }
    }

    boolean isError(Packet packet) {
        return packet.proto == Proto.ICMP && packet.icmp == Packet.Icmp.ERROR;
    }

    Packet errorFor(Packet packet, Ip4 from, DropReason reason) {
        if (isError(packet) || packet.proto == Proto.DHCP || packet.src.equals(Ip4.ANY)
                || packet.dst.equals(Ip4.BROADCAST) || engine.icmpBudget <= 0) {
            return null;
        }
        engine.icmpBudget--;
        var error = new Packet(Proto.ICMP, from, packet.src, engine.limits.ttl);
        error.icmp = Packet.Icmp.ERROR;
        error.reason = reason;
        error.errorProto = packet.proto;
        error.errorDst = packet.dst;
        error.srcPort = packet.srcPort;
        error.dstPort = packet.dstPort;
        error.probe = packet.probe;
        error.origin = packet.origin;
        return error;
    }

    /** A powered-off computer on the same wire: tell the sender why. */
    void localError(Receiver at, Packet packet, DropReason reason) {
        var error = errorFor(packet, packet.dst, reason);
        if (error == null) return;
        var port = at.port();
        var target = engine.index.get(engine.topology.segmentOf(port).id).get(error.dst);
        if (target == null) {
            var router = bestRouter(engine.topology.segmentOf(port), error.dst);
            if (router == null) return;
            target = Receiver.of(router);
        }
        transmit(at.iface(), port, target, error, engine.now * TICK_US);
    }

    void routerReceive(PortRef in, Packet packet, long atUs, boolean direct, NodePos previous) {
        var state = engine.routers.get(in.pos());
        if (state == null || !engine.config(in).enabled()) {
            count(DropReason.LINK_DOWN);
            return;
        }
        var counters = state.counters[in.face()];
        counters.rxPackets++;
        counters.rxBytes += packet.size();
        engine.linkStats.traffic(engine.derived.portKey(in), packet.size(), 0);
        if (!engine.approvals.gates.isEmpty() && engine.approvals.stops(in, previous, packet.sender)) {
            engine.routerRefused(in, DropReason.NOT_APPROVED);
            return;
        }
        if (packet.proto == Proto.DHCP) {
            engine.dhcp.dhcpServer(in, state, packet.dhcp);
            return;
        }
        if (packet.dst.equals(Ip4.BROADCAST)) return; // broadcasts never cross a router
        // The card which sent it, whatever address it has by now or which router it came through; and the address,
        // for a card answering with the address of a blocked one.
        if (!state.barred.isEmpty() && (packet.sender != null && state.barred.contains(packet.sender)
                || blockedSender(state, in, packet.src))) {
            routerDrop(in, packet, DropReason.FIREWALL);
            return;
        }
        if (previous != null && state.barred.contains(engine.devices.get(previous))) {
            routerDrop(in, packet, DropReason.FIREWALL);
            return;
        }
        if (!ownSource(in, packet, previous)) {
            engine.routerRefused(in, DropReason.SOURCE);
            return;
        }
        // What an error about this packet must name: it as it arrived, before any translation.
        var arrived = packet;
        var home = engine.homes.get(in.pos());
        if (home != null) {
            packet = engine.homeNat.receive(in, home, state, packet);
            if (packet == null) return;
        }
        for (int face = 0; face < RouterState.PORTS; face++) {
            var config = engine.config(new PortRef(in.pos(), face));
            if (config.address() != null && config.enabled() && config.address().address().equals(packet.dst)) {
                if (packet.proto == Proto.ICMP && packet.icmp == Packet.Icmp.ECHO_REQUEST) {
                    engine.delivered++;
                    var reply = new Packet(Proto.ICMP, packet.dst, packet.src, engine.limits.ttl);
                    reply.icmp = Packet.Icmp.ECHO_REPLY;
                    reply.probe = packet.probe;
                    reply.origin = packet.origin;
                    routerSend(in.pos(), reply);
                } else {
                    routerDrop(in, arrived, DropReason.PORT_CLOSED);
                }
                return;
            }
        }
        long me = engine.devices.get(in.pos()).value();
        // Routing decides the same way every time, so a second visit means it would go round for ever. Dropped
        // here, before anybody is charged for it.
        if (packet.passed(me)) {
            routerDrop(in, arrived, DropReason.ROUTE_LOOP);
            return;
        }
        packet.pass(me);
        if (--packet.ttl <= 0) {
            routerDrop(in, arrived, DropReason.TTL_EXPIRED);
            return;
        }
        if (!state.firewall.isEmpty() && !passesFirewall(state, packet)) {
            routerDrop(in, arrived, DropReason.FIREWALL);
            return;
        }
        var drop = forward(in.pos(), packet, atUs + ROUTER_US, in, direct, previous);
        if (drop != null) routerDrop(in, arrived, drop);
        else engine.forwarded++;
    }

    /**
     * The rules decide what may be started; the answers to what they let through pass as well, so that a list
     * which ends in "deny" does not cut off the replies of the connections it allows.
     */
    boolean passesFirewall(RouterState state, Packet packet) {
        boolean icmp = packet.proto == Proto.ICMP;
        if (Firewall.allows(state.firewall, packet.proto.ruleName(), packet.src, packet.dst, packet.dstPort)) {
            if (!icmp || packet.icmp == Packet.Icmp.ECHO_REQUEST) {
                state.flows.put(new RouterState.Flow(packet.proto, packet.src, packet.srcPort, packet.dst,
                        packet.dstPort), engine.now + FLOW_TICKS);
                if (state.flows.size() > MAX_FLOWS) state.flows.remove(state.flows.keySet().iterator().next());
            }
            return true;
        }
        RouterState.Flow asked;
        if (icmp && packet.icmp == Packet.Icmp.ERROR) {
            asked = new RouterState.Flow(packet.errorProto, packet.dst, packet.srcPort, packet.errorDst, packet.dstPort);
        } else if (!icmp || packet.icmp == Packet.Icmp.ECHO_REPLY) {
            asked = new RouterState.Flow(packet.proto, packet.dst, packet.dstPort, packet.src, packet.srcPort);
        } else {
            return false;
        }
        var expires = state.flows.get(asked);
        if (expires == null || engine.now >= expires) return false;
        state.flows.put(asked, engine.now + FLOW_TICKS);
        return true;
    }

    /**
     * At an access router a customer sends with the address it was given and no other: a line with the line's, a
     * computer of somebody else with one of the port's network which nobody else holds.
     */
    private boolean ownSource(PortRef in, Packet packet, NodePos previous) {
        if (engine.role(in.pos()) != RouterRole.ACCESS || packet.src.equals(Ip4.REGISTRY)) return true;
        if (previous != null) {
            for (var wire : engine.lines.wires()) {
                if (wire.accessPort().equals(in) && wire.customerPort().pos().equals(previous)) {
                    return wire.session().address().equals(packet.src);
                }
            }
            return engine.allied(in.pos(), previous);
        }
        if (packet.sender == null || engine.ownCard(in.pos(), in, packet.sender)) return true;
        var address = engine.config(in).address();
        return address != null && address.contains(packet.src) && !heldByAnother(in, packet.src, packet.sender);
    }

    /** Whether the port's router has given the address to another device: a lease, a reservation or a line. */
    boolean heldByAnother(PortRef port, Ip4 address, DeviceId client) {
        var state = engine.routers.get(port.pos());
        for (var lease : state.leases[port.face()].leases()) {
            if (lease.address().equals(address) && !lease.client().equals(client)) return true;
        }
        var keptFor = engine.book.reservedFor(engine.devices.get(port.pos()), address);
        return keptFor != null && !keptFor.equals(client);
    }

    boolean reservedForAnother(DeviceId router, Ip4 address, DeviceId client) {
        var keptFor = engine.book.reservedFor(router, address);
        return keptFor != null && !keptFor.equals(client);
    }

    boolean blockedSender(RouterState state, PortRef in, Ip4 source) {
        var segment = engine.topology.segmentOf(in);
        if (segment == null) return false;
        var sender = engine.index.get(segment.id).get(source);
        return sender != null && blocked(state.barred, sender);
    }

    private boolean blocked(java.util.Set<DeviceId> blocked, Receiver end) {
        return end.iface() != null ? blocked.contains(end.iface().device) : blocked.contains(engine.devices.get(end.router().pos()));
    }

    void routerDrop(PortRef in, Packet packet, DropReason reason) {
        count(reason);
        engine.routers.get(in.pos()).counters[in.face()].drops++;
        engine.linkStats.drop(engine.derived.portKey(in), reason);
        var address = engine.config(in).address();
        // Loss and partitions are silent, as on a real network.
        if (address == null || reason == DropReason.LOSS || reason == DropReason.PARTITIONED) return;
        var error = errorFor(packet, address.address(), reason);
        if (error != null) routerSend(in.pos(), error);
    }

    void routerSend(NodePos router, Packet packet) {
        var drop = forward(router, packet, engine.now * TICK_US, null, false, null);
        if (drop != null) count(drop);
    }

    /**
     * Sends a packet on. {@code in} is the port it arrived on, or null for what the router itself sends, which no
     * service applies to; {@code previous} is the router which handed it over, or null.
     */
    DropReason forward(NodePos router, Packet packet, long startUs, PortRef in, boolean direct,
            NodePos previous) {
        var route = engine.routing.lookup(router, packet.dst);
        if (route == null) return DropReason.NO_ROUTE;
        var out = new PortRef(router, route.face());
        Receiver target;
        if (route.next() == null) {
            int segment = engine.topology.segmentOf(out).id;
            target = packet.dst.equals(Ip4.REGISTRY) ? engine.anycast.get(segment) : engine.index.get(segment).get(packet.dst);
            if (target == null) return missing(packet.dst);
        } else {
            target = Receiver.of(route.next());
        }
        var state = engine.routers.get(router);
        var blocked = state.barred;
        // The router's own error still reaches a blocked sender, who would otherwise only see everything time out.
        if (!blocked.isEmpty() && (in != null || packet.icmp != Packet.Icmp.ERROR)
                && blockedReceiver(blocked, router, route, packet.dst)) {
            return DropReason.FIREWALL;
        }
        if (!engine.approvals.gates.isEmpty() && engine.approvals.refuses(router, route.face(),
                target.iface() != null ? target.iface().device : engine.devices.get(target.router().pos()))) {
            return DropReason.NOT_APPROVED;
        }
        if (in == null) return transmit(out, out, target, packet, startUs);

        var card = direct && !packet.src.equals(Ip4.REGISTRY) ? packet.sender : null;
        var home = engine.homes.get(router);
        if (home != null && home.uplink != null && route.face() == home.wan) {
            packet = engine.homeNat.outbound(state, home, packet);
            if (packet == null) return DropReason.NAT_FULL;
        }

        var me = engine.devices.get(router);
        var from = previous == null ? null : engine.devices.get(previous);
        var next = route.next() == null ? null : engine.devices.get(route.next().pos());
        if (from != null && (engine.routing.suspended(me, from) || engine.routing.suspended(from, me))
                || next != null && (engine.routing.suspended(me, next) || engine.routing.suspended(next, me))) {
            return DropReason.SUSPENDED;
        }
        var up = card;
        var down = target.iface() != null && !target.iface().anycast ? target.iface().device : null;
        long wall = engine.wallClock.getAsLong();
        int size = packet.size();

        LineSession upLine = null;
        LineSession downLine = null;
        if (engine.role(router) == RouterRole.ACCESS) {
            upLine = engine.lines.from(me, in, previous, up);
            downLine = engine.lines.to(me, out, target);
        }
        // Whose record holds: the customer of a line, else the card itself, else a house, by its home router.
        boolean upHouse = upLine == null && up == null && previous != null && engine.role(previous) == RouterRole.HOME;
        boolean downHouse = downLine == null && down == null && route.next() != null
                && engine.role(route.next().pos()) == RouterRole.HOME;
        var who = upLine != null ? upLine.customer() : upHouse ? from : up;
        var whom = downLine != null ? downLine.customer() : downHouse ? next : down;
        boolean open = state.rules.open();
        // One look into the book for each end.
        var upRecord = engine.book.find(me, who);
        var downRecord = engine.book.find(me, whom);
        boolean upService = upRecord != null && upRecord.service();
        boolean downService = downRecord != null && downRecord.service();
        boolean free = (!open || upService || downService) && freeTraffic(state, router, in, packet);
        // A call the exchange announced. A customer line is known by who is on it, a plugged card by itself; on a
        // line only signalling passes this way.
        boolean onLine = upLine != null || downLine != null;
        var kind = onLine || upService || downService ? LineService.of(packet) : CustomerBook.Kind.DATA;
        boolean introduced = (!open || onLine || upService || downService)
                && (!onLine || kind != CustomerBook.Kind.DATA)
                && introduced(state, router, in, packet, upLine != null ? upLine.customer() : up,
                        downLine != null ? downLine.customer() : down);
        if (upLine != null) {
            up = null;
            from = null;
        }
        if (downLine != null) {
            down = null;
            next = null;
        }

        // Between a border router and its peers: what was installed as transit permission.
        String fromPeer = null;
        String toPeer = null;
        if (engine.role(router) == RouterRole.BORDER) {
            if (previous != null && engine.separated(router, previous)) fromPeer = engine.peerName(in, previous);
            if (route.next() != null && engine.separated(router, route.next().pos())) {
                toPeer = engine.peerName(out, route.next().pos());
            }
            if (fromPeer != null || toPeer != null) {
                var refused = engine.borders.admit(me, fromPeer, toPeer, packet.src, packet.dst, size, wall);
                if (refused != null) return refused;
            }
        }

        // The restriction of an access router is for its customers. The provider's own computers and routers, on
        // ports without a terminal, need no service; a record which was made for one holds all the same.
        boolean own = false;
        boolean upOwn = false;
        boolean downOwn = false;
        if (engine.role(router) == RouterRole.ACCESS) {
            if (upLine == null && up != null && engine.ownCard(router, in, up)) {
                up = null;
                own = upOwn = true;
            }
            if (downLine == null && down != null && engine.ownCard(router, out, down)) {
                down = null;
                own = downOwn = true;
            }
            var before = upLine == null ? previous : null;
            var after = downLine == null && route.next() != null ? route.next().pos() : null;
            if (upLine == null && downLine == null && (before != null || after != null)
                    && (before == null || engine.ownRouter(router, in, before))
                    && (after == null || engine.ownRouter(router, out, after))) {
                own = true;
                upOwn |= upHouse;
                downOwn |= downHouse;
            }
        }
        // Which records are asked: a house without service passes as other routers' traffic does.
        boolean askUp = who != null && (upService || upLine != null || !upHouse && !upOwn);
        boolean askDown = whom != null && (downService || downLine != null || !downHouse && !downOwn);

        // Transit is two-sided: what a router sold to the one it got the packet from, and to the one it gives it to.
        var facade = new RouterFacade(engine, router);
        var bought = free ? null : agreement(me, from);
        var given = free ? null : agreement(me, next);
        if (bought != null && !engine.transit.admit(facade, from, packet.dst, size, true, wall)) return refused(me, bought);
        if (given != null && !engine.transit.admit(facade, next, packet.dst, size, false, wall)) return refused(me, given);
        boolean carried = bought != null || given != null || upLine != null || downLine != null || own
                || upHouse && upService || downHouse && downService;
        // Passing through from router to router with no agreement: the policy decides.
        if (!free && !carried && up == null && down == null && (from != null || next != null)) {
            var chosen = engine.transit.policy(me);
            if (chosen == Transit.Policy.AGREEMENTS) return DropReason.TRANSIT;
            carried = chosen == Transit.Policy.OPEN;
        }

        boolean gratis = free || introduced;
        // Nobody here to hold service: it comes from and goes to other routers, such as a customer's own.
        if (!gratis && !carried && !open && up == null && down == null) return DropReason.RESTRICTED;
        long delay = 0;
        if (askUp) {
            long verdict = engine.book.admit(upRecord, false, kind, gratis, open, size, wall, engine.now);
            if (verdict < 0) return refusedBy(verdict);
            delay = verdict;
        }
        if (askDown) {
            long verdict = engine.book.admit(downRecord, true, kind, gratis, open, size, wall, engine.now);
            if (verdict < 0) return refusedBy(verdict);
            delay = Math.max(delay, verdict);
        }
        var drop = transmit(out, out, target, packet, startUs, delay);
        if (drop != null) return drop;
        used(me, who, upRecord, false, kind, gratis, size);
        used(me, whom, downRecord, true, kind, gratis, size);
        if (fromPeer != null || toPeer != null) engine.borders.charge(me, fromPeer, toPeer, size);
        // Transit counts the traffic and raises its own alerts.
        if (bought != null) engine.transit.charged(facade, from, packet.dst, size, true, wall);
        if (given != null) engine.transit.charged(facade, next, packet.dst, size, false, wall);
        return null;
    }

    private static DropReason refusedBy(long verdict) {
        return verdict == CustomerBook.RATE_LIMITED ? DropReason.RATE_LIMITED : DropReason.RESTRICTED;
    }

    /** Counts a packet which was carried against a record, and tells when its data ran out with it. */
    void used(DeviceId router, DeviceId device, CustomerBook.Entry record, boolean down,
            CustomerBook.Kind kind, boolean free, int size) {
        if (engine.book.charge(router, device, record, down, kind, free, size, engine.wallClock.getAsLong())) {
            engine.tellDevice(router, device, "used_up");
        }
    }

    /** Whether a router lets the device reach only the free addresses with this kind of traffic. */
    boolean restricted(NodePos router, DeviceId device, CustomerBook.Kind kind) {
        return engine.book.admit(engine.devices.get(router), device, false, kind, false, engine.routers.get(router).rules.open(), 0,
                engine.wallClock.getAsLong(), engine.now) == CustomerBook.RESTRICTED;
    }

    /** One of the free addresses of the rules, or the registry. */
    static boolean listed(RouterState state, Ip4 address) {
        if (address.equals(Ip4.REGISTRY)) return true;
        var free = state.rules.free();
        for (int i = 0; i < free.size(); i++) {
            if (free.get(i).contains(address)) return true;
        }
        return false;
    }

    /**
     * Whether a datagram belongs to a call which the card's exchange announced (see {@link Introductions}), and
     * what a datagram to or from a free address teaches about that.
     */
    boolean introduced(RouterState state, NodePos router, PortRef in, Packet packet, DeviceId up,
            DeviceId down) {
        if (packet.proto != Proto.DATAGRAM) return false;
        // The sign-in host is free too, so an exchange may be there.
        if (up != null) {
            if (engine.lines.free(router, state, packet.dst)) engine.introductions.wrote(router, up, packet.dst, packet.dstPort, engine.now);
            if (engine.introductions.open(router, up, packet.srcPort, packet.dst, packet.dstPort,
                    packet.data.length, engine.now)) {
                return true;
            }
        }
        if (down == null) return false;
        if (engine.lines.free(router, state, packet.src)) {
            var back = engine.routing.lookup(router, packet.src);
            if (back != null && back.face() == in.face()) engine.introductions.heard(router, down, packet, engine.now);
        }
        return engine.introductions.open(router, down, packet.dstPort, packet.src, packet.srcPort, packet.data.length, engine.now);
    }

    /** The agreement {@code seller} and {@code buyer} are both party to, or null. */
    Transit.Agreement agreement(DeviceId seller, DeviceId buyer) {
        if (buyer == null) return null;
        for (var sold : engine.transit.sold(seller)) {
            if (sold.accepted() && sold.buyer().equals(buyer)) return sold;
        }
        return null;
    }

    DropReason refused(DeviceId seller, Transit.Agreement agreement) {
        var reason = agreement.state() == Transit.State.SUSPENDED ? DropReason.SUSPENDED : DropReason.TRANSIT;
        engine.linkStats.drop(Derived.transitKey(seller, agreement.buyer()), reason);
        return reason;
    }

    /** Whether either end is one of the free addresses, really on the side of the router it claims to be. */
    boolean freeTraffic(RouterState state, NodePos router, PortRef in, Packet packet) {
        if (engine.lines.free(router, state, packet.dst)) return true;
        if (isError(packet) && engine.lines.free(router, state, packet.errorDst)) return true;
        if (!engine.lines.free(router, state, packet.src)) return false;
        // A computer which gives itself a free address on another network gains nothing by it.
        var back = engine.routing.lookup(router, packet.src);
        return back != null && back.face() == in.face();
    }

    /** Whether the route ends at a blocked card, on this router's own network or behind further routers. */
    boolean blockedReceiver(java.util.Set<DeviceId> blocked, NodePos router, RouteEntry route,
            Ip4 destination) {
        for (int hop = 0; route != null && hop < engine.limits.ttl; hop++) {
            if (route.next() == null) {
                var end = engine.index.get(engine.topology.segmentOf(new PortRef(router, route.face())).id).get(destination);
                return end != null && blocked(blocked, end);
            }
            router = route.next().pos();
            if (!engine.routers.containsKey(router)) return false;
            route = engine.routing.lookup(router, destination);
        }
        return false;
    }
}
