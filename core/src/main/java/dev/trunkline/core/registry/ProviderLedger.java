package dev.trunkline.core.registry;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * The world's providers: their numbers (ASN) and public address blocks out of 20.0.0.0/8. Signatures and nonces
 * are checked by {@link RootRegistry} before a change gets here. Times are engine ticks. Guarded by the engine
 * lock.
 */
public final class ProviderLedger {
    public static final Cidr PUBLIC = Cidr.parse("20.0.0.0/8");
    public static final long FIRST_ASN = 64512;
    public static final int PROVIDERS_PER_PLAYER = 3;
    public static final int ADDRESSES_PER_PLAYER = 1024;
    public static final int MAX_PROVIDERS = 256;
    private static final long GRACE_TICKS = 24L * 3600 * 20;
    private static final int MAX_CREDITS = 1024;
    private static final int MAX_PLAYERS = 4096;
    private static final int MAX_ANSWERS = 4096;
    private static final int MAX_ANSWERS_PER_KEY = 64;

    /** {@code player} is who owns the computer it was registered from ("" unknown). */
    public record Provider(long asn, String name, byte[] key, String player, List<Cidr> prefixes, long revision,
            boolean retired) {
    }

    /** A released block, kept from others until a tick. */
    private record Held(Cidr prefix, long until) {
    }

    private record Answer(String key, String hash, String reply) {
    }

    /** Prefixes in use inside the world's networks, which are never given out. Set by the engine. */
    public Supplier<List<Cidr>> claimed = List::of;

    private final TreeMap<Long, Provider> providers = new TreeMap<>();
    /** Providers that have had their first block, which is free. */
    private final java.util.Set<Long> started = new java.util.TreeSet<>();
    private final List<Held> held = new ArrayList<>();
    private final Map<String, Integer> credits = new TreeMap<>();
    /** Key and request id to what was answered, oldest first. */
    private final LinkedHashMap<String, Answer> answers = new LinkedHashMap<>();
    private long nextAsn = FIRST_ASN;

    public Provider owner(Ip4 address) {
        if (address == null) return null;
        for (var p : providers.values()) {
            for (var prefix : p.prefixes()) {
                if (prefix.contains(address)) return p;
            }
        }
        return null;
    }

    public Provider byAsn(long asn) {
        return providers.get(asn);
    }

    /** Whether the whole prefix belongs to that provider. */
    public boolean mayAnnounce(long asn, Cidr prefix) {
        var p = providers.get(asn);
        return p != null && !p.retired() && p.prefixes().stream().anyMatch(own -> own.contains(prefix));
    }

    /** Whether a router of {@code player} may use this public prefix on a port. */
    public boolean mayUse(String player, Cidr prefix) {
        var p = owner(prefix.address());
        return p != null && p.player().equals(player == null ? "" : player) && mayAnnounce(p.asn(), prefix);
    }

    public List<Provider> providers() {
        return List.copyOf(providers.values());
    }

    public int credits(String player) {
        return credits.getOrDefault(player == null ? "" : player, 0);
    }

    /** One block is 32 addresses. Called by the game when a player pays. */
    public void addCredit(String player, int blocks) {
        var who = player == null ? "" : player;
        if (blocks < 1 || who.length() > 64) throw new NetException("invalid", "invalid credit");
        int now = credits.getOrDefault(who, 0);
        if (blocks > MAX_CREDITS - now || !credits.containsKey(who) && credits.size() >= MAX_PLAYERS) {
            throw new NetException("limit", "no more address credit can be saved up");
        }
        credits.put(who, now + blocks);
    }

    // ---- protocol ----

    /** {@code provider.info}, unsigned: by {@code asn}, {@code name} or {@code prefix}. */
    Map<String, Object> info(Map<?, ?> request) {
        Provider found = null;
        if (request.get("asn") instanceof Long asn) {
            found = providers.get(asn);
        } else if (request.get("asn") instanceof String text) {
            found = providers.get(asn(text));
        } else if (request.get("name") instanceof String name && name.length() <= 64) {
            found = byName(name);
        } else if (request.get("prefix") instanceof String text && text.length() <= 18) {
            var prefix = text.indexOf('/') < 0 ? new Cidr(Ip4.parse(text), 32) : Cidr.parse(text);
            found = owner(prefix.address());
        } else {
            throw new NetException("invalid", "give an asn, a name or a prefix");
        }
        if (found == null) throw new NetException("not_found", "no such provider");
        return reply(found);
    }

    /** A signed change. {@code publicKey} has signed {@code body}. */
    Map<String, Object> change(String op, String subject, byte[] publicKey, Map<?, ?> body, String player, long now) {
        if (!(body.get("id") instanceof String id) || !id.matches("[0-9a-fA-F]{16}")) {
            throw new NetException("invalid", "id must be 16 hex characters");
        }
        var who = player == null ? "" : player;
        var keyHex = Crypto.toHex(publicKey);
        var replay = keyHex + "|" + id;
        var hash = Crypto.toHex(Crypto.sha256(
                (op + "\n" + subject + "\n" + Json.write(sorted(body))).getBytes(StandardCharsets.UTF_8)));
        var before = answers.get(replay);
        if (before != null) {
            if (!before.hash().equals(hash)) {
                throw new NetException("conflict", "that id was used for something else");
            }
            @SuppressWarnings("unchecked")
            var reply = (Map<String, Object>) Json.parse(before.reply(), 1 << 16);
            return reply;
        }
        held.removeIf(h -> now >= h.until());
        var reply = switch (op) {
            case "provider.register" -> register(subject, publicKey, body, who);
            case "prefix.request" -> request(own(subject, publicKey, who), body, who);
            case "prefix.release" -> release(own(subject, publicKey, who), body, now);
            case "provider.retire" -> retire(own(subject, publicKey, who), now);
            default -> throw new NetException("invalid", "unknown operation");
        };
        reply.put("player", who);
        reply.put("credits", (long) credits(who));
        answers.put(replay, new Answer(keyHex, hash, Json.write(reply)));
        forgetAnswers(keyHex);
        return reply;
    }

    private Map<String, Object> register(String name, byte[] publicKey, Map<?, ?> body, String player) {
        if (!name.equals(body.get("name"))) throw new NetException("invalid", "name and subject differ");
        if (name.isBlank() || name.length() > 64 || name.chars().anyMatch(c -> c < 32 || c == 127)) {
            throw new NetException("invalid", "a provider name is 1 to 64 characters");
        }
        var same = byName(name);
        if (same != null) {
            // The owner asking again, with a new id, finds the provider.
            if (Crypto.equals(same.key(), publicKey) && same.player().equals(player)) return reply(same);
            throw new NetException("exists", "that name is taken");
        }
        if (providers.values().stream().filter(p -> !p.retired() && p.player().equals(player)).count()
                >= PROVIDERS_PER_PLAYER) {
            throw new NetException("limit", "at most " + PROVIDERS_PER_PLAYER + " providers for one player");
        }
        if (providers.size() >= MAX_PROVIDERS) {
            var gone = providers.values().stream().filter(Provider::retired).findFirst().orElse(null);
            if (gone == null) throw new NetException("limit", "the provider ledger is full");
            providers.remove(gone.asn());
            started.remove(gone.asn());
        }
        var provider = new Provider(nextAsn++, name, publicKey.clone(), player, List.of(), 1, false);
        providers.put(provider.asn(), provider);
        return reply(provider);
    }

    private Map<String, Object> request(Provider p, Map<?, ?> body, String player) {
        if (!(body.get("length") instanceof Long length) || length < 24 || length > 27) {
            throw new NetException("invalid", "length is 24 to 27");
        }
        int size = 1 << (32 - length.intValue());
        long used = providers.values().stream().filter(o -> o.player().equals(player))
                .flatMap(o -> o.prefixes().stream()).mapToLong(c -> 1L << (32 - c.prefix())).sum();
        if (used + size > ADDRESSES_PER_PLAYER) {
            throw new NetException("limit", "at most " + ADDRESSES_PER_PLAYER + " addresses for one player");
        }
        int cost = size / 32 - (started.contains(p.asn()) ? 0 : 1);
        if (credits(player) < cost) {
            throw new NetException("no_credit", "this block needs " + cost + " address credit, you have "
                    + credits(player));
        }
        var block = free(length.intValue());
        if (block == null) throw new NetException("limit", "no free block of that size");
        if (cost > 0) credits.put(player, credits(player) - cost);
        started.add(p.asn());
        var prefixes = new ArrayList<>(p.prefixes());
        prefixes.add(block);
        var next = new Provider(p.asn(), p.name(), p.key(), p.player(), List.copyOf(prefixes), p.revision() + 1, false);
        providers.put(p.asn(), next);
        var reply = reply(next);
        reply.put("prefix", block.toString());
        return reply;
    }

    private Map<String, Object> release(Provider p, Map<?, ?> body, long now) {
        if (!(body.get("prefix") instanceof String text) || text.length() > 18) {
            throw new NetException("invalid", "give the prefix to release");
        }
        var prefix = Cidr.parse(text).canonical();
        var prefixes = new ArrayList<>(p.prefixes());
        if (!prefixes.remove(prefix)) throw new NetException("not_found", "that block is not yours");
        held.add(new Held(prefix, now + GRACE_TICKS));
        var next = new Provider(p.asn(), p.name(), p.key(), p.player(), List.copyOf(prefixes), p.revision() + 1, false);
        providers.put(p.asn(), next);
        return reply(next);
    }

    private Map<String, Object> retire(Provider p, long now) {
        for (var prefix : p.prefixes()) held.add(new Held(prefix, now + GRACE_TICKS));
        var next = new Provider(p.asn(), p.name(), p.key(), p.player(), List.of(), p.revision() + 1, true);
        providers.put(p.asn(), next);
        return reply(next);
    }

    private Provider own(String subject, byte[] publicKey, String player) {
        var p = providers.get(asn(subject));
        if (p == null) throw new NetException("not_found", "no such provider");
        if (!Crypto.equals(p.key(), publicKey)) throw new NetException("denied", "not the provider's key");
        if (!p.player().equals(player)) throw new NetException("denied", "use a computer of the provider's owner");
        if (p.retired()) throw new NetException("retired", "this provider has retired");
        return p;
    }

    private static long asn(String text) {
        if (!text.matches("[1-9][0-9]{0,9}")) throw new NetException("invalid", "not an asn");
        return Long.parseLong(text);
    }

    private Provider byName(String name) {
        return providers.values().stream().filter(p -> !p.retired() && p.name().equalsIgnoreCase(name)).findFirst()
                .orElse(null);
    }

    /** The first aligned block of this length that overlaps nothing, or null. */
    private Cidr free(int length) {
        var taken = new ArrayList<Cidr>(claimed.get());
        providers.values().forEach(p -> taken.addAll(p.prefixes()));
        held.forEach(h -> taken.add(h.prefix()));
        long size = 1L << (32 - length);
        long start = Integer.toUnsignedLong(PUBLIC.address().value());
        long end = start + (1L << 24);
        long at = start;
        while (at < end) {
            var candidate = new Cidr(new Ip4((int) at), length);
            var blocker = taken.stream().filter(candidate::overlaps).findFirst().orElse(null);
            if (blocker == null) return candidate;
            long after = Integer.toUnsignedLong(blocker.broadcast().value()) + 1;
            at = Math.max(at + size, (after + size - 1) / size * size);
        }
        return null;
    }

    private static Map<String, Object> reply(Provider p) {
        var reply = new LinkedHashMap<String, Object>();
        reply.put("ok", true);
        reply.put("asn", p.asn());
        reply.put("name", p.name());
        reply.put("prefixes", p.prefixes().stream().map(Cidr::toString).toList());
        reply.put("revision", p.revision());
        reply.put("retired", p.retired());
        return reply;
    }

    private static Object sorted(Object value) {
        if (value instanceof Map<?, ?> map) {
            var out = new TreeMap<String, Object>();
            map.forEach((k, v) -> out.put(String.valueOf(k), sorted(v)));
            return out;
        }
        if (value instanceof List<?> list) return list.stream().map(ProviderLedger::sorted).toList();
        return value;
    }

    private void forgetAnswers(String key) {
        if (answers.values().stream().filter(a -> a.key().equals(key)).count() > MAX_ANSWERS_PER_KEY) {
            for (var it = answers.values().iterator(); it.hasNext();) {
                if (it.next().key().equals(key)) {
                    it.remove();
                    break;
                }
            }
        }
        while (answers.size() > MAX_ANSWERS) answers.remove(answers.keySet().iterator().next());
    }

    // ---- persistence ----

    public Tree save() {
        var list = new ArrayList<Tree>();
        for (var p : providers.values()) {
            list.add(new Tree().put("asn", p.asn()).put("name", p.name()).put("key", p.key().clone())
                    .put("player", p.player()).put("prefixes", p.prefixes().stream().map(Cidr::toString).toList())
                    .put("revision", p.revision()).put("retired", p.retired() ? 1 : 0)
                    .put("started", started.contains(p.asn()) ? 1 : 0));
        }
        var holds = new ArrayList<Tree>();
        held.forEach(h -> holds.add(new Tree().put("prefix", h.prefix().toString()).put("until", h.until())));
        var accounts = new ArrayList<Tree>();
        credits.forEach((player, n) -> accounts.add(new Tree().put("player", player).put("credits", n.longValue())));
        var kept = new ArrayList<Tree>();
        answers.forEach((id, a) -> kept.add(
                new Tree().put("id", id).put("key", a.key()).put("hash", a.hash()).put("reply", a.reply())));
        return new Tree().put("nextAsn", nextAsn).put("providers", list).put("held", holds).put("credits", accounts)
                .put("answers", kept);
    }

    public void load(Tree tree) {
        providers.clear();
        started.clear();
        held.clear();
        credits.clear();
        answers.clear();
        nextAsn = tree.has("nextAsn") ? Math.max(FIRST_ASN, tree.getLong("nextAsn")) : FIRST_ASN;
        if (tree.has("providers")) {
            for (var t : tree.getTrees("providers")) {
                var p = new Provider(t.getLong("asn"), t.getString("name"), t.getBytes("key").clone(),
                        t.getString("player"), t.getStrings("prefixes").stream().map(Cidr::parse).toList(),
                        t.getLong("revision"), t.getLong("retired") != 0);
                providers.put(p.asn(), p);
                if (t.has("started") && t.getLong("started") != 0) started.add(p.asn());
                nextAsn = Math.max(nextAsn, p.asn() + 1);
            }
        }
        if (tree.has("held")) {
            for (var t : tree.getTrees("held")) {
                held.add(new Held(Cidr.parse(t.getString("prefix")), t.getLong("until")));
            }
        }
        if (tree.has("credits")) {
            for (var t : tree.getTrees("credits")) credits.put(t.getString("player"), t.getInt("credits"));
        }
        if (tree.has("answers")) {
            for (var t : tree.getTrees("answers")) {
                answers.put(t.getString("id"),
                        new Answer(t.getString("key"), t.getString("hash"), t.getString("reply")));
            }
        }
    }
}
