package dev.trunkline.mod.cell.web;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.secure.Signed;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Who vouches for the secure sites a phone visits (docs/protocols/secure.md): fetches a site's
 * endorsements, checks each against the authority's owner key and its list of revoked ids, and remembers the
 * answer for ten minutes. Whether an authority is trusted is the phone owner's choice, applied by the caller.
 * Server thread only.
 */
public final class Endorsements {
    static final int MAX_TOKENS = 4;
    private static final int MAX_HOSTS = 16;
    private static final long KEEP_MILLIS = 600_000;
    private static final int TIMEOUT_TICKS = 200;
    private static final int MAX_BYTES = 24 * 1024;

    /** {@code authority} vouches that this site belongs to {@code name}. */
    public record Voucher(String authority, String name, String note) {
    }

    private record Known(List<Voucher> vouchers, long expires) {
    }

    private record Token(String text, String issuer) {
    }

    private final Random random;
    private final OwnerKeys keys;
    private final Map<String, Known> known = new LinkedHashMap<>();

    private HostStack stack;
    private String site;
    private WebFetch fetch;
    private long deadline;
    private final ArrayDeque<Token> waiting = new ArrayDeque<>();
    private Token checking;
    private final List<Voucher> found = new ArrayList<>();

    public Endorsements(Random random, OwnerKeys keys) {
        this.random = random;
        this.keys = keys;
    }

    /** What is known about a host; empty until it has been looked up. */
    public List<Voucher> of(String host) {
        var entry = known.get(host);
        return entry == null ? List.of() : entry.vouchers;
    }

    /** Whether {@link #want} would start a fetch: the host is neither known nor being looked up. */
    public boolean needs(String host) {
        var entry = known.get(host);
        return (entry == null || System.currentTimeMillis() >= entry.expires) && !host.equals(site);
    }

    /** Looks a host up unless that is known or under way. */
    public void want(HostStack stack, String host, long now) {
        if (!needs(host)) return;
        cancel();
        this.stack = stack;
        this.site = host;
        this.deadline = now + TIMEOUT_TICKS;
        fetch = get("https://" + host + "/.well-known/trunkline-endorsements");
    }

    private WebFetch get(String url) {
        return new WebFetch(stack, WebUrl.parse(url), "GET", null, null, null, MAX_BYTES, random, keys);
    }

    public void cancel() {
        if (fetch != null) fetch.close();
        fetch = null;
        site = null;
        checking = null;
        waiting.clear();
        found.clear();
    }

    /** True once, when a look-up has finished. */
    public boolean tick(long now) {
        if (site == null) return false;
        if (now >= deadline) return finish();
        fetch.tick(now);
        if (!fetch.done()) return false;
        var response = fetch.response();
        if (checking == null) {
            if (response != null && response.status() == 200) read(response.body());
        } else {
            check(response);
        }
        checking = waiting.poll();
        if (checking == null) return finish();
        // Asking the authority also brings its owner key into the cache.
        fetch = get("https://" + checking.issuer + "/revoked");
        return false;
    }

    private void read(byte[] body) {
        try {
            if (!(Json.parse(body, MAX_BYTES) instanceof List<?> list)) return;
            for (var entry : list) {
                if (waiting.size() < MAX_TOKENS && entry instanceof String text && text.length() <= Signed.MAX_TOKEN) {
                    try {
                        waiting.add(new Token(text, Signed.issuer(text)));
                    } catch (NetException e) {
                        // Not a statement: skipped.
                    }
                }
            }
        } catch (Json.JsonException | NumberFormatException e) {
            // Not a list: the site has no endorsements.
        }
    }

    private void check(WebFetch.Response revoked) {
        var domain = OwnerKeys.domain(checking.issuer);
        var siteDomain = OwnerKeys.domain(site);
        long time = System.currentTimeMillis();
        var authorityKey = domain == null ? null : keys.get(domain, time);
        var siteKey = siteDomain == null ? null : keys.get(siteDomain, time);
        if (authorityKey == null || siteKey == null) return;
        try {
            var verified = Signed.verify(checking.text, Signed.ENDORSE, authorityKey, time);
            var payload = verified.payload();
            if (!siteDomain.equals(payload.get("domain")) || !(payload.get("name") instanceof String name)
                    || !(payload.get("pub") instanceof String pub) || !pub.equalsIgnoreCase(Crypto.toHex(siteKey))) {
                return;
            }
            name = clean(name, 48);
            // An authority which cannot say what it has revoked vouches for nobody.
            if (name.isEmpty() || revoked == null || revoked.status() != 200
                    || revoked(revoked, payload, checking.text)) return;
            var note = payload.get("note") instanceof String text ? clean(text, 100) : "";
            found.add(new Voucher(verified.issuer(), name, note));
        } catch (NetException e) {
            // A statement which does not check out says nothing.
        }
    }

    private static String clean(String text, int max) {
        var out = text.replaceAll("(?s)\u00A7.?|\\p{Cntrl}", "").strip();
        return out.length() > max ? out.substring(0, max) : out;
    }

    private static boolean revoked(WebFetch.Response response, Map<String, Object> payload, String token) {
        Object value;
        try {
            value = Json.parse(response.body(), MAX_BYTES);
        } catch (Json.JsonException | NumberFormatException e) {
            return false;
        }
        if (value instanceof Map<?, ?> map) value = map.get("revoked");
        if (!(value instanceof List<?> list)) return false;
        var hash = Crypto.toHex(Crypto.sha256(token.getBytes(StandardCharsets.UTF_8)));
        return list.contains(hash) || payload.get("id") != null && list.contains(payload.get("id"))
                || list.contains(payload.get("domain"));
    }

    private boolean finish() {
        known.remove(site);
        known.put(site, new Known(List.copyOf(found), System.currentTimeMillis() + KEEP_MILLIS));
        while (known.size() > MAX_HOSTS) known.remove(known.keySet().iterator().next());
        cancel();
        return true;
    }
}
