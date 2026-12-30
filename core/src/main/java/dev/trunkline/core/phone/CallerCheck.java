package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.secure.SiteCert;
import dev.trunkline.core.secure.Signed;
import dev.trunkline.core.security.Crypto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Checks who a call or text really comes from (docs/protocols/secure.md): a token signed by the
 * exchange of the domain in {@code from}, against that domain's owner key from the registry. The key is asked
 * for in one datagram (query type KEY) from the anycast registry, whose address cannot be forged, and kept for
 * five minutes. A check never takes longer than 2 s; any failure means unverified. The signature work runs off
 * the engine lock.
 */
final class CallerCheck {
    static final int TIMEOUT_TICKS = 40;
    private static final int RESEND_TICKS = 10;
    private static final int CACHE_TICKS = 6000;
    static final int MAX_PENDING = 8;
    private static final int CACHE = 32;

    private record Key(byte[] key, long expires) {
    }

    private static final class Pending {
        String token;
        String purpose;
        String domain;
        Predicate<Map<String, Object>> expected;
        Consumer<Boolean> done;
        long id;
        long deadline;
        long resendAt;
        /** The key came from the cache: if it does not fit, the domain may have changed hands. */
        boolean cached;
        boolean checking;
        boolean finished;
    }

    private final PhoneTransport transport;
    private final List<Pending> pending = new ArrayList<>();
    private final LinkedHashMap<String, Key> keys = new LinkedHashMap<>();

    CallerCheck(PhoneTransport transport) {
        this.transport = transport;
    }

    boolean full() {
        return pending.size() >= MAX_PENDING;
    }

    void clear() {
        pending.clear();
        keys.clear();
    }

    /**
     * Calls {@code done} exactly once (unless the phone goes away), at once when the token cannot possibly speak
     * for {@code from}. {@code expected} looks at the signed payload.
     */
    void check(String token, String purpose, String from, Predicate<Map<String, Object>> expected,
            Consumer<Boolean> done) {
        var identity = PhoneNames.parse(from);
        String domain = null;
        if (token != null && identity != null && identity.domain() != null && !full()) {
            try {
                // Only the domain named in `from` may speak for it.
                if (Signed.issuer(token).equals(identity.domain())) {
                    domain = SiteCert.registeredDomain(identity.domain());
                }
            } catch (NetException e) {
                domain = null;
            }
        }
        if (domain == null) {
            done.accept(false);
            return;
        }
        var check = new Pending();
        check.token = token;
        check.purpose = purpose;
        check.domain = domain;
        check.expected = expected;
        check.done = done;
        check.deadline = transport.now() + TIMEOUT_TICKS;
        pending.add(check);
        var known = keys.get(domain);
        if (known != null && transport.now() < known.expires) {
            check.cached = true;
            verify(check, known.key);
        } else {
            ask(check);
        }
    }

    private void ask(Pending check) {
        check.cached = false;
        check.checking = false;
        check.id = 1 + (transport.random().nextInt() >>> 1);
        send(check);
    }

    private void send(Pending check) {
        check.resendAt = transport.now() + RESEND_TICKS;
        transport.sendDns(Ip4.REGISTRY, Json.writeBytes(Map.of("v", 1L, "id", check.id, "q", check.domain,
                "t", "KEY", "rd", false)));
    }

    private void finish(Pending check, boolean verified) {
        if (check.finished) return;
        check.finished = true;
        pending.remove(check);
        check.done.accept(verified);
    }

    private void verify(Pending check, byte[] owner) {
        check.checking = true;
        long now = transport.epochMillis();
        var token = check.token;
        var purpose = check.purpose;
        var expected = check.expected;
        transport.offLock(() -> {
            try {
                return expected.test(Signed.verify(token, purpose, owner, now).payload());
            } catch (NetException e) {
                return false;
            }
        }, verified -> {
            if (check.finished || !pending.contains(check)) return;
            if (!verified && check.cached) {
                keys.remove(check.domain);
                ask(check);
            } else {
                finish(check, verified);
            }
        });
    }

    void receive(Ip4 from, int port, byte[] data) {
        if (port != 53 || !from.equals(Ip4.REGISTRY)) return;
        Object value;
        try {
            value = Json.parse(data, PhoneWire.MAX_BYTES);
        } catch (Json.JsonException | NumberFormatException e) {
            return;
        }
        if (!(value instanceof Map<?, ?> reply) || !"KEY".equals(reply.get("t"))) return;
        for (var check : new ArrayList<>(pending)) {
            if (check.checking || !Long.valueOf(check.id).equals(reply.get("id"))
                    || !check.domain.equals(reply.get("q"))) {
                continue;
            }
            byte[] key = null;
            if ("ok".equals(reply.get("rc")) && reply.get("an") instanceof List<?> answers && !answers.isEmpty()
                    && answers.get(0) instanceof Map<?, ?> record && record.get("key") instanceof String hex
                    && hex.matches("[0-9a-f]{64}")) {
                key = Crypto.fromHex(hex);
            }
            if (key == null) {
                finish(check, false);
                return;
            }
            keys.remove(check.domain);
            if (keys.size() >= CACHE) keys.remove(keys.keySet().iterator().next());
            keys.put(check.domain, new Key(key, transport.now() + CACHE_TICKS));
            verify(check, key);
            return;
        }
    }

    void tick() {
        long now = transport.now();
        if (pending.isEmpty()) return;
        for (var check : new ArrayList<>(pending)) {
            if (now >= check.deadline) finish(check, false);
            else if (!check.checking && now >= check.resendAt) send(check);
        }
    }
}
