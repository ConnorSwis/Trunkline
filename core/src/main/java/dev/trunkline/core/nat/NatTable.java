package dev.trunkline.core.nat;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.Proto;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.router.RouterTier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The address translation of one home router. A mapping belongs to one inside address and port, whoever the other
 * end is; only peers it sent to, or was permitted to hear, may answer. Mappings are never saved, forwards are.
 * Times are engine ticks. ICMP uses the echo id as the port. Called under the engine lock.
 */
public final class NatTable {
    public record Mapping(Proto proto, Ip4 inside, int insidePort, int outsidePort) {
    }

    private static final long DATAGRAM_IDLE = 1200;
    private static final long STREAM_IDLE = 6000;
    private static final long ECHO_IDLE = 200;
    private static final int MAX_PEERS = 256;
    private static final int MAX_PERMITS = 16;
    private static final int FIRST_PORT = 49152;
    /** How long a connection which both ends closed, or one reset, keeps its place: for the last packets. */
    private static final long CLOSE_GRACE = 100;
    /** A mapping idle this long may give way to a new one when the table is full. */
    private static final long EVICT_IDLE = 100;

    private record Inside(Proto proto, Ip4 address, int port) {
    }

    private record Outside(Proto proto, int port) {
    }

    private record Peer(Ip4 address, int port) {
    }

    /** What has been seen of the end of one connection. */
    private static final class Half {
        boolean out;
        boolean in;
        long due = Long.MAX_VALUE;
    }

    private record Closing(Inside key, Peer peer, long due) {
    }

    private static final class Entry {
        Mapping mapping;
        long used;
        /** Kept at least until this tick. */
        long hold;
        /** Peers sent to, oldest first. */
        final LinkedHashMap<Peer, Boolean> peers = new LinkedHashMap<>();
        /** Addresses which may answer from any port, until a tick. */
        final LinkedHashMap<Ip4, Long> permits = new LinkedHashMap<>();
        /** Connections with a FIN or reset seen. */
        final Map<Peer, Half> ending = new HashMap<>();
    }

    /** Connections to be forgotten, in the order they are due. */
    private final ArrayDeque<Closing> closing = new ArrayDeque<>();

    private final Map<Inside, Entry> inside = new LinkedHashMap<>();
    private final Map<Outside, Entry> outside = new HashMap<>();
    private List<PortForward> forwards = List.of();
    private int maxMappings;
    private int maxForwards;
    private int next = FIRST_PORT;
    private long refused;

    public NatTable() {
        this(RouterTier.STANDARD);
    }

    public NatTable(RouterTier tier) {
        tier(tier);
    }

    public void tier(RouterTier tier) {
        maxMappings = tier.natEntries;
        maxForwards = tier.forwards;
    }

    /** The mapping a packet leaves through, or null if the table is full. */
    public Mapping outbound(Proto proto, Ip4 address, int insidePort, Ip4 peer, int peerPort, long tick) {
        var forwarded = forwarded(proto, address, insidePort);
        if (forwarded != null) return forwarded;
        var entry = entry(proto, address, insidePort, tick);
        if (entry == null) return null;
        entry.used = tick;
        var key = new Peer(peer, peerPort);
        entry.peers.remove(key);
        entry.peers.put(key, true);
        if (entry.peers.size() > MAX_PEERS) entry.peers.remove(entry.peers.keySet().iterator().next());
        return entry.mapping;
    }

    /** Where a packet from outside goes, or null: then it is dropped without an answer, and counted. */
    public Mapping inbound(Proto proto, int outsidePort, Ip4 peer, int peerPort, long tick) {
        for (var f : forwards) {
            if (f.proto() == proto && outsidePort >= f.first() && outsidePort <= f.last()) {
                return new Mapping(proto, f.to(), f.toPort() + outsidePort - f.first(), outsidePort);
            }
        }
        var entry = outside.get(new Outside(proto, outsidePort));
        if (entry != null && !expired(entry, tick)
                && (entry.peers.containsKey(new Peer(peer, peerPort)) || entry.permits.getOrDefault(peer, -1L) >= tick)) {
            entry.used = tick;
            return entry.mapping;
        }
        refused++;
        return null;
    }

    /** Lets any port of {@code peer} answer until {@code untilTick}. */
    public void permit(Proto proto, Ip4 address, int insidePort, Ip4 peer, long untilTick) {
        expose(proto, address, insidePort, peer, untilTick);
    }

    /** Opens a mapping for {@code peer} and keeps it until {@code untilTick}; null if the table is full. */
    public Mapping expose(Proto proto, Ip4 address, int insidePort, Ip4 peer, long untilTick) {
        var forwarded = forwarded(proto, address, insidePort);
        if (forwarded != null) return forwarded;
        var found = inside.get(new Inside(proto, address, insidePort));
        var entry = found != null ? found : create(proto, address, insidePort);
        if (entry == null) return null;
        if (found == null) entry.used = Long.MIN_VALUE / 2;
        entry.hold = Math.max(entry.hold, untilTick);
        long until = Math.max(entry.permits.getOrDefault(peer, untilTick), untilTick);
        entry.permits.remove(peer);
        entry.permits.put(peer, until);
        if (entry.permits.size() > MAX_PERMITS) entry.permits.remove(entry.permits.keySet().iterator().next());
        return entry.mapping;
    }

    /** Ends a permission: the peer may not open anything new. Peers already answered stay. */
    public void withdraw(Proto proto, Ip4 address, int insidePort, Ip4 peer) {
        var entry = inside.get(new Inside(proto, address, insidePort));
        if (entry == null || entry.permits.remove(peer) == null) return;
        if (entry.permits.isEmpty()) entry.hold = 0;
    }

    /** Whose outside port this is, or null. For a router turning its own hosts round; nothing is checked. */
    public Mapping byOutside(Proto proto, int outsidePort) {
        var entry = outside.get(new Outside(proto, outsidePort));
        return entry == null ? null : entry.mapping;
    }

    /** The mapping of an inside port, or null. */
    public Mapping of(Proto proto, Ip4 address, int insidePort) {
        var forwarded = forwarded(proto, address, insidePort);
        if (forwarded != null) return forwarded;
        var entry = inside.get(new Inside(proto, address, insidePort));
        return entry == null ? null : entry.mapping;
    }

    /** The inside socket was closed: its mapping goes. */
    public void closed(Proto proto, Ip4 address, int insidePort) {
        var entry = inside.remove(new Inside(proto, address, insidePort));
        if (entry != null) outside.remove(new Outside(proto, entry.mapping.outsidePort()));
    }

    /** One connection ended: that peer may not answer any more, and a mapping without peers goes. */
    public void closed(Proto proto, Ip4 address, int insidePort, Ip4 peer, int peerPort) {
        var entry = inside.get(new Inside(proto, address, insidePort));
        if (entry == null) return;
        entry.peers.remove(new Peer(peer, peerPort));
        if (entry.peers.isEmpty() && entry.permits.isEmpty()) closed(proto, address, insidePort);
    }

    /**
     * A stream segment passed which is part of the end of a connection ({@code fin} or {@code reset}), or opens one
     * ({@code syn}). Once both directions have finished, or either was reset, the connection is forgotten a few
     * seconds later, and its mapping with it if nobody else uses it.
     */
    public void stream(Ip4 address, int insidePort, Ip4 peer, int peerPort, boolean syn, boolean fin, boolean reset,
            boolean outward, long tick) {
        var key = new Inside(Proto.STREAM, address, insidePort);
        var entry = inside.get(key);
        if (entry == null) return;
        var other = new Peer(peer, peerPort);
        if (syn) {
            entry.ending.remove(other);
            return;
        }
        if (!fin && !reset) return;
        var half = entry.ending.computeIfAbsent(other, k -> new Half());
        if (outward) half.out = true;
        else half.in = true;
        if (half.due == Long.MAX_VALUE && (reset || half.out && half.in)) {
            half.due = tick + CLOSE_GRACE;
            closing.add(new Closing(key, other, half.due));
        }
    }

    /** Forgets the connections whose grace is over. */
    private void reap(long tick) {
        while (!closing.isEmpty() && closing.peek().due <= tick) {
            var next = closing.poll();
            var entry = inside.get(next.key);
            var half = entry == null ? null : entry.ending.get(next.peer);
            if (half == null || half.due != next.due) continue;
            entry.ending.remove(next.peer);
            closed(next.key.proto, next.key.address, next.key.port, next.peer.address, next.peer.port);
        }
    }

    /**
     * Gives up one mapping of a full table: the oldest whose connections have all ended, else the one idle longest,
     * if that is long enough. Mappings kept open for somebody stay.
     */
    private void evict(long tick) {
        Entry done = null;
        Entry idle = null;
        for (var entry : inside.values()) {
            if (entry.hold >= tick) continue;
            boolean ended = !entry.peers.isEmpty() && entry.peers.keySet().stream().allMatch(peer -> {
                var half = entry.ending.get(peer);
                return half != null && half.due != Long.MAX_VALUE;
            });
            if (ended) {
                if (done == null || entry.used < done.used) done = entry;
            } else if (tick - entry.used > EVICT_IDLE && (idle == null || entry.used < idle.used)) {
                idle = entry;
            }
        }
        var gone = done != null ? done : idle;
        if (gone != null) closed(gone.mapping.proto(), gone.mapping.inside(), gone.mapping.insidePort());
    }

    /** Forgets every mapping (the outside address changed). */
    public void clear() {
        inside.clear();
        outside.clear();
        closing.clear();
    }

    public void expire(long tick) {
        reap(tick);
        for (var it = inside.values().iterator(); it.hasNext();) {
            var entry = it.next();
            entry.permits.values().removeIf(until -> until < tick);
            if (expired(entry, tick)) {
                outside.remove(new Outside(entry.mapping.proto(), entry.mapping.outsidePort()));
                it.remove();
            }
        }
    }

    public int size() {
        return inside.size();
    }

    /** The most mappings the table holds. */
    public int limit() {
        return maxMappings;
    }

    /** Packets from outside which were not let in. */
    public long refused() {
        return refused;
    }

    /** Replaces all forwards, or none of them. */
    public void setForwards(List<PortForward> list) {
        if (list.size() > maxForwards) throw new NetException("limit", "at most " + maxForwards + " forwards");
        for (int i = 0; i < list.size(); i++) {
            var a = list.get(i);
            for (int j = 0; j < i; j++) {
                var b = list.get(j);
                if (a.proto() == b.proto() && a.first() <= b.last() && b.first() <= a.last()) {
                    throw new NetException("invalid", "two forwards use the same outside port");
                }
            }
        }
        forwards = List.copyOf(list);
        for (var it = inside.values().iterator(); it.hasNext();) {
            var m = it.next().mapping;
            if (forwardedOutside(m.proto(), m.outsidePort()) || forwarded(m.proto(), m.inside(), m.insidePort()) != null) {
                outside.remove(new Outside(m.proto(), m.outsidePort()));
                it.remove();
            }
        }
    }

    public List<PortForward> forwards() {
        return forwards;
    }

    public Tree save() {
        var list = new ArrayList<Tree>();
        for (var f : forwards) {
            list.add(new Tree().put("proto", f.proto().name()).put("first", f.first()).put("last", f.last())
                    .put("to", f.to().toString()).put("toPort", f.toPort()).put("name", f.name()));
        }
        return new Tree().put("forwards", list);
    }

    public void load(Tree tree) {
        clear();
        var out = new ArrayList<PortForward>();
        if (tree.has("forwards")) {
            for (var t : tree.getTrees("forwards")) {
                if (out.size() >= RouterTier.CARRIER.forwards) break;
                out.add(new PortForward(Proto.valueOf(t.getString("proto")), t.getInt("first"), t.getInt("last"),
                        Ip4.parse(t.getString("to")), t.getInt("toPort"), t.has("name") ? t.getString("name") : ""));
            }
        }
        forwards = List.copyOf(out);
    }

    private Mapping forwarded(Proto proto, Ip4 address, int insidePort) {
        for (var f : forwards) {
            if (f.proto() == proto && f.to().equals(address) && insidePort >= f.toPort()
                    && insidePort <= f.toPort() + (f.last() - f.first())) {
                return new Mapping(proto, address, insidePort, f.first() + insidePort - f.toPort());
            }
        }
        return null;
    }

    private boolean forwardedOutside(Proto proto, int port) {
        return forwards.stream().anyMatch(f -> f.proto() == proto && port >= f.first() && port <= f.last());
    }

    private static boolean expired(Entry entry, long tick) {
        long idle = switch (entry.mapping.proto()) {
            case STREAM -> STREAM_IDLE;
            case ICMP -> ECHO_IDLE;
            default -> DATAGRAM_IDLE;
        };
        return tick > entry.hold && tick - entry.used > idle;
    }

    private Entry entry(Proto proto, Ip4 address, int insidePort, long tick) {
        reap(tick);
        var found = inside.get(new Inside(proto, address, insidePort));
        if (found != null && !expired(found, tick)) return found;
        if (found != null) closed(proto, address, insidePort);
        if (inside.size() >= maxMappings) expire(tick);
        if (inside.size() >= maxMappings) evict(tick);
        return create(proto, address, insidePort);
    }

    private Entry create(Proto proto, Ip4 address, int insidePort) {
        if (inside.size() >= maxMappings) return null;
        int port = insidePort;
        if (port < 1 || port > 65535 || !free(proto, port)) {
            port = 0;
            for (int i = 0; i <= 65535 - FIRST_PORT && port == 0; i++) {
                if (free(proto, next)) port = next;
                next = next >= 65535 ? FIRST_PORT : next + 1;
            }
            if (port == 0) return null;
        }
        var entry = new Entry();
        entry.mapping = new Mapping(proto, address, insidePort, port);
        inside.put(new Inside(proto, address, insidePort), entry);
        outside.put(new Outside(proto, port), entry);
        return entry;
    }

    private boolean free(Proto proto, int port) {
        return !outside.containsKey(new Outside(proto, port)) && !forwardedOutside(proto, port);
    }
}
