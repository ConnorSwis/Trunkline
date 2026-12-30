package dev.trunkline.core.border;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.DropReason;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.core.router.RouterTier;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The routes and transit rules a program has installed on border routers. Every change replaces a whole set, with
 * a revision: the same request again changes nothing, and a refused one changes nothing. Times are wall clock
 * milliseconds. Called under the engine lock.
 */
public final class BorderTable {
    public static final long MAX_LIFE_MILLIS = 24L * 3600 * 1000;
    public static final int MAX_PATH = 16;
    public static final int MAX_RULES = 64;
    public static final int MAX_RULE_PREFIXES = 16;
    private static final long MIN_BURST = 65_536;

    /** What the engine knows about a border router. */
    public interface Network {
        /** The number of its provider, or 0 if it has none that its owner holds. */
        long asn(DeviceId border);

        /** Whether that neighbour is there now, behind that port. */
        boolean peerLive(DeviceId border, String peerId, int port, Ip4 nextHop);

        /** Whether the whole prefix is that provider's. */
        boolean mayAnnounce(long asn, Cidr prefix);

        RouterTier tier(DeviceId border);

        /** The public blocks of the router's own provider. */
        List<Cidr> ownPrefixes(DeviceId border);
    }

    /** A route learned from a peer. {@code until} 0 when given means the longest allowed. Higher preference wins. */
    public record Entry(Cidr prefix, Ip4 nextHop, int port, long originAsn, List<Long> path, int preference,
            long until) {
    }

    /** {@code prefixes} hold the source or destination; {@code rate} bytes a second, 0 none; {@code until} 0 never. */
    public record TransitRule(String id, String fromPeer, String toPeer, List<Cidr> prefixes, long rate, long until,
            boolean bothWays) {
    }

    public record Applied(long revision, int installed, boolean repeated) {
    }

    public record Route(String peerId, Entry entry) {
    }

    /** Bytes and packets taken in from and sent out to a peer, and packets of it refused. */
    public record Usage(long in, long out, long packetsIn, long packetsOut, long dropped) {
    }

    private static final class Peer {
        long revision;
        String hash = "";
        List<Entry> entries = List.of();
        long in, out, packetsIn, packetsOut, dropped;
    }

    private static final class Bucket {
        double tokens;
        long at;
    }

    private static final class Border {
        final Map<String, Peer> peers = new TreeMap<>();
        List<TransitRule> rules = List.of();
        long policyRevision;
        String policyHash = "";
        /** Not saved. */
        final Map<String, Bucket> buckets = new LinkedHashMap<>();
    }

    private final Network network;
    private final Map<DeviceId, Border> borders = new TreeMap<>();
    private long generation;
    /** Told of every installed set of routes: border router and peer. */
    public java.util.function.BiConsumer<DeviceId, String> changed = (border, peer) -> {
    };

    public BorderTable(Network network) {
        this.network = network;
    }

    /** Changes whenever installed routes or rules do, so that routes can be computed again. */
    public long generation() {
        return generation;
    }

    /** Replaces everything learned from one peer, or nothing. */
    public Applied replacePeerRoutes(DeviceId border, String peerId, long revision, List<Entry> entries, long wall) {
        peerName(peerId);
        if (entries == null) throw new NetException("invalid", "no routes given");
        var tier = network.tier(border);
        if (entries.size() > tier.peerRoutes) throw tooMany(tier.peerRoutes, "routes");
        var text = new StringBuilder();
        for (var e : entries) checkShape(e, text);
        var hash = hash(text);
        var b = borders.get(border);
        var peer = b == null ? null : b.peers.get(peerId);
        if (peer != null && revision == peer.revision) {
            if (!peer.hash.equals(hash)) throw new NetException("conflict", "that revision had other routes");
            return new Applied(revision, peer.entries.size(), true);
        }
        if (revision < 1 || peer != null && revision < peer.revision) {
            throw new NetException("stale_revision", "a newer set of routes is installed");
        }
        long asn = network.asn(border);
        if (asn == 0) throw new NetException("denied", "this router has no provider");
        var seen = new java.util.HashSet<Cidr>();
        var installed = new ArrayList<Entry>();
        for (var e : entries) {
            var prefix = e.prefix().canonical();
            if (!seen.add(prefix)) throw new NetException("invalid", prefix + " is listed twice");
            if (!network.peerLive(border, peerId, e.port(), e.nextHop())) {
                throw new NetException("link_down", "the peer is not on that port");
            }
            if (!network.mayAnnounce(e.originAsn(), prefix)) {
                throw new NetException("denied", prefix + " does not belong to " + e.originAsn());
            }
            if (e.path().contains(asn) || e.originAsn() == asn) {
                throw new NetException("loop", "the path already holds this provider");
            }
            long until = e.until() == 0 ? wall + MAX_LIFE_MILLIS : e.until();
            if (until <= wall || until > wall + MAX_LIFE_MILLIS) {
                throw new NetException("expired", "a route lasts at most 24 hours from now");
            }
            installed.add(new Entry(prefix, e.nextHop(), e.port(), e.originAsn(), List.copyOf(e.path()),
                    e.preference(), until));
        }
        int others = 0;
        if (b != null) {
            for (var other : b.peers.entrySet()) {
                if (!other.getKey().equals(peerId)) others += live(other.getValue().entries, wall);
            }
        }
        if (others + installed.size() > tier.peerRoutes) throw tooMany(tier.peerRoutes, "routes");
        if (peer == null && b != null && b.peers.size() >= tier.peers) {
            // A peer with nothing left to route gives up its place.
            var idle = b.peers.entrySet().stream().filter(p -> live(p.getValue().entries, wall) == 0)
                    .map(Map.Entry::getKey).findFirst().orElse(null);
            if (idle == null) throw tooMany(tier.peers, "peers");
            b.peers.remove(idle);
        }
        if (b == null) borders.put(border, b = new Border());
        if (peer == null) b.peers.put(peerId, peer = new Peer());
        peer.revision = revision;
        peer.hash = hash;
        peer.entries = List.copyOf(installed);
        generation++;
        changed.accept(border, peerId);
        return new Applied(revision, installed.size(), false);
    }

    /** Replaces all transit rules, or nothing. */
    public Applied setTransitPolicy(DeviceId border, List<TransitRule> rules, long revision, long wall) {
        if (rules == null) throw new NetException("invalid", "no rules given");
        if (rules.size() > MAX_RULES) throw tooMany(MAX_RULES, "transit rules");
        var text = new StringBuilder();
        var checked = new ArrayList<TransitRule>();
        var ids = new java.util.HashSet<String>();
        for (var r : rules) {
            if (r == null) throw new NetException("invalid", "no rule given");
            peerName(r.id());
            peerName(r.fromPeer());
            peerName(r.toPeer());
            if (!ids.add(r.id())) throw new NetException("invalid", "two rules have the same id");
            if (r.prefixes() == null || r.prefixes().isEmpty() || r.prefixes().size() > MAX_RULE_PREFIXES) {
                throw new NetException("invalid", "a rule names 1 to " + MAX_RULE_PREFIXES + " prefixes");
            }
            if (r.rate() != 0 && (r.rate() < CustomerBook.MIN_RATE || r.rate() > CustomerBook.MAX_RATE)) {
                throw new NetException("invalid", "a rate is at least " + CustomerBook.MIN_RATE + " bytes a second, or 0");
            }
            if (r.until() < 0 || r.until() > CustomerBook.MAX_ENDS) throw new NetException("invalid", "invalid end time");
            var prefixes = r.prefixes().stream().map(Cidr::canonical).toList();
            checked.add(new TransitRule(r.id(), r.fromPeer(), r.toPeer(), prefixes, r.rate(), r.until(), r.bothWays()));
            text.append(r.id()).append(' ').append(r.fromPeer()).append(' ').append(r.toPeer()).append(' ')
                    .append(prefixes).append(' ').append(r.rate()).append(' ').append(r.until()).append(' ')
                    .append(r.bothWays()).append('\n');
        }
        var hash = hash(text);
        var b = borders.get(border);
        if (b != null && b.policyRevision > 0 && revision == b.policyRevision) {
            if (!b.policyHash.equals(hash)) throw new NetException("conflict", "that revision had other rules");
            return new Applied(revision, b.rules.size(), true);
        }
        if (revision < 1 || b != null && revision < b.policyRevision) {
            throw new NetException("stale_revision", "a newer policy is installed");
        }
        if (network.asn(border) == 0) throw new NetException("denied", "this router has no provider");
        for (var r : checked) {
            if (r.until() != 0 && r.until() <= wall) throw new NetException("expired", "a rule has already ended");
        }
        if (b == null) borders.put(border, b = new Border());
        b.rules = List.copyOf(checked);
        b.policyRevision = revision;
        b.policyHash = hash;
        b.buckets.clear();
        generation++;
        return new Applied(revision, checked.size(), false);
    }

    public List<TransitRule> transitPolicy(DeviceId border) {
        var b = borders.get(border);
        return b == null ? List.of() : b.rules;
    }

    /**
     * Why a packet may not cross from one side to another, or null if it may. A null peer is the router's own side.
     * Only traffic between two peers which neither comes from nor goes to the own provider's blocks needs a rule.
     */
    public DropReason admit(DeviceId border, String fromPeer, String toPeer, Ip4 src, Ip4 dst, int size, long wall) {
        if (fromPeer == null || toPeer == null) return null;
        for (var own : network.ownPrefixes(border)) {
            if (own.contains(src) || own.contains(dst)) return null;
        }
        var b = borders.get(border);
        boolean limited = false;
        if (b != null) {
            for (var r : b.rules) {
                boolean forward = r.fromPeer().equals(fromPeer) && r.toPeer().equals(toPeer);
                boolean back = r.bothWays() && r.fromPeer().equals(toPeer) && r.toPeer().equals(fromPeer);
                if (!forward && !back || r.until() != 0 && wall >= r.until()) continue;
                if (r.prefixes().stream().noneMatch(p -> p.contains(src) || p.contains(dst))) continue;
                if (r.rate() == 0) return null;
                long burst = Math.max(MIN_BURST, r.rate() * 2);
                var bucket = b.buckets.get(r.id());
                if (bucket == null) {
                    b.buckets.put(r.id(), bucket = new Bucket());
                    bucket.tokens = burst;
                    bucket.at = wall;
                }
                bucket.tokens = Math.min(burst, bucket.tokens + Math.max(0, wall - bucket.at) * r.rate() / 1000.0);
                bucket.at = wall;
                if (bucket.tokens > 0) {
                    bucket.tokens -= size;
                    return null;
                }
                limited = true;
            }
        }
        var peer = b == null ? null : b.peers.get(fromPeer);
        if (peer != null) peer.dropped++;
        return limited ? DropReason.RATE_LIMITED : DropReason.TRANSIT;
    }

    /** Counts a carried packet against its peers. */
    public void charge(DeviceId border, String fromPeer, String toPeer, int size) {
        var b = borders.get(border);
        if (b == null || size <= 0) return;
        var from = fromPeer == null ? null : b.peers.get(fromPeer);
        if (from != null) {
            from.in += size;
            from.packetsIn++;
        }
        var to = toPeer == null ? null : b.peers.get(toPeer);
        if (to != null) {
            to.out += size;
            to.packetsOut++;
        }
    }

    public Usage peerUsage(DeviceId border, String peerId) {
        var peer = peer(border, peerId);
        return peer == null ? new Usage(0, 0, 0, 0, 0)
                : new Usage(peer.in, peer.out, peer.packetsIn, peer.packetsOut, peer.dropped);
    }

    /** The peers that have a set of routes installed, even an empty one. */
    public List<String> peers(DeviceId border) {
        var b = borders.get(border);
        return b == null ? List.of() : List.copyOf(b.peers.keySet());
    }

    /** The revision installed for a peer, 0 none. */
    public long revision(DeviceId border, String peerId) {
        var peer = peer(border, peerId);
        return peer == null ? 0 : peer.revision;
    }

    public List<Entry> peerRoutes(DeviceId border, String peerId, long wall) {
        var peer = peer(border, peerId);
        return peer == null ? List.of() : peer.entries.stream().filter(e -> wall < e.until()).toList();
    }

    /**
     * The route to use: longest prefix, then higher preference, shorter path, lower peer id. Routes whose link is
     * down are passed over. Null if there is none.
     */
    public Route best(DeviceId border, Ip4 destination, long wall) {
        var b = borders.get(border);
        if (b == null) return null;
        Route best = null;
        for (var peer : b.peers.entrySet()) {
            for (var e : peer.getValue().entries) {
                if (e.prefix().contains(destination) && usable(border, peer.getKey(), e, wall)
                        && (best == null || better(e, best.entry()))) {
                    best = new Route(peer.getKey(), e);
                }
            }
        }
        return best;
    }

    /** The route to use for every prefix that has a usable one. */
    public List<Route> routes(DeviceId border, long wall) {
        var b = borders.get(border);
        if (b == null) return List.of();
        var out = new LinkedHashMap<Cidr, Route>();
        for (var peer : b.peers.entrySet()) {
            for (var e : peer.getValue().entries) {
                if (!usable(border, peer.getKey(), e, wall)) continue;
                var old = out.get(e.prefix());
                if (old == null || better(e, old.entry())) out.put(e.prefix(), new Route(peer.getKey(), e));
            }
        }
        return List.copyOf(out.values());
    }

    /** Drops routes which have ended; whether any had. */
    public boolean expire(long wall) {
        boolean changed = false;
        for (var b : borders.values()) {
            for (var peer : b.peers.values()) {
                if (live(peer.entries, wall) == peer.entries.size()) continue;
                peer.entries = peer.entries.stream().filter(e -> wall < e.until()).toList();
                changed = true;
            }
        }
        if (changed) generation++;
        return changed;
    }

    public boolean holds(DeviceId border) {
        return borders.containsKey(border);
    }

    public void forget(DeviceId border) {
        if (borders.remove(border) != null) generation++;
    }

    public Tree save() {
        var list = new ArrayList<Tree>();
        borders.keySet().forEach(id -> list.add(save(id).put("device", id.toString())));
        return new Tree().put("borders", list);
    }

    public void load(Tree tree) {
        borders.clear();
        generation++;
        if (!tree.has("borders")) return;
        for (var t : tree.getTrees("borders")) load(DeviceId.parse(t.getString("device")), t);
    }

    public Tree save(DeviceId border) {
        var b = borders.get(border);
        if (b == null) return new Tree();
        var peers = new ArrayList<Tree>();
        b.peers.forEach((id, p) -> {
            var entries = new ArrayList<Tree>();
            for (var e : p.entries) {
                entries.add(new Tree().put("prefix", e.prefix().toString()).put("nextHop", e.nextHop().toString())
                        .put("port", e.port()).put("origin", e.originAsn())
                        .put("path", e.path().stream().map(String::valueOf).toList()).put("preference", e.preference())
                        .put("until", e.until()));
            }
            peers.add(new Tree().put("id", id).put("revision", p.revision).put("hash", p.hash).put("entries", entries)
                    .put("in", p.in).put("out", p.out).put("packetsIn", p.packetsIn).put("packetsOut", p.packetsOut)
                    .put("dropped", p.dropped));
        });
        var rules = new ArrayList<Tree>();
        for (var r : b.rules) {
            rules.add(new Tree().put("id", r.id()).put("from", r.fromPeer()).put("to", r.toPeer())
                    .put("prefixes", r.prefixes().stream().map(Cidr::toString).toList()).put("rate", r.rate())
                    .put("until", r.until()).put("bothWays", r.bothWays() ? 1 : 0));
        }
        return new Tree().put("peers", peers).put("rules", rules).put("policyRevision", b.policyRevision)
                .put("policyHash", b.policyHash);
    }

    public void load(DeviceId border, Tree tree) {
        borders.remove(border);
        generation++;
        var b = new Border();
        if (tree.has("peers")) {
            for (var t : tree.getTrees("peers")) {
                if (b.peers.size() >= RouterTier.CARRIER.peers) break;
                var p = new Peer();
                p.revision = t.getLong("revision");
                p.hash = t.getString("hash");
                var entries = new ArrayList<Entry>();
                for (var e : t.getTrees("entries")) {
                    if (entries.size() >= RouterTier.CARRIER.peerRoutes) break;
                    entries.add(new Entry(Cidr.parse(e.getString("prefix")), Ip4.parse(e.getString("nextHop")),
                            e.getInt("port"), e.getLong("origin"),
                            e.getStrings("path").stream().map(Long::parseLong).toList(), e.getInt("preference"),
                            e.getLong("until")));
                }
                p.entries = List.copyOf(entries);
                p.in = t.has("in") ? t.getLong("in") : 0;
                p.out = t.has("out") ? t.getLong("out") : 0;
                p.packetsIn = t.has("packetsIn") ? t.getLong("packetsIn") : 0;
                p.packetsOut = t.has("packetsOut") ? t.getLong("packetsOut") : 0;
                p.dropped = t.has("dropped") ? t.getLong("dropped") : 0;
                b.peers.put(t.getString("id"), p);
            }
        }
        if (tree.has("rules")) {
            var rules = new ArrayList<TransitRule>();
            for (var t : tree.getTrees("rules")) {
                if (rules.size() >= MAX_RULES) break;
                rules.add(new TransitRule(t.getString("id"), t.getString("from"), t.getString("to"),
                        t.getStrings("prefixes").stream().map(Cidr::parse).toList(), t.getLong("rate"),
                        t.getLong("until"), t.getLong("bothWays") != 0));
            }
            b.rules = List.copyOf(rules);
        }
        b.policyRevision = tree.has("policyRevision") ? tree.getLong("policyRevision") : 0;
        b.policyHash = tree.has("policyHash") ? tree.getString("policyHash") : "";
        if (!b.peers.isEmpty() || b.policyRevision > 0) borders.put(border, b);
    }

    private Peer peer(DeviceId border, String peerId) {
        var b = borders.get(border);
        return b == null ? null : b.peers.get(peerId);
    }

    private boolean usable(DeviceId border, String peerId, Entry e, long wall) {
        return wall < e.until() && network.peerLive(border, peerId, e.port(), e.nextHop());
    }

    /** Peers come in order of their ids, so an equal route does not replace an earlier one. */
    private static boolean better(Entry a, Entry b) {
        if (a.prefix().prefix() != b.prefix().prefix()) return a.prefix().prefix() > b.prefix().prefix();
        if (a.preference() != b.preference()) return a.preference() > b.preference();
        return a.path().size() < b.path().size();
    }

    private static int live(List<Entry> entries, long wall) {
        return (int) entries.stream().filter(e -> wall < e.until()).count();
    }

    private static void checkShape(Entry e, StringBuilder text) {
        if (e == null || e.prefix() == null || e.nextHop() == null || e.path() == null) {
            throw new NetException("invalid", "a route needs a prefix, a next hop and a path");
        }
        if (e.port() < 0 || e.port() > 5) throw new NetException("invalid", "no such port");
        if (e.originAsn() < 1 || e.path().size() > MAX_PATH
                || e.path().stream().anyMatch(a -> a == null || a < 1)) {
            throw new NetException("invalid", "a path is up to " + MAX_PATH + " provider numbers");
        }
        if (e.preference() < 0 || e.preference() > 65535) {
            throw new NetException("invalid", "preference is 0 to 65535");
        }
        text.append(e.prefix()).append(' ').append(e.nextHop()).append(' ').append(e.port()).append(' ')
                .append(e.originAsn()).append(' ').append(e.path()).append(' ').append(e.preference()).append(' ')
                .append(e.until()).append('\n');
    }

    private static void peerName(String name) {
        if (name == null || !name.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new NetException("invalid", "a peer or rule id is 1 to 64 letters, digits, '.', '-' or '_'");
        }
    }

    private static NetException tooMany(int max, String what) {
        return new NetException("limit", "at most " + max + " " + what + " on this router");
    }

    private static String hash(CharSequence text) {
        return Crypto.toHex(Crypto.sha256(text.toString().getBytes(StandardCharsets.UTF_8)));
    }
}
