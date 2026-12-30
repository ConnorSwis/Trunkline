package dev.trunkline.mod.net;

import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.host.InterfaceInfo;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Which computer each network interface block belongs to. A block serves one computer at a time: the one that
 * has had it attached longest; others wait. Thread safe.
 */
public final class NicBindings {
    public record Bound(int computerId, String interfaceName) {
    }

    private static final class Nic {
        final Map<IComputerAccess, Integer> claims = new LinkedHashMap<>();
        Bound bound;
    }

    private final NetworkService service;
    private final Map<NodePos, Nic> nics = new HashMap<>();

    NicBindings(NetworkService service) {
        this.service = service;
    }

    public synchronized void attach(NodePos pos, IComputerAccess computer) {
        var nic = nics.computeIfAbsent(pos, p -> new Nic());
        nic.claims.put(computer, computer.getID());
        update(pos, nic);
    }

    public synchronized void detach(NodePos pos, IComputerAccess computer) {
        var nic = nics.get(pos);
        if (nic == null || nic.claims.remove(computer) == null) return;
        update(pos, nic);
        if (nic.claims.isEmpty()) nics.remove(pos);
    }

    /** The block is gone. */
    synchronized void removed(NodePos pos) {
        var nic = nics.remove(pos);
        if (nic != null && nic.bound != null) {
            service.engine().detachNic(nic.bound.computerId(), nic.bound.interfaceName());
        }
    }

    /** The computer using the block, or null. */
    public synchronized Bound bound(NodePos pos) {
        var nic = nics.get(pos);
        return nic == null ? null : nic.bound;
    }

    /** Whether a computer is attached to the block and not being served. */
    synchronized boolean waiting(NodePos pos) {
        var nic = nics.get(pos);
        return nic != null && nic.bound == null && !nic.claims.isEmpty();
    }

    synchronized void retry() {
        nics.forEach((pos, nic) -> {
            if (nic.bound == null) update(pos, nic);
        });
    }

    private void update(NodePos pos, Nic nic) {
        var engine = service.engine();
        if (nic.bound != null) {
            if (nic.claims.containsValue(nic.bound.computerId())) return;
            engine.detachNic(nic.bound.computerId(), nic.bound.interfaceName());
            nic.bound = null;
        }
        if (nic.claims.isEmpty() || !rackHasRoom(pos)) return;
        int computer = nic.claims.values().iterator().next();
        try {
            nic.bound = engine.locked(() -> {
                var used = engine.host(computer).interfaces().stream().map(InterfaceInfo::name)
                        .collect(Collectors.toSet());
                int index = 0;
                while (used.contains("eth" + index)) index++;
                engine.attachNic(computer, "eth" + index, pos);
                return new Bound(computer, "eth" + index);
            });
        } catch (NetException e) {
            // Not in the graph yet, or the computer has too many interfaces: tried again later.
        }
    }

    /** Server racks limit how many interfaces their chunk can serve. */
    public synchronized boolean rackHasRoom(NodePos pos) {
        int limit = service.racks().interfaceLimit(pos);
        if (limit < 0) return true;
        long used = nics.entrySet().stream().filter(e -> e.getValue().bound != null && !e.getKey().equals(pos)
                && sameChunk(e.getKey(), pos)).count();
        return used < limit;
    }

    private static boolean sameChunk(NodePos a, NodePos b) {
        return a.dim().equals(b.dim()) && a.x() >> 4 == b.x() >> 4 && a.z() >> 4 == b.z() >> 4;
    }
}
