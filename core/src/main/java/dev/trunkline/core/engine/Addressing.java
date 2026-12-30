package dev.trunkline.core.engine;

import static dev.trunkline.core.engine.NetEngine.*;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.NetIf;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.router.RouterState;
import java.util.ArrayList;
import java.util.HashMap;

/**
 * Addresses of the router ports and the index of who answers to which address on each network. Engine lock held.
 */
final class Addressing {
    private final NetEngine engine;

    Addressing(NetEngine engine) {
        this.engine = engine;
    }

    void allocatePorts() {
        for (var entry : engine.routers.entrySet()) {
            var pos = entry.getKey();
            var state = entry.getValue();
            if (engine.homes.get(pos) != null) {
                // A home network is nobody else's business: nothing of it is claimed or announced.
                for (int i = 0; i < RouterState.PORTS; i++) engine.allocator.release(holder(pos, i));
                continue;
            }
            for (int i = 0; i < RouterState.PORTS; i++) {
                var config = state.ports[i];
                if (!config.enabled() || !config.auto() || config.address() != null
                        || !engine.topology.linked(new PortRef(pos, i))) {
                    continue;
                }
                var block = engine.allocator.allocate(engine.owner(pos), holder(pos, i));
                if (block == null) continue;
                var address = new Cidr(new Ip4(block.address().value() + 1), 24);
                state.ports[i] = new PortConfig(address, true, config.dhcp(), config.rangeStart(), config.rangeEnd(),
                        config.dns(), true);
            }
        }
    }

    void rebuildIndex() {
        engine.localCache.clear();
        engine.index.clear();
        engine.anycast.clear();
        engine.conflictedPorts.clear();
        engine.members.clear();
        engine.byDevice.clear();
        engine.clientsAt.clear();
        for (var segment : engine.topology.segments()) {
            var map = new HashMap<Ip4, Receiver>();
            engine.index.put(segment.id, map);
            // Router ports first: they keep a duplicated address.
            var ports = segment.members.stream().filter(p -> p.face() >= 0 && engine.devices.containsKey(p.pos()))
                    .sorted((a, b) -> engine.devices.get(a.pos()).compareTo(engine.devices.get(b.pos()))).toList();
            for (var port : ports) {
                if (!engine.active(port)) continue;
                var address = engine.config(port).address().address();
                var previous = map.putIfAbsent(address, Receiver.of(port));
                if (previous != null && !previous.router().pos().equals(port.pos())) engine.conflictedPorts.add(port);
            }
        }
        // Customers of terminals answer on the access router's network, through the terminal.
        for (var wire : engine.lines.wires()) {
            var segment = engine.topology.segmentOf(wire.accessPort());
            if (segment != null) {
                engine.index.get(segment.id).putIfAbsent(wire.session().address(), Receiver.of(wire.customerPort()));
            }
        }
        var claimants = new ArrayList<NetIf>();
        var owners = new HashMap<NetIf, HostStack>();
        for (var host : engine.hosts.values()) {
            for (var iface : host.interfaces.values()) {
                iface.conflict = false;
                var member = new Member(host, iface);
                engine.byDevice.computeIfAbsent(iface.device, k -> new ArrayList<>(1)).add(member);
                if (iface.wireless && iface.associated != null) {
                    engine.clientsAt.computeIfAbsent(iface.associated.pos(), k -> new ArrayList<>())
                            .add(new Client(host.id, iface.name, iface.device));
                }
                if (!iface.linked) continue;
                var segment = engine.topology.segmentOf(iface.port());
                engine.members.computeIfAbsent(segment.id, k -> new ArrayList<>()).add(member);
                if (iface.anycast) {
                    engine.anycast.putIfAbsent(segment.id, new Receiver(host, iface, null));
                } else if (iface.address != null) {
                    claimants.add(iface);
                    owners.put(iface, host);
                }
            }
        }
        claimants.sort((a, b) -> Long.compare(a.claim, b.claim));
        for (var iface : claimants) {
            var segment = engine.topology.segmentOf(iface.port());
            var map = engine.index.get(segment.id);
            // On a provider's network a stranger cannot take by hand what the provider gave somebody else.
            var provider = engine.providers.of(segment);
            if (iface.staticMode && provider != null && !iface.wireless && !engine.sameOwner(provider.pos(), iface.pos)
                    && engine.forwarding.heldByAnother(provider, iface.address.address(), iface.device)) {
                iface.conflict = true;
                continue;
            }
            if (map.putIfAbsent(iface.address.address(), new Receiver(owners.get(iface), iface, null)) != null) {
                iface.conflict = true;
            }
        }
    }
}
