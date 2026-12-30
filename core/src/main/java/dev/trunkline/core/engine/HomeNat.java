package dev.trunkline.core.engine;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.nat.NatTable;
import dev.trunkline.core.phone.Introduce;
import dev.trunkline.core.router.RouterState;
import java.util.LinkedHashMap;

/** The translation a home router does to what passes it. Every change is made on a copy. Engine lock held. */
final class HomeNat {
    /** How long signalling of a phone keeps its way open: the longest registration. */
    private static final long SIGNAL_TICKS = 72_000;
    private static final int SIGNAL_PORT = 5060;
    private static final int DNS_PORT = 53;
    private static final int MAX_QUERIES = 1024;
    private static final long QUERY_TICKS = 200;

    private record Query(long router, Ip4 inside, int port) {
    }

    private final NetEngine engine;
    /** Questions a router passed on for a host which asked the router itself, to the tick they are forgotten. */
    private final LinkedHashMap<Query, Long> queries = new LinkedHashMap<>();

    HomeNat(NetEngine engine) {
        this.engine = engine;
    }

    /** What a home router goes on with for a packet which arrived, or null when it is dropped here. */
    Packet receive(PortRef in, Homes.Home home, RouterState state, Packet packet) {
        var up = home.uplink;
        var wan = up == null ? null : up.address().address();
        if (in.face() == home.wan) {
            if (wan != null && packet.dst.equals(wan)) {
                // The router answers a ping to its own address itself.
                if (packet.proto == Proto.ICMP && packet.icmp == Packet.Icmp.ECHO_REQUEST) return packet;
                var translated = inbound(in, home, state, packet);
                if (translated != null) return translated;
            }
            engine.routerRefused(in, DropReason.NAT_REFUSED);
            return null;
        }
        if (wan != null && packet.dst.equals(wan)) return hairpin(in, home, state, packet);
        if (up != null && packet.proto == Proto.DATAGRAM && packet.dstPort == DNS_PORT && state.homeLan.address() != null
                && packet.dst.equals(state.homeLan.address().address())) {
            var copy = packet.copy();
            copy.dst = up.dns().getFirst();
            var key = query(in, copy.src, copy.srcPort);
            queries.remove(key);
            queries.put(key, engine.tickNow() + QUERY_TICKS);
            if (queries.size() > MAX_QUERIES) queries.remove(queries.keySet().iterator().next());
            return copy;
        }
        return packet;
    }

    private Query query(PortRef in, Ip4 inside, int port) {
        return new Query(engine.devices.get(in.pos()).value(), inside, port);
    }

    /**
     * From the home network to the outside: the router's own outside address and a port of it. Null when there is
     * no room for another translation.
     */
    Packet outbound(RouterState state, Homes.Home home, Packet packet) {
        var wan = home.uplink.address().address();
        var copy = packet.copy();
        copy.sender = null;
        copy.src = wan;
        if (packet.proto == Proto.ICMP && packet.icmp == Packet.Icmp.ERROR) {
            // About something which came in: it named an inside address, which the outside does not know.
            var mapping = state.nat.of(packet.errorProto, packet.errorDst,
                    packet.errorProto == Proto.ICMP ? (int) packet.probe : packet.dstPort);
            if (mapping == null) return null;
            copy.errorDst = wan;
            if (packet.errorProto == Proto.ICMP) copy.probe = mapping.outsidePort();
            else copy.dstPort = mapping.outsidePort();
            return copy;
        }
        if (packet.proto == Proto.ICMP && packet.icmp == Packet.Icmp.ECHO_REPLY) return copy;
        boolean echo = packet.proto == Proto.ICMP;
        var mapping = state.nat.outbound(packet.proto, packet.src, echo ? (int) packet.probe : packet.srcPort,
                packet.dst, echo ? 0 : packet.dstPort, engine.tickNow());
        if (mapping == null) return null;
        if (packet.proto == Proto.DATAGRAM && (packet.srcPort == SIGNAL_PORT || packet.dstPort == SIGNAL_PORT)) {
            state.nat.permit(Proto.DATAGRAM, packet.src, packet.srcPort, packet.dst,
                    engine.tickNow() + SIGNAL_TICKS);
        }
        if (echo) copy.probe = mapping.outsidePort();
        else copy.srcPort = mapping.outsidePort();
        if (packet.proto == Proto.STREAM) {
            ending(state, packet.src, packet.srcPort, packet.dst, packet.dstPort, packet.flags, true);
        }
        return copy;
    }

    private void ending(RouterState state, Ip4 inside, int insidePort, Ip4 peer, int peerPort, int flags,
            boolean outward) {
        state.nat.stream(inside, insidePort, peer, peerPort, (flags & Packet.SYN) != 0, (flags & Packet.FIN) != 0,
                (flags & Packet.RST) != 0, outward, engine.tickNow());
    }

    /** From outside to the router's outside address: to the inside host the port belongs to, or null. */
    private Packet inbound(PortRef in, Homes.Home home, RouterState state, Packet packet) {
        long now = engine.tickNow();
        var copy = packet.copy();
        if (packet.proto == Proto.ICMP) {
            NatTable.Mapping mapping;
            if (packet.icmp == Packet.Icmp.ERROR) {
                boolean echo = packet.errorProto == Proto.ICMP;
                mapping = state.nat.inbound(packet.errorProto, echo ? (int) packet.probe : packet.srcPort,
                        packet.errorDst, echo ? 0 : packet.dstPort, now);
                if (mapping == null) return null;
                if (echo) copy.probe = mapping.insidePort();
                else copy.srcPort = mapping.insidePort();
            } else {
                mapping = state.nat.inbound(Proto.ICMP, (int) packet.probe, packet.src, 0, now);
                if (mapping == null) return null;
                copy.probe = mapping.insidePort();
            }
            copy.dst = mapping.inside();
            return copy;
        }
        var mapping = state.nat.inbound(packet.proto, packet.dstPort, packet.src, packet.srcPort, now);
        if (mapping == null) return null;
        copy.dst = mapping.inside();
        copy.dstPort = mapping.insidePort();
        if (packet.proto == Proto.STREAM) {
            ending(state, copy.dst, copy.dstPort, packet.src, packet.srcPort, packet.flags, false);
        }
        if (packet.proto != Proto.DATAGRAM) return copy;
        var asked = query(in, copy.dst, copy.dstPort);
        if (packet.srcPort == DNS_PORT && home.uplink.dns().contains(packet.src)
                && queries.getOrDefault(asked, 0L) >= now && state.homeLan.address() != null) {
            queries.remove(asked);
            copy.src = state.homeLan.address().address();
        }
        // An exchange which names a caller lets that caller in, for as long as a call may last.
        var introduced = Introduce.parse(packet.data);
        if (introduced != null) {
            state.nat.permit(Proto.DATAGRAM, copy.dst, copy.dstPort, introduced.caller(),
                    now + Introductions.LIFETIME_TICKS);
        }
        return copy;
    }

    /** From the home network to the router's own outside address: out and in again in one go. */
    private Packet hairpin(PortRef in, Homes.Home home, RouterState state, Packet packet) {
        if (packet.proto == Proto.ICMP) return packet;
        var wan = home.uplink.address().address();
        var out = outbound(state, home, packet);
        if (out == null) {
            engine.routerRefused(in, DropReason.NAT_FULL);
            return null;
        }
        // Both ends are inside, so the one asked lets the one asking in.
        var target = state.nat.byOutside(packet.proto, packet.dstPort);
        if (target != null) {
            state.nat.permit(packet.proto, target.inside(), target.insidePort(), wan, engine.tickNow() + SIGNAL_TICKS);
        }
        var translated = inbound(in, home, state, out);
        if (translated == null) engine.routerRefused(in, DropReason.PORT_CLOSED);
        return translated;
    }
}
