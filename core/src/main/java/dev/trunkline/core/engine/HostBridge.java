package dev.trunkline.core.engine;

import dev.trunkline.core.host.Serving;
import static dev.trunkline.core.engine.NetEngine.*;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.dhcp.DhcpMessage;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.host.HostEnv;
import dev.trunkline.core.host.HostRoute;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.InterfaceInfo;
import dev.trunkline.core.host.NetIf;
import dev.trunkline.core.host.WirelessNetwork;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.router.AddressAllocator;
import dev.trunkline.core.service.CustomerBook;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * What a computer's network stack asks of the network. Every call takes the engine lock.
 */
final class HostBridge implements HostEnv {
    private final NetEngine engine;

    HostBridge(NetEngine engine) {
        this.engine = engine;
    }

    @Override
    public <T> T locked(Supplier<T> action) {
        return engine.locked(action);
    }

    @Override
    public long now() {
        return engine.now;
    }

    @Override
    public NetLimits limits() {
        return engine.limits;
    }

    @Override
    public Random random() {
        return engine.random;
    }

    @Override
    public DropReason send(HostStack host, Packet packet) {
        return engine.forwarding.send(host, packet);
    }

    @Override
    public Ip4 sourceFor(HostStack host, Ip4 destination) {
        engine.derived.refresh();
        var choice = engine.forwarding.route(host, destination, Ip4.ANY);
        // An absent destination is reported by the connection or probe itself.
        if (choice.drop() != null && choice.iface() == null) throw new NetException(choice.drop());
        return choice.iface() == null ? destination : choice.iface().usableAddress();
    }

    @Override
    public void defer(Runnable task) {
        engine.later(task);
    }

    @Override
    public AtomicInteger secureStreams() {
        return engine.secureStreams;
    }

    @Override
    public void emit(HostStack host, String name, Object... args) {
        engine.outbox.add(new Event(host, name, args));
    }

    @Override
    public List<InterfaceInfo> interfaces(HostStack host) {
        engine.derived.refresh();
        return host.interfaces.values().stream().map(i -> {
            // Behind a home router it is the house's line which has service or not, and the provider whose page it is.
            var router = engine.behindHome(i);
            var home = router == null ? null : engine.homes.get(router);
            boolean housed = home != null && home.uplink != null && engine.lines.state(router).equals("restricted");
            var portal = housed ? portalOf(home.uplink.next()) : i.staticMode ? null : i.portal;
            // The home router's own word about this computer goes first, then what the provider gives the house.
            var serving = engine.inspect.serving(i);
            if (serving == null && home != null && home.uplink != null) serving = engine.lines.serving(router);
            return new InterfaceInfo(i.name, i.wireless, i.up, i.device, i.staticMode, i.address, i.gateway, i.dns,
                    !i.staticMode && i.address != null ? Math.max(0, i.leaseExpires - engine.now) / 20 : null,
                    i.rxPackets, i.txPackets, i.rxBytes, i.txBytes, i.drops, i.reason,
                    portal, housed || engine.inspect.restricted(i), serving);
        }).toList();
    }

    @Override
    public void configure(HostStack host, String name, boolean staticMode, Cidr address, Ip4 gateway, List<Ip4> dns) {
        var iface = engine.iface(host, name);
        if (iface.anycast) throw new NetException("denied", "this address is fixed");
        if (staticMode) {
            if (address == null || address.prefix() < 8 || address.prefix() > 30 || !address.isHostAddress()
                    || AddressAllocator.RESERVED.contains(address.address()) || address.address().value() >>> 24 == 127
                    || address.address().value() >>> 24 == 0 || address.address().value() >>> 28 >= 14) {
                throw new NetException("invalid", "unusable address");
            }
            if (gateway != null && (!address.contains(gateway) || gateway.equals(address.address()))) {
                throw new NetException("invalid", "gateway must be another address in the subnet");
            }
            if (dns.size() > 4) throw new NetException("invalid", "too many DNS servers");
            if (iface.staticMode && address.equals(iface.staticAddress)
                    && java.util.Objects.equals(gateway, iface.staticGateway) && dns.equals(iface.staticDns)) {
                host.staticRoutes.removeIf(r -> r.interfaceName().equals(name));
                return; // nothing changes
            }
        } else if (!iface.staticMode && iface.dhcp != NetIf.Dhcp.RELEASED) {
            host.staticRoutes.removeIf(r -> r.interfaceName().equals(name));
            return; // already using DHCP
        }
        changeSettings(host);
        if (staticMode) {
            iface.claim = ++engine.claims;
            iface.dhcp = NetIf.Dhcp.IDLE;
            iface.leaseExpires = 0;
        } else if (iface.staticMode) {
            iface.address = null;
            iface.gateway = null;
            iface.dns = List.of();
            iface.dhcp = NetIf.Dhcp.IDLE;
            iface.dhcpOffer = null;
        }
        iface.staticMode = staticMode;
        iface.staticAddress = staticMode ? address : null;
        iface.staticGateway = staticMode ? gateway : null;
        iface.staticDns = staticMode ? List.copyOf(dns) : List.of();
        if (staticMode) {
            iface.address = address;
            iface.gateway = gateway;
            iface.dns = iface.staticDns;
        } else if (iface.dhcp == NetIf.Dhcp.RELEASED) {
            iface.dhcp = NetIf.Dhcp.IDLE;
        }
        host.staticRoutes.removeIf(r -> r.interfaceName().equals(name));
        engine.remember(iface);
        // Derived state follows at the next tick, or when something needs it; not once for every call.
        engine.derived.invalidate(Derived.Reason.HOST);
        engine.alarm(host, engine.now + 1); // replaces a lease timer which no longer applies
    }

    /**
     * Each change of interface settings makes the derived state be rebuilt, so a computer gets only so many.
     * Built-in services are the mod's own and are not limited.
     */
    private void changeSettings(HostStack host) {
        if (host.id < 0) return;
        host.settingsTokens = Math.min(engine.limits.settingsBurst,
                host.settingsTokens + (engine.now - host.settingsAt) / (double) Math.max(1, engine.limits.settingsRefillTicks));
        host.settingsAt = engine.now;
        if (host.settingsTokens < 1) {
            throw new NetException("rate_limited", "too many network settings changes; wait a moment");
        }
        host.settingsTokens--;
    }

    @Override
    public void renew(HostStack host, String name) {
        engine.derived.refresh();
        var iface = engine.iface(host, name);
        if (iface.staticMode) throw new NetException("invalid", "the interface is static");
        if (!iface.linked) throw new NetException(DropReason.LINK_DOWN);
        boolean outstanding = engine.now < iface.dhcpRetryAt && (iface.dhcp == NetIf.Dhcp.SELECTING
                || iface.dhcp == NetIf.Dhcp.REQUESTING || iface.dhcp == NetIf.Dhcp.RENEWING);
        if (outstanding) return;
        if (engine.now - iface.askedAt < DHCP_INTERVAL_TICKS) {
            if (iface.dhcp == NetIf.Dhcp.RELEASED) iface.dhcp = NetIf.Dhcp.IDLE; // asked at the next tick
            engine.alarm(host, engine.now + 1);
            return;
        }
        iface.askedAt = engine.now;
        if (iface.address != null) engine.dhcp.startRenewal(iface);
        else engine.dhcp.discover(iface, 0);
        engine.alarm(host, engine.dhcp.dhcpNext(host));
    }

    @Override
    public void release(HostStack host, String name) {
        engine.derived.refresh();
        var iface = engine.iface(host, name);
        if (iface.staticMode) throw new NetException("invalid", "the interface is static");
        if (iface.address != null && iface.linked && engine.now - iface.releasedAt >= DHCP_INTERVAL_TICKS) {
            iface.releasedAt = engine.now;
            engine.dhcp.dhcpSend(iface, DhcpMessage.Type.RELEASE, iface.address.address(), iface.dhcpServer);
        }
        if (iface.address != null || iface.dhcp != NetIf.Dhcp.RELEASED) engine.dhcp.unbind(iface);
        iface.dhcp = NetIf.Dhcp.RELEASED;
    }

    @Override
    public List<HostRoute> routes(HostStack host) {
        engine.derived.refresh();
        var out = new ArrayList<HostRoute>();
        for (var iface : host.interfaces.values()) {
            if (iface.usableAddress() == null) continue;
            out.add(new HostRoute(iface.address.canonical(), null, iface.name, 0, "connected"));
            if (iface.gateway != null) {
                out.add(new HostRoute(new Cidr(Ip4.ANY, 0), iface.gateway, iface.name, 100,
                        iface.staticMode ? "static" : "dhcp"));
            }
        }
        out.addAll(host.staticRoutes);
        return out;
    }

    @Override
    public void running(HostStack host, boolean running) {
        if (running) {
            // A rebooted computer is told the state of its links afresh, when the network is next looked at:
            // computers and telephones which start together cost one rebuild, not one each.
            for (var iface : host.interfaces.values()) {
                iface.up = false;
                iface.reason = "no_link";
            }
            if (!host.interfaces.isEmpty()) engine.derived.invalidate(Derived.Reason.HOST);
        } else {
            engine.unlocked.remove(host.id);
            engine.homeUnlocked.remove(host.id);
        }
    }

    @Override
    public void stopping(HostStack host) {
        if (host.id >= 0) {
            engine.faxes.remove(host.id);
            engine.phones.remove(host.id);
        }
    }

    private NetIf wireless(HostStack host, String name) {
        var iface = engine.iface(host, name);
        if (!iface.wireless) throw new NetException("invalid", name + " is wired; only wireless interfaces join networks");
        return iface;
    }

    @Override
    public List<WirelessNetwork> networks(HostStack host, String name) {
        engine.derived.refresh();
        return engine.wireless.listNetworks(wireless(host, name), false);
    }

    @Override
    public void join(HostStack host, String name, String ssid, String key) {
        var iface = wireless(host, name);
        if (ssid.isEmpty() || ssid.length() > 32) throw new NetException("invalid", "network name must be 1..32 bytes");
        if (key.length() > 64) throw new NetException("invalid", "key must be at most 64 bytes");
        var bases = engine.wireless.inRange(iface).stream().filter(b -> Wireless.ssid(b.spec()).equals(ssid)).toList();
        associate(host, iface, ssid, engine.wireless.checkKey(host.id, iface, bases, key));
    }

    @Override
    public void leave(HostStack host, String name) {
        associate(host, wireless(host, name), "", "");
    }

    private void associate(HostStack host, NetIf iface, String ssid, String key) {
        if (ssid.equals(iface.ssid) && key.equals(iface.key) && iface.onlyKind == null
                && iface.onlyOwner == null) return;
        changeSettings(host);
        iface.ssid = ssid;
        iface.key = key;
        iface.onlyKind = null;
        iface.onlyOwner = null;
        engine.remember(iface);
        engine.derived.invalidate(Derived.Reason.HOST);
    }

    @Override
    public int expose(HostStack host, Proto proto, int localPort, Ip4 peer, long ticks) {
        engine.derived.refresh();
        for (var iface : host.interfaces.values()) {
            var router = engine.behindHome(iface);
            if (router == null || engine.homes.get(router).uplink == null) continue;
            var mapping = engine.routers.get(router).nat.expose(proto, iface.usableAddress(), localPort, peer, engine.now + ticks);
            return mapping == null ? localPort : mapping.outsidePort();
        }
        return localPort;
    }

    @Override
    public void unexpose(HostStack host, Proto proto, int localPort, Ip4 peer) {
        engine.derived.refresh();
        for (var iface : host.interfaces.values()) {
            var router = engine.behindHome(iface);
            if (router != null) engine.routers.get(router).nat.withdraw(proto, iface.usableAddress(), localPort, peer);
        }
    }

    /** What a computer may know about the provider connection it uses: null without one. */
    private Map<String, Object> lineOf(HostStack host) {
        engine.derived.refresh();
        for (var iface : host.interfaces.values()) {
            var router = engine.behindHome(iface);
            var out = new LinkedHashMap<String, Object>();
            String portal = null;
            if (router != null) {
                var home = engine.homes.get(router);
                out.put("state", engine.lines.state(router));
                put(out, engine.lines.serving(router));
                if (home.uplink != null) {
                    out.put("wan", home.uplink.address().address().toString());
                    portal = portalOf(home.uplink.next());
                }
            } else {
                var session = iface.wireless ? engine.lines.byLineNow("m:" + iface.device) : null;
                if (session == null) continue;
                var port = new PortRef(engine.positionOf(session.access()), session.port());
                out.put("state", engine.forwarding.restricted(port.pos(), session.customer(), CustomerBook.Kind.DATA)
                        ? "restricted" : "active");
                put(out, engine.inspect.serving(port.pos(), session.customer()));
                out.put("wan", session.address().toString());
                portal = portalOf(port);
            }
            if (iface.gateway != null) out.put("gateway", iface.gateway.toString());
            if (portal != null) out.put("portal", portal);
            return out;
        }
        return null;
    }

    private static void put(Map<String, Object> out, Serving serving) {
        if (serving == null) return;
        out.put("service", serving.state());
        if (serving.down() > 0) out.put("downLimit", serving.down());
        if (serving.up() > 0) out.put("upLimit", serving.up());
    }

    private String portalOf(PortRef port) {
        var state = engine.routers.get(port.pos());
        return state == null ? null : state.rules.portal();
    }

    @Override
    public Map<String, Object> provision(HostStack host) {
        var provision = engine.provisions.get(host.id);
        for (var iface : host.interfaces.values()) {
            if (provision == null) provision = engine.deviceProvisions.get(iface.device);
        }
        var line = lineOf(host);
        if (provision == null && line == null) return null;
        var out = new LinkedHashMap<String, Object>();
        if (provision != null) {
            out.put("role", provision.role());
            out.put("config", Json.parse(provision.config(), 32_768));
        }
        if (line != null) out.put("line", line);
        return Collections.unmodifiableMap(out);
    }
}
