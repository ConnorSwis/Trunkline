package dev.trunkline.core.engine;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.graph.Topology;
import dev.trunkline.core.graph.Wires;
import dev.trunkline.core.tap.Tap;
import dev.trunkline.core.tap.TapListener;
import dev.trunkline.core.tap.TapPacket;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The running cable taps. A tap sees what passes its stretch of cable: the run of cable it touches, or a device it
 * stands directly against. Nothing is looked at while no tap runs. All state is guarded by the engine lock.
 */
final class Taps {
    /** More than this in one tick is not copied by a tap, only counted. */
    private static final int PER_TICK = 64;

    private final class Running implements Tap {
        final NodePos pos;
        final TapListener listener;
        /** The ports of devices on the tap's cable. */
        final Set<PortRef> run = new HashSet<>();
        /** The ports of devices the tap itself touches. */
        final Set<PortRef> touching = new HashSet<>();
        volatile boolean closed;
        long tick = Long.MIN_VALUE;
        int taken;
        long missed;

        Running(NodePos pos, TapListener listener) {
            this.pos = pos;
            this.listener = listener;
        }

        @Override
        public long missed() {
            return engine.locked(() -> missed);
        }

        @Override
        public void close() {
            engine.run(() -> {
                closed = true;
                running.remove(pos, this);
            });
        }
    }

    private final NetEngine engine;
    final Map<NodePos, Running> running = new LinkedHashMap<>();

    Taps(NetEngine engine) {
        this.engine = engine;
    }

    Tap open(NodePos pos, TapListener listener) {
        var spec = engine.graph.get(pos);
        if (spec == null || spec.kind() != NodeKind.TAP) throw new NetException("invalid", "not a cable tap");
        engine.derived.refresh();
        var tap = new Running(pos, listener);
        var old = running.put(pos, tap);
        if (old != null) old.closed = true;
        survey(tap);
        return tap;
    }

    void forget(NodePos pos) {
        var old = running.remove(pos);
        if (old != null) old.closed = true;
    }

    /** Called whenever the network was derived anew. */
    void derive() {
        for (var tap : running.values()) survey(tap);
    }

    private static PortRef port(NodeKind kind, NodePos pos, Face face) {
        return new PortRef(pos, kind == NodeKind.ROUTER ? face.ordinal() : -1);
    }

    /** Walks the cable the tap touches and notes the devices on it. */
    private void survey(Running tap) {
        tap.run.clear();
        tap.touching.clear();
        var self = engine.graph.get(tap.pos);
        if (self == null) return;
        var seen = new HashSet<Cables.Strand>();
        var queue = new ArrayDeque<Cables.Strand>();
        for (var link : Wires.machine(engine.graph::get, self)) {
            var other = link.other();
            if (other.kind() == NodeKind.CABLE) {
                var strand = new Cables.Strand(other.pos(), link.otherSide());
                if (seen.add(strand)) queue.add(strand);
            } else {
                tap.touching.add(port(other.kind(), other.pos(), link.face()));
            }
        }
        var owner = self.attribute("owner");
        while (!queue.isEmpty()) {
            var at = queue.poll();
            // A tap on somebody else's protected cable reads nothing, however it got there.
            var guarded = engine.cables.protectedFor(at);
            if (!guarded.isEmpty() && !guarded.equals(owner)) {
                tap.run.clear();
                tap.touching.clear();
                return;
            }
            for (var link : Wires.of(engine.graph::get, engine.graph.get(at.pos()), at.side())) {
                var other = link.other();
                if (other.kind() == NodeKind.CABLE) {
                    var strand = new Cables.Strand(other.pos(), link.otherSide());
                    if (seen.add(strand)) queue.add(strand);
                } else {
                    tap.run.add(port(other.kind(), other.pos(), link.face()));
                }
            }
        }
    }

    private boolean onCable(Running tap, PortRef a, PortRef b) {
        if (!tap.run.contains(a) || !tap.run.contains(b)) return false;
        var edge = engine.topology.edge(a, b);
        return edge != null && edge.join() == Topology.Join.CABLE;
    }

    private boolean passes(Running tap, PortRef from, PortRef to) {
        if (onCable(tap, from, to)) return true;
        var path = engine.topology.path(from, to);
        for (int i = 0; i < path.size(); i++) {
            if (tap.touching.contains(path.get(i))) return true;
            if (i > 0 && onCable(tap, path.get(i - 1), path.get(i))) return true;
        }
        return false;
    }

    /** Whether no switch or router with approval on hides this stretch from the tap. */
    private boolean shown(Running tap, DeviceId id, PortRef from, PortRef to) {
        var approvals = engine.approvals;
        if (approvals.gates.isEmpty()) return true;
        if (from.face() >= 0 && approvals.refuses(from.pos(), from.face(), id)
                || to.face() >= 0 && approvals.refuses(to.pos(), to.face(), id)) {
            return false;
        }
        var own = PortRef.device(tap.pos);
        // A tap on a network of a router which holds it back sees nothing there, not even what never reaches the
        // router.
        var segment = engine.topology.segmentOf(own);
        if (segment != null) {
            for (var port : segment.members) {
                if (port.face() >= 0 && approvals.refuses(port.pos(), port.face(), id)) return false;
            }
        }
        return !approvals.switches
                || approvals.passes(own, from, id, id) && approvals.passes(own, to, id, id);
    }

    /**
     * One packet was sent from one port to another. {@code copied} holds the taps which already have this frame, for
     * the copies of one broadcast, or null.
     */
    void see(List<PortRef[]> legs, Packet packet, Set<NodePos> copied) {
        if (legs == null) return;
        TapPacket made = null;
        for (var tap : running.values()) {
            if (copied != null && copied.contains(tap.pos)) continue;
            var id = engine.devices.get(tap.pos);
            boolean seen = false;
            for (var leg : legs) {
                if (passes(tap, leg[0], leg[1]) && shown(tap, id, leg[0], leg[1])) {
                    seen = true;
                    break;
                }
            }
            if (!seen) continue;
            if (copied != null) copied.add(tap.pos);
            if (tap.tick != engine.tickNow()) {
                tap.tick = engine.tickNow();
                tap.taken = 0;
            }
            if (++tap.taken > PER_TICK) {
                tap.missed++;
                continue;
            }
            if (made == null) made = copy(packet);
            // Each tap gets data of its own, so that one listener cannot change what another reads.
            var mine = new TapPacket(made.time(), made.proto(), made.src(), made.dst(), made.srcPort(),
                    made.dstPort(), made.size(), made.data().clone());
            var target = tap;
            engine.later(() -> {
                if (!target.closed) target.listener.packet(mine);
            });
        }
    }

    private TapPacket copy(Packet packet) {
        boolean ported = packet.proto == Proto.DATAGRAM || packet.proto == Proto.STREAM;
        return new TapPacket(engine.wallNow(), packet.proto.ruleName(), packet.src.toString(), packet.dst.toString(),
                ported ? packet.srcPort : 0, ported ? packet.dstPort : 0, packet.size(),
                Arrays.copyOf(packet.data, Math.min(packet.data.length, TapPacket.MAX_DATA)));
    }
}
