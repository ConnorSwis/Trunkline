package dev.trunkline.core.registry;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * The world's root registry: ownership of domains by Ed25519 key, delegation and hosted records, plus the DNS
 * answers for the root and the hosted zones. Not thread safe on its own (the engine lock guards it). Times are
 * engine ticks.
 */
public final class RootRegistry {
    private static final long DAY_TICKS = 24L * 3600 * 20;
    private static final long NONCE_TICKS = 60 * 20;
    private static final int MAX_NS = 8;
    private static final int DEFAULT_TTL = 300;

    /** Providers and their address blocks. */
    private final ProviderLedger providers = new ProviderLedger();

    /** Domains the whole world may hold, and helpers one domain may delegate to (carrier). */
    public int maxDomains = 4096;
    public int delegatesMax = 4;
    /** Whether the server has room for another domain; the disk reserve. */
    public java.util.function.BooleanSupplier space = () -> true;
    /** Server configuration. */
    public final List<String> tlds = new ArrayList<>(List.of("craft", "net", "mc"));
    public boolean allowNewTlds = false;
    public int quotaPerOwner = 8;
    /** Keys cost nothing, so registrations are also limited by the computer and player behind them; -1 no limit. */
    public int quotaPerComputer = 16;
    public int quotaPerPlayer = 32;
    /** How long a registration lasts without renewal, in running-server ticks; 0 means for ever. */
    public long expiryTicks = 90 * DAY_TICKS;
    public long graceTicks = 7 * DAY_TICKS;
    public int maxRecords = 64;
    /** Limit on the stored form of one domain's records, which must fit in a reply and in the world's data. */
    private static final int MAX_RECORD_BYTES = 32 * 1024;
    /** The expiry of a registration made while leases do not end. */
    private static final long NEVER = Long.MAX_VALUE;
    /** What {@code expiresIn} says for such a name, so that it stays a number. */
    private static final long NEVER_SECONDS = 100L * 365 * 24 * 3600;

    private static final String NOBODY = "this computer belongs to no player: hold it, place the "
            + "turtle yourself, or give it a network interface you placed";

    /** Per-connection state: the outstanding nonce. */
    public static final class Session {
        private String nonce;
        private long nonceExpires;
        /** Who is asking, where the server knows: null is not limited. */
        private String computer;
        private String player;
        private boolean nobody;

        public void identify(String computerId, String playerId) {
            computer = computerId;
            player = playerId;
        }

        /** The asker is a computer on radio whose player is not known: it may register nothing. */
        public void nobody() {
            nobody = true;
        }
    }

    private static final class Domain {
        String publicKey;
        /** Who registered it, or null. */
        String computer;
        String player;
        long expires;
        long serial;
        List<Map<String, Object>> records = List.of();
        List<Map<String, Object>> nameServers = List.of();
        /** Helpers the owner allowed to renew or to change records: {pub, renew, records}. */
        List<Map<String, Object>> delegates = List.of();

        boolean delegate(String key, String right) {
            return delegates.stream().anyMatch(d -> d.get("pub").equals(key) && Boolean.TRUE.equals(d.get(right)));
        }
    }

    /** A failed operation. */
    private static final class Refused extends RuntimeException {
        final String code;

        Refused(String code, String message) {
            super(message, null, false, false);
            this.code = code;
        }
    }

    private final TreeMap<String, Domain> domains = new TreeMap<>();

    public ProviderLedger providers() {
        return providers;
    }

    public List<String> domains() {
        return List.copyOf(domains.keySet());
    }

    /** The owner's public key in hex, or null. */
    public String owner(String domain) {
        var found = domains.get(domain);
        return found == null ? null : found.publicKey;
    }

    /** A registration as a screen shows it. {@code secondsLeft} is -1 if it never ends. */
    public record Listing(String name, long secondsLeft, String address, int records, String player,
            boolean delegated) {
    }

    public List<Listing> listings(long now) {
        var out = new ArrayList<Listing>();
        domains.forEach((name, d) -> out.add(new Listing(name,
                never() || d.expires == NEVER ? -1 : Math.max(0, d.expires - now) / 20,
                d.records.stream().filter(r -> r.get("t").equals("A") && r.get("n").equals(name))
                        .map(r -> (String) r.get("a")).findFirst().orElse(""),
                d.records.size(), d.player == null ? "" : d.player, !d.nameServers.isEmpty())));
        return out;
    }

    /** Operator action which can be taken back: running the result restores the domain, unless it was taken since. */
    public java.util.function.BooleanSupplier take(String domain) {
        var removed = domains.remove(domain);
        return removed == null ? null : () -> domains.putIfAbsent(domain, removed) == null;
    }

    private boolean never() {
        return expiryTicks <= 0;
    }

    /** Removes domains whose lease and grace period are over. */
    public void expire(long now) {
        if (never()) return;
        // Names taken while leases did not end get a full one from now.
        for (var domain : domains.values()) {
            if (domain.expires == NEVER) domain.expires = now + expiryTicks;
        }
        domains.values().removeIf(d -> now - graceTicks >= d.expires);
    }

    private long expiry(long now) {
        return never() ? NEVER : now + expiryTicks;
    }

    private void lease(Map<String, Object> reply, long expires, long now) {
        reply.put("expiresIn", never() ? NEVER_SECONDS : Math.max(0, expires - now) / 20);
        // The full length of a lease in seconds (0: never expires), so that a client knows when to renew.
        reply.put("lease", never() ? 0L : expiryTicks / 20);
    }

    /** Operator action. */
    public boolean delete(String domain) {
        return domains.remove(domain) != null;
    }

    // ---- registry protocol ----

    /** Handles one request object. Never throws for any input. */
    public Map<String, Object> handle(Session session, Object request, long now) {
        try {
            if (!(request instanceof Map<?, ?> map)) throw new Refused("invalid", "request must be an object");
            var op = string(map, "op", 32);
            var reply = new LinkedHashMap<String, Object>();
            reply.put("ok", true);
            expire(now);
            switch (op) {
                case "nonce" -> {
                    session.nonce = Crypto.toHex(Crypto.randomBytes(16));
                    session.nonceExpires = now + NONCE_TICKS;
                    reply.put("nonce", session.nonce);
                }
                case "check" -> {
                    var domain = domainName(map);
                    reply.put("domain", domain);
                    reply.put("available", !domains.containsKey(domain));
                }
                case "info" -> {
                    var name = domainName(map);
                    var domain = existing(name);
                    reply.put("domain", name);
                    reply.put("pub", domain.publicKey);
                    lease(reply, domain.expires, now);
                    reply.put("serial", domain.serial);
                    reply.put("records", domain.records);
                    reply.put("ns", domain.nameServers);
                    reply.put("delegates", domain.delegates);
                }
                case "register", "set-records", "set-ns", "set-delegates", "transfer", "renew", "release" ->
                        signed(session, op, map, now, reply);
                case "provider.info" -> {
                    return providers.info(map);
                }
                case "provider.register", "prefix.request", "prefix.release", "provider.retire" -> {
                    return signedProvider(session, op, map, now);
                }
                default -> throw new Refused("invalid", "unknown operation");
            }
            return reply;
        } catch (Refused e) {
            return error(e.code, e.getMessage());
        } catch (NetException e) {
            return error(e.code, e.getMessage());
        } catch (Json.JsonException | IllegalArgumentException e) {
            return error("invalid", "malformed request");
        }
    }

    public static Map<String, Object> error(String code, String message) {
        var reply = new LinkedHashMap<String, Object>();
        reply.put("ok", false);
        reply.put("code", code);
        reply.put("message", message);
        return reply;
    }

    private static String string(Map<?, ?> map, String key, int max) {
        if (map.get(key) instanceof String s && s.length() <= max) return s;
        throw new Refused("invalid", "missing or invalid field: " + key);
    }

    private String domainName(Map<?, ?> map) {
        var domain = string(map, "domain", 253);
        if (!DnsNames.isHostName(domain)) throw new Refused("invalid", "invalid domain name");
        return domain;
    }

    private Domain existing(String name) {
        var domain = domains.get(name);
        if (domain == null) throw new Refused("not_found", "not registered");
        return domain;
    }

    private void signed(Session session, String op, Map<?, ?> request, long now, Map<String, Object> reply) {
        var name = domainName(request);
        var nonce = string(request, "nonce", 64);
        var publicKey = string(request, "pub", 64).toLowerCase(Locale.ROOT);
        var body = string(request, "body", 60_000);
        var signature = string(request, "sig", 128);

        // The nonce is single use: any attempt consumes it.
        var expected = session.nonce;
        session.nonce = null;
        if (expected == null || !expected.equals(nonce) || now >= session.nonceExpires) {
            throw new Refused("expired", "ask for a new nonce");
        }
        var message = ("trunkline-registry-v1\n" + op + "\n" + name + "\n" + nonce + "\n" + body)
                .getBytes(StandardCharsets.UTF_8);
        if (!Crypto.ed25519Verify(Crypto.fromHex(publicKey), message, Crypto.fromHex(signature))) {
            throw new Refused("denied", "bad signature");
        }
        if (!(Json.parse(body, 60_000) instanceof Map<?, ?> content)) throw new Refused("invalid", "body must be an object");

        reply.put("domain", name);
        if (op.equals("register")) {
            register(session, name, publicKey, now);
            lease(reply, expiry(now), now);
            return;
        }
        var domain = existing(name);
        if (!domain.publicKey.equals(publicKey)) {
            // A helper may do what the owner named, and nothing that gives the domain away.
            var right = switch (op) {
                case "renew" -> "renew";
                case "set-records", "set-ns" -> "records";
                default -> "";
            };
            if (!domain.delegate(publicKey, right)) throw new Refused("denied", "not the owner");
        }
        switch (op) {
            case "set-records" -> {
                if (!(content.get("serial") instanceof Long serial)) throw new Refused("invalid", "serial required");
                if (serial <= domain.serial) throw new Refused("invalid", "serial must increase");
                domain.records = records(name, content.get("records"));
                domain.serial = serial;
                reply.put("serial", serial);
            }
            case "set-ns" -> domain.nameServers = nameServers(content.get("ns"));
            case "transfer" -> {
                var next = string(content, "newPub", 64).toLowerCase(Locale.ROOT);
                if (Crypto.fromHex(next).length != 32) throw new Refused("invalid", "invalid key");
                checkQuota(next);
                domain.publicKey = next;
                domain.delegates = List.of();
            }
            case "set-delegates" -> {
                domain.delegates = delegates(content.get("delegates"));
                reply.put("delegates", domain.delegates);
            }
            case "renew" -> {
                domain.expires = expiry(now);
                lease(reply, domain.expires, now);
            }
            case "release" -> domains.remove(name);
            default -> throw new AssertionError(op);
        }
    }

    /** A provider change: signed like a domain change, over {@code subject} in place of the domain. */
    private Map<String, Object> signedProvider(Session session, String op, Map<?, ?> request, long now) {
        var subject = string(request, "subject", 64);
        var nonce = string(request, "nonce", 64);
        var publicKey = string(request, "pub", 64).toLowerCase(Locale.ROOT);
        var body = string(request, "body", 4096);
        var signature = string(request, "sig", 128);
        var expected = session.nonce;
        session.nonce = null;
        if (expected == null || !expected.equals(nonce) || now >= session.nonceExpires) {
            throw new Refused("expired", "ask for a new nonce");
        }
        var message = ("trunkline-provider-v1\n" + op + "\n" + subject + "\n" + nonce + "\n" + body)
                .getBytes(StandardCharsets.UTF_8);
        var key = Crypto.fromHex(publicKey);
        if (!Crypto.ed25519Verify(key, message, Crypto.fromHex(signature))) {
            throw new Refused("denied", "bad signature");
        }
        if (!(Json.parse(body, 4096) instanceof Map<?, ?> content)) throw new Refused("invalid", "body must be an object");
        // A provider is a player's: a computer of nobody has none, and never that of another nobody.
        if (session.computer != null && session.player == null) throw new Refused("denied", NOBODY);
        return providers.change(op, subject, key, content, session.player, now);
    }

    private void checkQuota(String publicKey) {
        // -1 (any negative) is unlimited, 0 allows none.
        if (quotaPerOwner >= 0
                && domains.values().stream().filter(d -> d.publicKey.equals(publicKey)).count() >= quotaPerOwner) {
            throw new Refused("limit", "too many domains for this key");
        }
    }

    private void register(Session session, String name, String publicKey, long now) {
        var labels = name.split("\\.");
        if (labels.length == 1) {
            if (!allowNewTlds) throw new Refused("denied", "new top level domains are disabled");
            if (tlds.contains(name)) throw new Refused("exists", "already taken");
        } else if (labels.length != 2 || !tlds.contains(labels[1]) && !domains.containsKey(labels[1])) {
            throw new Refused("invalid", "register name.tld with a known tld");
        }
        if (domains.containsKey(name)) throw new Refused("exists", "already taken");
        if (session.nobody) throw new Refused("denied", NOBODY);
        checkQuota(publicKey);
        if (session.computer != null && quotaPerComputer >= 0
                && domains.values().stream().filter(d -> session.computer.equals(d.computer)).count() >= quotaPerComputer) {
            throw new Refused("limit", "too many domains registered from this computer");
        }
        if (session.player != null && quotaPerPlayer >= 0
                && domains.values().stream().filter(d -> session.player.equals(d.player)).count() >= quotaPerPlayer) {
            throw new Refused("limit", "too many domains registered by this player's computers");
        }
        if (domains.size() >= maxDomains) throw new Refused("limit", "the registry is full");
        if (!space.getAsBoolean()) throw new Refused("storage_full", "the server is short of disk space");
        var domain = new Domain();
        domain.publicKey = publicKey;
        domain.computer = session.computer;
        domain.player = session.player;
        domain.expires = expiry(now);
        domains.put(name, domain);
    }

    private static long integer(Map<?, ?> map, String key, long min, long max) {
        if (map.get(key) instanceof Long value && value >= min && value <= max) return value;
        throw new Refused("invalid", "invalid " + key);
    }

    private static String within(String zone, Object value) {
        if (value instanceof String name && DnsNames.isRecordName(name)
                && (name.equals(zone) || name.endsWith("." + zone))) {
            return name;
        }
        throw new Refused("invalid", "record name is outside the domain");
    }

    private static String target(Map<?, ?> map, String key) {
        var name = string(map, key, 253);
        if (!DnsNames.isHostName(name)) throw new Refused("invalid", "invalid target name");
        return name;
    }

    private List<Map<String, Object>> records(String zone, Object value) {
        if (!(value instanceof List<?> list)) throw new Refused("invalid", "records must be a list");
        if (list.size() > maxRecords) throw new Refused("limit", "too many records");
        var out = new ArrayList<Map<String, Object>>();
        for (var element : list) {
            if (!(element instanceof Map<?, ?> in)) throw new Refused("invalid", "invalid record");
            var type = string(in, "t", 8);
            var record = new LinkedHashMap<String, Object>();
            record.put("n", within(zone, in.get("n")));
            record.put("t", type);
            long ttl = in.containsKey("ttl") ? integer(in, "ttl", 0, Integer.MAX_VALUE) : DEFAULT_TTL;
            record.put("ttl", Math.clamp(ttl, 5, 86400));
            switch (type) {
                case "A" -> record.put("a", Ip4.parse(string(in, "a", 15)).toString());
                case "CNAME", "NS" -> record.put("d", target(in, "d"));
                case "MX" -> {
                    record.put("p", integer(in, "p", 0, 65535));
                    record.put("d", target(in, "d"));
                }
                case "SRV" -> {
                    record.put("p", integer(in, "p", 0, 65535));
                    record.put("w", integer(in, "w", 0, 65535));
                    record.put("port", integer(in, "port", 1, 65535));
                    record.put("d", target(in, "d"));
                }
                case "TXT" -> record.put("s", string(in, "s", 512));
                default -> throw new Refused("invalid", "unsupported record type");
            }
            out.add(record);
        }
        if (Json.writeBytes(out).length > MAX_RECORD_BYTES) throw new Refused("too_large", "the records are too large");
        return out;
    }

    private static List<Map<String, Object>> nameServers(Object value) {
        if (!(value instanceof List<?> list)) throw new Refused("invalid", "ns must be a list");
        if (list.size() > MAX_NS) throw new Refused("limit", "too many name servers");
        var out = new ArrayList<Map<String, Object>>();
        for (var element : list) {
            if (!(element instanceof Map<?, ?> in)) throw new Refused("invalid", "invalid name server");
            var server = new LinkedHashMap<String, Object>();
            server.put("host", target(in, "host"));
            server.put("a", Ip4.parse(string(in, "a", 15)).toString());
            out.add(server);
        }
        return out;
    }

    private List<Map<String, Object>> delegates(Object value) {
        if (!(value instanceof List<?> list)) throw new Refused("invalid", "delegates must be a list");
        if (list.size() > delegatesMax) throw new Refused("limit", "at most " + delegatesMax + " helpers");
        var out = new ArrayList<Map<String, Object>>();
        var seen = new java.util.HashSet<String>();
        for (var element : list) {
            if (!(element instanceof Map<?, ?> in)) throw new Refused("invalid", "invalid delegate");
            var key = string(in, "pub", 64).toLowerCase(Locale.ROOT);
            if (Crypto.fromHex(key).length != 32) throw new Refused("invalid", "invalid key");
            if (!seen.add(key)) throw new Refused("invalid", "a helper is listed twice");
            var delegate = new LinkedHashMap<String, Object>();
            delegate.put("pub", key);
            delegate.put("renew", Boolean.TRUE.equals(in.get("renew")));
            delegate.put("records", Boolean.TRUE.equals(in.get("records")));
            out.add(delegate);
        }
        return out;
    }

    // ---- DNS ----

    /** Answers a DNS query object; null for input that carries no usable id (it is dropped). */
    public Map<String, Object> answer(Object query, long now) {
        if (!(query instanceof Map<?, ?> map) || !(map.get("id") instanceof Long id)) return null;
        var reply = new LinkedHashMap<String, Object>();
        var answers = new ArrayList<Map<String, Object>>();
        var authority = new ArrayList<Map<String, Object>>();
        var additional = new ArrayList<Map<String, Object>>();
        reply.put("v", 1L);
        reply.put("id", id);
        // The question is echoed, so that clients can match the reply to it.
        if (map.get("q") instanceof String q && q.length() <= 260) reply.put("q", q);
        if (map.get("t") instanceof String t && t.length() <= 16) reply.put("t", t);
        boolean authoritative = true;
        String code = "ok";
        if (!Long.valueOf(1).equals(map.get("v")) || !(map.get("q") instanceof String q) || !(map.get("t") instanceof String type)
                || !DnsNames.isRecordName(q.toLowerCase(Locale.ROOT))
                || !List.of("A", "CNAME", "NS", "MX", "SRV", "TXT", "KEY").contains(type)) {
            code = "format";
        } else {
            var name = q.toLowerCase(Locale.ROOT);
            expire(now);
            var zone = zoneOf(name, now);
            if (type.equals("KEY")) {
                // The owner key of a registered domain, for checking callers (commerce.md 7). Public anyway.
                if (name.equals(zone)) answers.add(record(zone, "KEY", DEFAULT_TTL, "key", domains.get(zone).publicKey));
                else code = "nxdomain";
            } else if (zone == null) {
                // The root itself knows its top level domains.
                if (!tlds.contains(name)) code = "nxdomain";
            } else {
                var domain = domains.get(zone);
                if (!domain.nameServers.isEmpty()) {
                    authoritative = false;
                    for (var server : domain.nameServers) {
                        authority.add(record(zone, "NS", DEFAULT_TTL, "d", server.get("host")));
                        additional.add(record((String) server.get("host"), "A", DEFAULT_TTL, "a", server.get("a")));
                    }
                } else {
                    code = resolve(domain, zone, name, type, answers);
                }
            }
        }
        reply.put("rc", code);
        reply.put("aa", authoritative);
        reply.put("an", answers);
        reply.put("ns", authority);
        reply.put("ar", additional);
        return reply;
    }

    private static Map<String, Object> record(String name, String type, long ttl, String key, Object value) {
        var out = new LinkedHashMap<String, Object>();
        out.put("n", name);
        out.put("t", type);
        out.put("ttl", ttl);
        out.put(key, value);
        return out;
    }

    /** The longest registered domain that is a suffix of the name and whose lease is current. */
    private String zoneOf(String name, long now) {
        for (var suffix = name; ; suffix = suffix.substring(suffix.indexOf('.') + 1)) {
            var domain = domains.get(suffix);
            if (domain != null && (never() || now < domain.expires)) return suffix;
            if (suffix.indexOf('.') < 0) return null;
        }
    }

    private String resolve(Domain domain, String zone, String name, String type, List<Map<String, Object>> answers) {
        var current = name;
        for (int depth = 0; depth < 8; depth++) {
            var at = named(domain, current);
            if (at.isEmpty()) {
                // The zone apex exists even without records; an alias may leave the zone.
                return depth > 0 || current.equals(zone) || hasBelow(domain, current) ? "ok" : "nxdomain";
            }
            Map<String, Object> alias = null;
            boolean found = false;
            for (var record : at) {
                var copy = new LinkedHashMap<>(record);
                copy.put("n", current);
                if (record.get("t").equals(type)) {
                    answers.add(copy);
                    found = true;
                } else if (record.get("t").equals("CNAME")) {
                    alias = copy;
                }
            }
            if (found || alias == null) return "ok";
            answers.add(alias);
            current = (String) alias.get("d");
            if (!current.equals(zone) && !current.endsWith("." + zone)) return "ok";
        }
        return "servfail";
    }

    private static List<Map<String, Object>> named(Domain domain, String name) {
        var exact = domain.records.stream().filter(r -> r.get("n").equals(name)).toList();
        if (!exact.isEmpty() || hasBelow(domain, name)) return exact;
        for (int dot = name.indexOf('.'); dot >= 0; dot = name.indexOf('.', dot + 1)) {
            var wildcard = "*" + name.substring(dot);
            var matches = domain.records.stream().filter(r -> r.get("n").equals(wildcard)).toList();
            if (!matches.isEmpty()) return matches;
        }
        return List.of();
    }

    private static boolean hasBelow(Domain domain, String name) {
        var suffix = "." + name;
        return domain.records.stream().anyMatch(r -> ((String) r.get("n")).endsWith(suffix));
    }

    // ---- persistence ----

    public Tree save() {
        var list = new ArrayList<Tree>();
        domains.forEach((name, d) -> {
            var tree = new Tree().put("name", name).put("pub", d.publicKey).put("expires", d.expires)
                    .put("serial", d.serial).put("records", Json.write(d.records)).put("ns", Json.write(d.nameServers));
            if (d.computer != null) tree.put("computer", d.computer);
            if (d.player != null) tree.put("player", d.player);
            if (!d.delegates.isEmpty()) tree.put("delegates", Json.write(d.delegates));
            list.add(tree);
        });
        return new Tree().put("domains", list).put("providers", providers.save());
    }

    @SuppressWarnings("unchecked")
    public void load(Tree tree) {
        domains.clear();
        providers.load(tree.has("providers") ? tree.getTree("providers") : new Tree());
        for (var entry : tree.getTrees("domains")) {
            var domain = new Domain();
            domain.publicKey = entry.getString("pub");
            domain.expires = entry.getLong("expires");
            if (entry.has("computer")) domain.computer = entry.getString("computer");
            if (entry.has("player")) domain.player = entry.getString("player");
            domain.serial = entry.getLong("serial");
            domain.records = (List<Map<String, Object>>) Json.parse(entry.getString("records"), 1 << 20);
            domain.nameServers = (List<Map<String, Object>>) Json.parse(entry.getString("ns"), 1 << 16);
            if (entry.has("delegates")) {
                domain.delegates = (List<Map<String, Object>>) Json.parse(entry.getString("delegates"), 1 << 14);
            }
            domains.put(entry.getString("name"), domain);
        }
    }
}
