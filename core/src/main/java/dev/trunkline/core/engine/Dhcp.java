package dev.trunkline.core.engine;

import static dev.trunkline.core.engine.NetEngine.*;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.dhcp.DhcpMessage;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.NetIf;
import dev.trunkline.core.router.RouterState;
import java.util.List;
import java.util.function.Predicate;

/**
 * The DHCP server of the router ports and the client of the interfaces. Engine lock held.
 */
final class Dhcp {
    private final NetEngine engine;

    Dhcp(NetEngine engine) {
        this.engine = engine;
    }

    Packet dhcpPacket(DhcpMessage message) {
        var packet = new Packet(Proto.DHCP, Ip4.ANY, Ip4.BROADCAST, 1);
        packet.dhcp = message;
        return packet;
    }

    /** True if another device on the segment holds the address. */
    boolean inUse(PortRef port, Ip4 address, DeviceId client) {
        var holder = engine.index.get(engine.topology.segmentOf(port).id).get(address);
        if (holder != null && (holder.iface() == null || !holder.iface().device.equals(client))) return true;
        return setByHand(port, address, client);
    }

    /** True if another computer on the segment was given the address by hand. */
    boolean setByHand(PortRef port, Ip4 address, DeviceId client) {
        // What a stranger took by hand does not stand in a provider's way: the stranger is told of the conflict.
        boolean provided = engine.role(port.pos()) == RouterRole.ACCESS;
        for (var member : engine.members.getOrDefault(engine.topology.segmentOf(port).id, List.of())) {
            var iface = member.iface();
            if (provided && !iface.wireless && !engine.sameOwner(port.pos(), iface.pos)) continue;
            if (iface.staticMode && !iface.device.equals(client) && iface.address != null
                    && iface.address.address().equals(address)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The address this port can give the client by reservation, or null. A reservation which somebody else holds
     * by hand or as a router does not count: the client then gets an ordinary address rather than none.
     */
    Ip4 usableReservation(PortRef port, DeviceId client) {
        var state = engine.routers.get(port.pos());
        var config = engine.config(port);
        var wanted = engine.book.addresses(engine.devices.get(port.pos())).get(client);
        if (wanted == null || !config.address().contains(wanted) || wanted.equals(config.address().address())) {
            return null;
        }
        var holder = engine.index.get(engine.topology.segmentOf(port).id).get(wanted);
        if (holder != null && holder.iface() == null) return null;
        return setByHand(port, wanted, client) ? null : wanted;
    }

    /** True if another DHCP server on the segment has a reservation for the client, so this one stays out. */
    boolean reservedElsewhere(PortRef port, DeviceId client) {
        return engine.topology.segmentOf(port).members.stream()
                .anyMatch(p -> p.face() >= 0 && !p.equals(port) && engine.active(p)
                        && engine.config(p).dhcp() && usableReservation(p, client) != null);
    }

    void dhcpServer(PortRef port, RouterState state, DhcpMessage message) {
        var config = engine.config(port);
        if (!config.dhcp() || !engine.active(port)) return;
        var me = config.address().address();
        var pool = engine.pool(port);
        var client = message.client();
        DhcpMessage reply = null;
        var dns = !config.dns().isEmpty() ? config.dns()
                : engine.homes.get(port.pos()) != null && !engine.anycast.containsKey(engine.topology.segmentOf(port).id) ? List.of(me)
                : List.of(Ip4.REGISTRY);
        var reserved = usableReservation(port, client);
        boolean defer = reserved == null && reservedElsewhere(port, client);
        var first = reserved != null ? reserved : config.firstLease();
        var last = reserved != null ? reserved : config.lastLease();
        Predicate<Ip4> taken = a -> inUse(port, a, client)
                || engine.forwarding.reservedForAnother(engine.devices.get(port.pos()), a, client);
        switch (message.type()) {
            case DISCOVER -> {
                var offer = defer ? null
                        : pool.offer(client, first, last, engine.now, engine.limits.dhcpOfferTicks, engine.limits.maxLeases, taken);
                if (offer != null) {
                    reply = new DhcpMessage(DhcpMessage.Type.OFFER, message.xid(), client, offer,
                            config.address().prefix(), me, dns, me, engine.limits.dhcpLeaseTicks, state.rules.portal());
                }
            }
            case REQUEST -> {
                if (!me.equals(message.server())) {
                    var held = pool.get(client);
                    if (held != null && !held.bound()) pool.remove(client); // they chose another server
                    return;
                }
                if (defer) pool.remove(client);
                var before = pool.get(client);
                boolean renewal = before != null && before.bound();
                boolean ok = !defer && pool.acknowledge(client, message.address(), first, last, engine.now,
                        engine.limits.dhcpLeaseTicks, engine.limits.maxLeases, taken);
                if (ok && !renewal) engine.tellDevice(engine.devices.get(port.pos()), client, "client_joined");
                reply = new DhcpMessage(ok ? DhcpMessage.Type.ACK : DhcpMessage.Type.NAK, message.xid(), client,
                        message.address(), config.address().prefix(), me, dns, me, engine.limits.dhcpLeaseTicks,
                        state.rules.portal());
            }
            case RELEASE -> {
                if (!me.equals(message.server())) break;
                var held = pool.get(client);
                pool.remove(client);
                if (held != null && held.bound()) engine.tellDevice(engine.devices.get(port.pos()), client, "client_left");
            }
            default -> {
            }
        }
        if (reply == null) return;
        for (var member : engine.byDevice.getOrDefault(client, List.of())) {
            var iface = member.iface();
            if (iface.linked && engine.topology.segmentOf(iface.port()) == engine.topology.segmentOf(port)) {
                var answer = dhcpPacket(reply);
                answer.origin = member.host().id;
                engine.forwarding.transmit(port, port, new Receiver(member.host(), iface, null), answer, engine.now * TICK_US);
                return;
            }
        }
    }

    void dhcpSend(NetIf iface, DhcpMessage.Type type, Ip4 address, Ip4 server) {
        // DHCP counts against the computer's packet budget like anything else it sends.
        var host = engine.hosts.get(iface.hostId);
        if (host == null) return;
        engine.forwarding.refill(host);
        if (host.sendTokens < 1) {
            engine.forwarding.count(DropReason.RATE_LIMITED);
            return;
        }
        host.sendTokens--;
        var message = DhcpMessage.request(type, iface.xid, iface.device, address, server);
        for (var port : engine.derived.dhcpServers(iface)) {
            var packet = dhcpPacket(message);
            packet.origin = host.id;
            engine.forwarding.transmit(iface, iface.port(), Receiver.of(port), packet, engine.now * TICK_US);
        }
    }

    void dhcpClient(HostStack host, NetIf iface, DhcpMessage message) {
        if (iface.staticMode || message.xid() != iface.xid || !message.client().equals(iface.device)) return;
        switch (message.type()) {
            case OFFER -> {
                if (iface.dhcp != NetIf.Dhcp.SELECTING) return;
                iface.dhcp = NetIf.Dhcp.REQUESTING;
                iface.dhcpServer = message.server();
                iface.dhcpOffer = message.address();
                iface.dhcpRetryAt = engine.now + 20;
                iface.dhcpAttempts = 0;
                // The host may sleep until the next DISCOVER was due, far later than this retry.
                engine.alarm(host, iface.dhcpRetryAt);
                dhcpSend(iface, DhcpMessage.Type.REQUEST, message.address(), message.server());
            }
            case ACK -> {
                if (iface.dhcp != NetIf.Dhcp.REQUESTING && iface.dhcp != NetIf.Dhcp.RENEWING) return;
                boolean changed = iface.address == null || !iface.address.address().equals(message.address());
                boolean first = iface.address == null;
                iface.dhcp = NetIf.Dhcp.BOUND;
                iface.address = new Cidr(message.address(), message.prefix());
                iface.gateway = message.gateway();
                iface.dns = message.dns();
                iface.portal = message.portal();
                iface.leaseTicks = message.leaseTicks();
                iface.leaseExpires = engine.now + message.leaseTicks();
                if (changed) {
                    iface.claim = ++engine.claims;
                    if (first) addressGained(host, iface);
                    else engine.derived.invalidate(Derived.Reason.ADDRESS);
                }
            }
            case NAK -> {
                if (iface.dhcp != NetIf.Dhcp.REQUESTING && iface.dhcp != NetIf.Dhcp.RENEWING) return;
                unbind(iface);
                iface.dhcpOffer = null;
            }
            default -> {
            }
        }
    }

    /**
     * A new lease changes one entry of the address index, not the network, so it is added without deriving
     * everything again: many computers booting together would otherwise repeat that for each of them.
     */
    void addressGained(HostStack host, NetIf iface) {
        var port = iface.port();
        if (engine.derived.stale() || engine.derived.topologyDue() || !iface.linked || port == null) {
            engine.derived.invalidate(Derived.Reason.ADDRESS);
            return;
        }
        var previous = engine.index.get(engine.topology.segmentOf(port).id).putIfAbsent(iface.address.address(),
                new Receiver(host, iface, null));
        // This claim is the newest, so an existing holder keeps the address.
        if (previous != null && previous.iface() != iface) {
            iface.conflict = true;
            // On a provider's network who has the right to it is worked out with everything else.
            if (engine.providers.present(engine.topology.segmentOf(port))) engine.derived.invalidate(Derived.Reason.ADDRESS);
        }
        engine.lines.gained(iface);
        engine.derived.updateLink(host, iface);
    }

    void unbind(NetIf iface) {
        iface.dhcp = NetIf.Dhcp.IDLE;
        iface.address = null;
        iface.gateway = null;
        iface.dns = List.of();
        iface.portal = null;
        iface.leaseExpires = 0;
        engine.derived.invalidate(Derived.Reason.ADDRESS);
    }

    void tickDhcp(HostStack host) {
        for (var iface : host.interfaces.values()) {
            if (iface.staticMode || iface.dhcp == NetIf.Dhcp.RELEASED) continue;
            if (iface.address != null && engine.now >= iface.leaseExpires) unbind(iface);
            if (!iface.linked) {
                if (iface.address == null) iface.dhcp = NetIf.Dhcp.IDLE;
                continue;
            }
            switch (iface.dhcp) {
                case IDLE -> {
                    var wait = engine.notBefore.get(iface);
                    if (wait == null || engine.now >= wait) {
                        engine.notBefore.remove(iface);
                        discover(iface, 0);
                    }
                }
                case SELECTING -> {
                    if (engine.now >= iface.dhcpRetryAt) discover(iface, iface.dhcpAttempts + 1);
                }
                case REQUESTING -> {
                    if (engine.now >= iface.dhcpRetryAt) {
                        if (++iface.dhcpAttempts > 3) {
                            discover(iface, 0);
                        } else {
                            iface.dhcpRetryAt = engine.now + 20;
                            dhcpSend(iface, DhcpMessage.Type.REQUEST, iface.dhcpOffer, iface.dhcpServer);
                        }
                    }
                }
                case BOUND -> {
                    if (engine.now >= renewAt(iface)) startRenewal(iface);
                }
                case RENEWING -> {
                    if (engine.now >= iface.dhcpRetryAt) startRenewal(iface);
                }
                default -> {
                }
            }
        }
    }

    void discover(NetIf iface, int attempt) {
        if (attempt == 0) iface.xid = engine.random.nextInt();
        iface.dhcp = NetIf.Dhcp.SELECTING;
        iface.dhcpAttempts = attempt;
        iface.dhcpRetryAt = engine.now + Math.min(160, 20L << Math.min(attempt, 3));
        dhcpSend(iface, DhcpMessage.Type.DISCOVER, null, null);
    }

    void startRenewal(NetIf iface) {
        iface.dhcp = NetIf.Dhcp.RENEWING;
        iface.dhcpRetryAt = engine.now + Math.max(20, iface.leaseTicks / 8);
        dhcpSend(iface, DhcpMessage.Type.REQUEST, iface.address.address(), iface.dhcpServer);
    }

    /** When the addresses of a host's interfaces next need something done. */
    long dhcpNext(HostStack host) {
        long next = Long.MAX_VALUE;
        if (!host.running()) return next;
        for (var iface : host.interfaces.values()) {
            if (iface.staticMode || iface.dhcp == NetIf.Dhcp.RELEASED) continue;
            if (iface.address != null) next = Math.min(next, iface.leaseExpires);
            if (!iface.linked) {
                if (iface.address == null && iface.dhcp != NetIf.Dhcp.IDLE) next = Math.min(next, engine.now + 1);
                continue;
            }
            next = Math.min(next, switch (iface.dhcp) {
                case IDLE -> Math.max(engine.now + 1, engine.notBefore.getOrDefault(iface, 0L));
                case SELECTING, REQUESTING, RENEWING -> iface.dhcpRetryAt;
                case BOUND -> renewAt(iface);
                default -> Long.MAX_VALUE;
            });
        }
        return next;
    }

    /** Half way through the lease, moved by up to an eighth so that leases given together are not renewed together. */
    static long renewAt(NetIf iface) {
        long eighth = iface.leaseTicks / 8;
        return iface.leaseExpires - iface.leaseTicks / 2 + spread(iface.device, eighth * 2 + 1) - eighth;
    }

    /** The computers this router gave an address renew it now, so that they learn of a new portal at once. */
    void askForPortal(NodePos router, RouterState state) {
        for (var host : engine.hosts.values()) {
            for (var iface : host.interfaces.values()) {
                if (iface.staticMode || iface.dhcp != NetIf.Dhcp.BOUND || !iface.linked) continue;
                var segment = engine.topology.segmentOf(iface.port());
                boolean ours = segment != null && segment.members.stream().anyMatch(p -> p.face() >= 0
                        && p.pos().equals(router) && engine.config(p).address() != null
                        && engine.config(p).address().address().equals(iface.dhcpServer));
                if (ours) {
                    startRenewal(iface);
                    engine.alarm(host, dhcpNext(host));
                }
            }
        }
    }
}
