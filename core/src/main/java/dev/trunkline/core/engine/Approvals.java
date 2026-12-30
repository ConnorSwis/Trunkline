package dev.trunkline.core.engine;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.host.NetIf;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.router.RouterState;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Device approval of routers and switches. A router with approval on takes nothing from a device it has not
 * approved and sends it nothing. A switch with approval on lets a frame cross it only if both ends are approved
 * there; the network is cut into zones at such switches whenever it is derived anew. A router's provider side
 * (home routers) is never held back. All state is guarded by the engine lock.
 */
final class Approvals {
    static final int MAX_APPROVED = 256;
    static final int MAX_WAITING = 32;
    private static final int MAX_DISMISSED = 512;
    private static final int CACHE = 4096;

    /** A router or switch with approval on. */
    static final class Gate {
        final LinkedHashSet<DeviceId> approved = new LinkedHashSet<>();
        final LinkedHashMap<DeviceId, NetEngine.Waiting> waiting = new LinkedHashMap<>();
        /** Refused while waiting, or pushed out of a full list: not listed again while they stay connected. */
        final LinkedHashSet<DeviceId> dismissed = new LinkedHashSet<>();
    }

    private record Device(NodePos pos, NodeKind kind) {
    }

    private record Question(PortRef from, PortRef to, DeviceId one, DeviceId other) {
    }

    private final NetEngine engine;
    final Map<NodePos, Gate> gates = new TreeMap<>();
    final List<Consumer<NetEngine.WaitingNotice>> observers = new ArrayList<>();

    /** Whether any switch has approval on; while false, nothing about switches is looked at. */
    boolean switches;
    /** For every port of a segment with such a switch, the zone it lies in, named by one of its ports. */
    private final Map<PortRef, PortRef> zones = new HashMap<>();
    /** Zone to the closed switches at its edge. */
    private final Map<PortRef, Set<PortRef>> edges = new HashMap<>();
    /** Closed switch to the zones and closed switches behind its ports. */
    private final Map<PortRef, Set<PortRef>> beyond = new HashMap<>();
    private final Map<Question, Boolean> answers = new HashMap<>();

    Approvals(NetEngine engine) {
        this.engine = engine;
    }

    boolean on(NodePos at) {
        return gates.containsKey(at);
    }

    void set(NodePos at, boolean on) {
        var spec = engine.graph.get(at);
        if (spec == null || spec.kind() != NodeKind.ROUTER && spec.kind() != NodeKind.SWITCH) {
            throw new NetException("invalid", "only routers and switches can hold devices back");
        }
        if (on == gates.containsKey(at)) return;
        if (on) {
            engine.derived.refresh();
            var gate = new Gate();
            for (var id : connected(at).keySet()) {
                if (gate.approved.size() < MAX_APPROVED) gate.approved.add(id);
            }
            gates.put(at, gate);
        } else {
            gates.remove(at);
        }
        engine.derived.invalidate(Derived.Reason.APPROVAL);
    }

    List<NetEngine.Waiting> waiting(NodePos at) {
        var gate = gates.get(at);
        return gate == null ? List.of() : List.copyOf(gate.waiting.values());
    }

    Set<DeviceId> approved(NodePos at) {
        var gate = gates.get(at);
        return gate == null ? Set.of() : java.util.Collections.unmodifiableSet(new LinkedHashSet<>(gate.approved));
    }

    private Gate gate(NodePos at) {
        var gate = gates.get(at);
        if (gate == null) throw new NetException("invalid", "approval is off there");
        return gate;
    }

    void approve(NodePos at, DeviceId id) {
        var gate = gate(at);
        if (gate.approved.size() >= MAX_APPROVED && !gate.approved.contains(id)) {
            throw new NetException("limit", "at most " + MAX_APPROVED + " approved devices");
        }
        gate.approved.add(id);
        gate.waiting.remove(id);
        gate.dismissed.remove(id);
        engine.derived.invalidate(Derived.Reason.APPROVAL);
    }

    /** A former Network Terminal's approval is its home router's. */
    void rename(Gate gate, DeviceId was, DeviceId now) {
        if (gate.approved.remove(was)) gate.approved.add(now);
        gate.waiting.remove(was);
        gate.dismissed.remove(was);
    }

    void refuse(NodePos at, DeviceId id) {
        var gate = gate(at);
        boolean was = gate.approved.remove(id);
        // A device which had access is listed as waiting again; one which was waiting is put aside.
        if (!was && gate.waiting.remove(id) != null) dismiss(gate, id);
        engine.derived.invalidate(Derived.Reason.APPROVAL);
        if (was) takeAddresses(at, id);
    }

    /** A device which loses its approval loses the address it got through here. */
    private void takeAddresses(NodePos at, DeviceId id) {
        engine.derived.refresh();
        var state = engine.routers.get(at);
        if (state != null) {
            for (var pool : state.leases) pool.remove(id);
            state.homeLeases.remove(id);
        }
        if (!connected(at).containsKey(id)) return;
        for (var member : List.copyOf(engine.byDevice.getOrDefault(id, List.of()))) {
            var iface = member.iface();
            if (!iface.staticMode && iface.address != null && heldBack(iface)) engine.dhcp.unbind(iface);
        }
    }

    private static void dismiss(Gate gate, DeviceId id) {
        gate.dismissed.add(id);
        if (gate.dismissed.size() > MAX_DISMISSED) gate.dismissed.removeFirst();
    }

    void forget(NodePos at) {
        if (gates.remove(at) != null) engine.derived.invalidate(Derived.Reason.APPROVAL);
    }

    // ---- what is connected ----

    private void add(Map<DeviceId, Device> out, NodePos at, NodePos pos) {
        var spec = engine.graph.get(pos);
        var id = engine.devices.get(pos);
        if (spec == null || id == null || pos.equals(at)) return;
        if (spec.kind().isLeaf() || spec.kind() == NodeKind.ROUTER) out.put(id, new Device(pos, spec.kind()));
    }

    /** The end devices and routers on the networks of a router or switch, as the network is derived now. */
    private Map<DeviceId, Device> connected(NodePos at) {
        var out = new LinkedHashMap<DeviceId, Device>();
        var ports = new ArrayList<PortRef>();
        var home = engine.homes.get(at);
        if (engine.routers.containsKey(at)) {
            for (int face = 0; face < RouterState.PORTS; face++) {
                if (home == null || face != home.wan) ports.add(new PortRef(at, face));
            }
        } else {
            ports.add(PortRef.device(at));
        }
        var seen = new HashSet<Integer>();
        for (var port : ports) {
            var segment = engine.topology.segmentOf(port);
            if (segment == null || !seen.add(segment.id)) continue;
            for (var member : segment.members) add(out, at, member.pos());
            for (var member : engine.members.getOrDefault(segment.id, List.of())) {
                var iface = member.iface();
                if (iface.wireless) out.put(iface.device, new Device(iface.pos, NodeKind.NIC));
            }
        }
        if (engine.routers.containsKey(at)) {
            for (var wire : engine.lines.wires()) {
                if (wire.accessPort().pos().equals(at)) add(out, at, wire.customerPort().pos());
                else if (home == null && wire.customerPort().pos().equals(at)) add(out, at, wire.accessPort().pos());
            }
        }
        return out;
    }

    // ---- derived state ----

    /** Called whenever the network was derived anew: cuts the zones and lists who waits. */
    void derive() {
        zones.clear();
        edges.clear();
        beyond.clear();
        answers.clear();
        switches = false;
        if (gates.isEmpty()) return;
        var closed = new HashSet<PortRef>();
        for (var pos : gates.keySet()) {
            if (!engine.routers.containsKey(pos) && engine.topology.segmentOf(PortRef.device(pos)) != null) {
                closed.add(PortRef.device(pos));
            }
        }
        switches = !closed.isEmpty();
        var done = new HashSet<Integer>();
        for (var port : closed) {
            var segment = engine.topology.segmentOf(port);
            if (done.add(segment.id)) cut(segment.members, closed);
        }
        for (var entry : gates.entrySet()) look(entry.getKey(), entry.getValue());
    }

    private void cut(List<PortRef> members, Set<PortRef> closed) {
        var topology = engine.topology;
        // Infrastructure first: everything joined without passing a closed switch is one zone.
        for (var start : members) {
            if (closed.contains(start) || leaf(start) || zones.containsKey(start)) continue;
            var queue = new ArrayDeque<PortRef>();
            zones.put(start, start);
            queue.add(start);
            while (!queue.isEmpty()) {
                for (var next : topology.neighbours(queue.poll())) {
                    if (!closed.contains(next) && zones.putIfAbsent(next, start) == null) queue.add(next);
                }
            }
        }
        // A leaf is in the zone of what it hangs on; one on a closed switch is a zone of its own.
        for (var port : members) {
            if (!leaf(port)) continue;
            var on = topology.attachment(port);
            if (on == null || closed.contains(on)) zones.put(port, port);
            else zones.put(port, zones.getOrDefault(on, on));
            if (on != null && closed.contains(on)) {
                edges.computeIfAbsent(port, k -> new LinkedHashSet<>()).add(on);
                beyond.computeIfAbsent(on, k -> new LinkedHashSet<>()).add(port);
            }
        }
        for (var port : members) {
            if (!closed.contains(port)) continue;
            for (var next : topology.neighbours(port)) {
                var zone = closed.contains(next) ? next : zones.get(next);
                if (zone == null) continue;
                beyond.computeIfAbsent(port, k -> new LinkedHashSet<>()).add(zone);
                if (!closed.contains(next)) edges.computeIfAbsent(zone, k -> new LinkedHashSet<>()).add(port);
            }
        }
    }

    private boolean leaf(PortRef port) {
        var spec = port.face() < 0 ? engine.graph.get(port.pos()) : null;
        return spec != null && spec.kind().isLeaf();
    }

    private void look(NodePos at, Gate gate) {
        var here = connected(at);
        gate.dismissed.retainAll(here.keySet());
        gate.waiting.keySet().removeIf(id -> !here.containsKey(id) || gate.approved.contains(id));
        for (var entry : here.entrySet()) {
            var id = entry.getKey();
            if (gate.approved.contains(id) || gate.dismissed.contains(id)) continue;
            var device = entry.getValue();
            var old = gate.waiting.get(id);
            if (old != null) {
                if (!old.pos().equals(device.pos())) {
                    gate.waiting.put(id, new NetEngine.Waiting(id, device.pos(), device.kind(), old.since()));
                }
                continue;
            }
            note(at, gate, id, device.pos(), device.kind());
        }
    }

    private void note(NodePos at, Gate gate, DeviceId id, NodePos pos, NodeKind kind) {
        if (gate.waiting.containsKey(id) || gate.dismissed.contains(id)) return;
        if (gate.waiting.size() >= MAX_WAITING) {
            var oldest = gate.waiting.keySet().iterator().next();
            gate.waiting.remove(oldest);
            dismiss(gate, oldest);
        }
        gate.waiting.put(id, new NetEngine.Waiting(id, pos, kind, engine.tickNow()));
        var device = engine.devices.get(at);
        if (device == null) return;
        var notice = new NetEngine.WaitingNotice(device, at, id);
        for (var observer : List.copyOf(observers)) observer.accept(notice);
    }

    // ---- what may pass ----

    /** Whether the router here holds this device back. {@code face} is the router's port it is on. */
    boolean refuses(NodePos router, int face, DeviceId id) {
        var gate = gates.get(router);
        if (gate == null || id == null || gate.approved.contains(id) || id.equals(engine.devices.get(router))) {
            return false;
        }
        var home = engine.homes.get(router);
        return home == null || face != home.wan;
    }

    /** As {@link #refuses}, for a packet which arrived: the device is then listed, if it was not yet. */
    boolean stops(PortRef in, NodePos previous, DeviceId sender) {
        var id = previous != null ? engine.devices.get(previous) : sender;
        if (!refuses(in.pos(), in.face(), id)) return false;
        if (previous != null) {
            note(in.pos(), gates.get(in.pos()), id, previous, NodeKind.ROUTER);
        } else {
            for (var member : engine.byDevice.getOrDefault(id, List.of())) {
                note(in.pos(), gates.get(in.pos()), id, member.iface().pos, NodeKind.NIC);
                break;
            }
        }
        return true;
    }

    /** Whether the closed switches let a frame between these two devices go from one port to the other. */
    boolean passes(PortRef from, PortRef to, DeviceId one, DeviceId other) {
        var a = zones.get(from);
        var b = zones.get(to);
        if (a == null || b == null || a.equals(b)) return true;
        if (answers.size() >= CACHE) answers.clear();
        return answers.computeIfAbsent(new Question(from, to, one, other), q -> {
            var seen = new HashSet<PortRef>();
            var queue = new ArrayDeque<PortRef>();
            seen.add(a);
            queue.add(a);
            while (!queue.isEmpty()) {
                var at = queue.poll();
                var gate = gates.get(at.pos());
                // A closed switch is a node of its own here; a zone is named by a port which is not one.
                boolean closed = at.face() < 0 && beyond.containsKey(at);
                if (closed && !(gate.approved.contains(one) && gate.approved.contains(other))) continue;
                for (var next : (closed ? beyond : edges).getOrDefault(at, Set.of())) {
                    if (next.equals(b)) return true;
                    if (seen.add(next)) queue.add(next);
                }
            }
            return false;
        });
    }

    /** Whether no DHCP server of the interface's network can be reached because it is not approved. */
    boolean heldBack(NetIf iface) {
        if (gates.isEmpty()) return false;
        var servers = engine.derived.dhcpServers(iface);
        for (var server : servers) {
            if (!refuses(server.pos(), server.face(), iface.device)
                    && (!switches || passes(iface.port(), server, iface.device, engine.devices.get(server.pos())))) {
                return false;
            }
        }
        return !servers.isEmpty();
    }

    // ---- persistence ----

    static Tree save(Gate gate) {
        var waiting = new ArrayList<Tree>();
        for (var w : gate.waiting.values()) {
            waiting.add(new Tree().put("device", w.id().toString()).put("pos", w.pos().toString())
                    .put("kind", w.kind().name()).put("since", w.since()));
        }
        return new Tree().put("approved", gate.approved.stream().map(DeviceId::toString).toList())
                .put("waiting", waiting)
                .put("dismissed", gate.dismissed.stream().map(DeviceId::toString).toList());
    }

    List<Tree> save() {
        var out = new ArrayList<Tree>();
        gates.forEach((pos, gate) -> out.add(save(gate).put("pos", pos.toString())));
        return out;
    }

    void load(NodePos at, Tree tree) {
        var gate = new Gate();
        for (var id : tree.getStrings("approved")) {
            if (gate.approved.size() < MAX_APPROVED) gate.approved.add(DeviceId.parse(id));
        }
        for (var w : tree.getTrees("waiting")) {
            var id = DeviceId.parse(w.getString("device"));
            if (gate.waiting.size() < MAX_WAITING) {
                gate.waiting.put(id, new NetEngine.Waiting(id, NodePos.parse(w.getString("pos")),
                        NodeKind.valueOf(w.getString("kind")), w.getLong("since")));
            }
        }
        for (var id : tree.getStrings("dismissed")) dismiss(gate, DeviceId.parse(id));
        gates.put(at, gate);
        engine.derived.invalidate(Derived.Reason.APPROVAL);
    }
}
