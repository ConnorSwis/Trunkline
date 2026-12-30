package dev.trunkline.core.engine;

import static dev.trunkline.core.engine.NetEngine.*;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.graph.Topology;
import dev.trunkline.core.host.NetIf;
import dev.trunkline.core.host.WirelessNetwork;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.core.security.Crypto;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/**
 * Wireless interfaces: which access points and towers are in range, joining a network and which base serves an
 * interface. Engine lock held.
 */
final class Wireless {
    private final NetEngine engine;

    Wireless(NetEngine engine) {
        this.engine = engine;
    }

    public void moveWireless(int hostId, String ifName, NodePos position) {
        engine.run(() -> {
            var iface = engine.iface(engine.host(hostId), ifName);
            if (!iface.wireless) throw new NetException("invalid", "not a wireless interface");
            if (iface.pos.equals(position)) return;
            iface.pos = position;
            // Only a change of network needs the derived state to be rebuilt.
            if (!Objects.equals(association(iface), iface.associated)) engine.derived.invalidate(Derived.Reason.WIRELESS);
        });
    }

    /** Chooses the wireless network: {@code ssid} is an access point SSID or tower channel, "" any open one. */
    public void configureWireless(int hostId, String ifName, String ssid, String key) {
        engine.run(() -> {
            var iface = engine.iface(engine.host(hostId), ifName);
            if (!iface.wireless) throw new NetException("invalid", "not a wireless interface");
            if (ssid.equals(iface.ssid) && key.equals(iface.key) && iface.onlyKind == null
                    && iface.onlyOwner == null) return;
            iface.ssid = ssid;
            iface.key = key;
            iface.onlyKind = null;
            iface.onlyOwner = null;
            engine.derived.invalidate(Derived.Reason.WIRELESS);
        });
    }

    /** Like {@code networks()}, but networks of different owners are listed apart. */
    public List<WirelessNetwork> surveyWireless(int hostId, String ifName) {
        return engine.locked(() -> {
            engine.derived.refresh();
            return listNetworks(engine.iface(engine.host(hostId), ifName), true);
        });
    }

    /** Whether every base of the network in range lets devices in by carrier and none by a key. */
    public boolean wirelessByCarrier(int hostId, String ifName, String ssid, String kind, String owner) {
        return engine.locked(() -> {
            var found = group(engine.iface(engine.host(hostId), ifName), ssid, kind, owner);
            return !found.isEmpty() && found.stream().noneMatch(b -> keyed(b.spec()));
        });
    }

    /** "ok", "wrong_key", "denied" (blocked) or "not_found" (out of range). */
    public String wirelessAccess(int hostId, String ifName, String ssid, String kind, String owner, String key) {
        return engine.locked(() -> {
            var iface = engine.iface(engine.host(hostId), ifName);
            var found = group(iface, ssid, kind, owner);
            if (found.isEmpty()) return "not_found";
            found.removeIf(b -> blocks(b.spec(), iface) || !keyed(b.spec()) && !admitted(iface, b.spec().pos()));
            if (found.isEmpty()) return "denied";
            return found.stream().anyMatch(b -> !keyed(b.spec())
                    || Crypto.equals(utf8(key), utf8(b.spec().attribute("key")))) ? "ok" : "wrong_key";
        });
    }

    /**
     * Uses exactly this network from now on, or with {@code kind} "none" no network at all. Nothing is checked:
     * an interface only associates with a base whose key it has.
     */
    public void pickWireless(int hostId, String ifName, String ssid, String key, String kind, String owner) {
        engine.run(() -> pick(engine.iface(engine.host(hostId), ifName), ssid, key, kind, owner));
    }

    /** As {@code join()}, for the network of one kind and owner. Returns the key now in use. */
    public String joinWireless(int hostId, String ifName, String ssid, String kind, String owner, String key) {
        return engine.locked(() -> {
            engine.derived.refresh();
            var iface = engine.iface(engine.host(hostId), ifName);
            var chosen = checkKey(hostId, iface, group(iface, ssid, kind, owner), key);
            pick(iface, ssid, chosen, kind, owner);
            return chosen;
        });
    }

    /**
     * Whether the network's nearest base stands on a closed router with which the interface has no running service,
     * so that joining it reaches only the free addresses.
     */
    public boolean wirelessNeedsPlan(int hostId, String ifName, String ssid, String kind, String owner) {
        return engine.locked(() -> {
            engine.derived.refresh();
            var iface = engine.iface(engine.host(hostId), ifName);
            var nearest = group(iface, ssid, kind, owner).stream()
                    .min(java.util.Comparator.comparingDouble(Base::distance)).orElse(null);
            if (nearest == null) return false;
            var segment = engine.topology.segmentOf(PortRef.device(nearest.spec().pos()));
            if (segment == null) return false;
            for (var port : segment.members) {
                var state = port.face() < 0 ? null : engine.routers.get(port.pos());
                if (state != null && engine.forwarding.restricted(port.pos(), iface.device, CustomerBook.Kind.DATA)) {
                    return true;
                }
            }
            return false;
        });
    }

    /** Whether the interface has an address which the network it is on stands behind. */
    public boolean wirelessServed(int hostId, String ifName) {
        return engine.locked(() -> {
            engine.derived.refresh();
            var iface = engine.iface(engine.host(hostId), ifName);
            return iface.linked && iface.address != null && (iface.staticMode || !engine.derived.dhcpServers(iface).isEmpty());
        });
    }

    void pick(NetIf iface, String ssid, String key, String kind, String owner) {
        boolean another = !ssid.equals(iface.ssid) || !kind.equals(iface.onlyKind) || !owner.equals(iface.onlyOwner);
        if (!another && key.equals(iface.key)) return;
        // An address from the network left behind must not pass for one of the new network's.
        if (another && iface.onlyKind != null && !iface.staticMode && iface.dhcp != NetIf.Dhcp.RELEASED) {
            engine.dhcp.unbind(iface);
        }
        iface.ssid = ssid;
        iface.key = key;
        iface.onlyKind = kind;
        iface.onlyOwner = owner;
        engine.remember(iface);
        // As with moving: only a change of the base it is joined to needs the derived state to be rebuilt.
        if (!Objects.equals(association(iface), iface.associated)) engine.derived.invalidate(Derived.Reason.WIRELESS);
    }

    static String kind(NodeSpec base) {
        return base.kind() == NodeKind.TOWER ? "tower" : "ap";
    }

    List<Base> group(NetIf iface, String ssid, String kind, String owner) {
        var found = new ArrayList<>(inRange(iface));
        found.removeIf(b -> !ssid(b.spec()).equals(ssid) || !kind(b.spec()).equals(kind)
                || !b.spec().attribute("owner").equals(owner));
        return found;
    }

    /** The checks of joining: returns the key to use, "" for an open network, or throws. */
    String checkKey(int hostId, NetIf iface, List<Base> bases, String key) {
        if (bases.isEmpty()) throw new NetException("not_found", "no network of that name is in range");
        bases = bases.stream().filter(b -> !blocks(b.spec(), iface)).toList();
        if (bases.isEmpty()) throw new NetException("denied", "this device is blocked from that network");
        // A base which admits by carrier asks for no key.
        if (bases.stream().anyMatch(b -> !keyed(b.spec()) && admitted(iface, b.spec().pos()))) return "";
        bases = bases.stream().filter(b -> keyed(b.spec())).toList();
        if (bases.isEmpty()) throw new NetException(DropReason.CARRIER);
        boolean open = bases.stream().anyMatch(b -> b.spec().attribute("key").isEmpty());
        boolean locked = bases.stream().anyMatch(b -> !b.spec().attribute("key").isEmpty());
        if (!locked || open && key.isEmpty()) return "";
        if (key.isEmpty()) throw new NetException("denied", "this network needs a key");
        engine.sweep(engine.keyAttempts);
        var attempts = engine.keyAttempts.computeIfAbsent(hostId, k -> new ArrayDeque<>());
        while (!attempts.isEmpty() && engine.now - attempts.peek() >= 1200) attempts.poll();
        if (attempts.size() >= engine.limits.maxKeyAttemptsPerMinute) {
            throw new NetException("rate_limited", "too many wrong keys; wait a minute");
        }
        if (bases.stream().noneMatch(b -> Crypto.equals(utf8(key), utf8(b.spec().attribute("key"))))) {
            attempts.add(engine.now);
            throw new NetException("denied", "wrong key");
        }
        return key;
    }

    List<WirelessNetwork> listNetworks(NetIf iface, boolean byOwner) {
        var found = new LinkedHashMap<List<Object>, WirelessNetwork>();
        for (var base : inRange(iface)) {
            var spec = base.spec();
            var ssid = ssid(spec);
            var kind = kind(spec);
            var owner = spec.attribute("owner");
            boolean locked = keyed(spec) ? !spec.attribute("key").isEmpty() : !admitted(iface, spec.pos());
            boolean joined = iface.associated != null && iface.associated.pos().equals(spec.pos());
            var key = byOwner ? List.<Object>of(ssid, kind, owner) : List.<Object>of(ssid, kind, locked);
            var carrier = spec.attribute("carrier").isEmpty() ? null : spec.attribute("carrier");
            var bars = WirelessNetwork.signal(base.distance(), base.range());
            var old = found.get(key);
            // Carrier and signal are those of the base in use, otherwise of the nearest.
            boolean better = old == null || joined || !old.joined() && base.distance() < old.distance();
            found.put(key, new WirelessNetwork(ssid, kind, old == null ? locked : locked && old.locked(),
                    old == null ? base.distance() : Math.min(old.distance(), base.distance()),
                    joined || old != null && old.joined(), better ? carrier : old.carrier(),
                    better ? bars : old.signal(), better ? owner : old.owner()));
        }
        return found.values().stream().sorted((a, b) -> Double.compare(a.distance(), b.distance())).toList();
    }

    static String ssid(NodeSpec base) {
        return base.attribute(base.kind() == NodeKind.TOWER ? "channel" : "ssid");
    }

    static long cell(int x, int z) {
        return (long) x << 32 | z & 0xFFFF_FFFFL;
    }

    void indexBases() {
        engine.basesDirty = false;
        engine.cells.clear();
        engine.wide.clear();
        var specs = new ArrayList<NodeSpec>();
        for (var pos : engine.graph.ofKind(NodeKind.ACCESS_POINT)) specs.add(engine.graph.get(pos));
        for (var pos : engine.graph.ofKind(NodeKind.TOWER)) specs.add(engine.graph.get(pos));
        specs.sort((a, b) -> a.pos().compareTo(b.pos()));
        for (var spec : specs) {
            int range = Topology.towerRange(engine.graph, spec, engine.limits.topology());
            var at = spec.pos();
            var station = new Station(spec, range);
            int west = at.x() - range >> 8, east = at.x() + range >> 8;
            int north = at.z() - range >> 8, south = at.z() + range >> 8;
            if ((east - west + 1L) * (south - north + 1L) > MAX_CELLS) {
                engine.wide.add(station);
                continue;
            }
            var grid = engine.cells.computeIfAbsent(at.dim(), k -> new HashMap<>());
            for (int x = west; x <= east; x++) {
                for (int z = north; z <= south; z++) {
                    grid.computeIfAbsent(cell(x, z), k -> new ArrayList<>(2)).add(station);
                }
            }
        }
    }

    /** The access points and towers whose radio reaches the interface, in position order. */
    List<Base> inRange(NetIf iface) {
        if (engine.basesDirty) indexBases();
        var out = new ArrayList<Base>();
        var grid = engine.cells.get(iface.pos.dim());
        if (grid != null) {
            reaching(out, grid.getOrDefault(cell(iface.pos.x() >> 8, iface.pos.z() >> 8), List.of()), iface.pos);
        }
        if (!engine.wide.isEmpty()) {
            reaching(out, engine.wide, iface.pos);
            out.sort((a, b) -> a.spec().pos().compareTo(b.spec().pos()));
        }
        return out;
    }

    static void reaching(List<Base> out, List<Station> stations, NodePos at) {
        for (var station : stations) {
            double distance = station.spec().pos().distance(at);
            if (distance <= station.range()) out.add(new Base(station.spec(), distance, station.range()));
        }
    }

    /** Whether the base lets devices in by key, not by carrier. */
    boolean keyed(NodeSpec base) {
        return engine.baseAccess.mode(base.pos()) == BaseAccess.Mode.KEY;
    }

    boolean admitted(NetIf iface, NodePos base) {
        return engine.baseAccess.admits(iface.hostId, iface.name, base, engine.wallClock.getAsLong());
    }

    /** The nearest base that offers the chosen (or, by default, any open) network. This is also roaming. */
    PortRef association(NetIf iface) {
        NodeSpec best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (var base : inRange(iface)) {
            var spec = base.spec();
            if (!iface.ssid.isEmpty() && !iface.ssid.equals(ssid(spec))) continue;
            if (keyed(spec) && !Crypto.equals(utf8(iface.key), utf8(spec.attribute("key")))) continue;
            if (!admitted(iface, spec.pos())) continue;
            if (blocks(spec, iface)) continue;
            if (iface.onlyKind != null && !iface.onlyKind.equals(kind(spec))) continue;
            if (iface.onlyOwner != null && !iface.onlyOwner.equals(spec.attribute("owner"))) continue;
            if (base.distance() < bestDistance) {
                best = spec;
                bestDistance = base.distance();
            }
        }
        return best == null ? null : PortRef.device(best.pos());
    }

    static boolean blocks(NodeSpec base, NetIf iface) {
        var list = base.attribute(BlockList.ATTRIBUTE);
        return !list.isEmpty() && BlockList.parse(list).containsKey(iface.device);
    }

    static byte[] utf8(String s) {
        return s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
}
