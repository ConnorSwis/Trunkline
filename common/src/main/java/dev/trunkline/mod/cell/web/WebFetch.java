package dev.trunkline.mod.cell.web;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.InterfaceInfo;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.registry.DnsNames;
import dev.trunkline.core.registry.RegistryService;
import dev.trunkline.core.security.Crypto;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One HTTP exchange from a host of the in-game network: look the name up, connect, send, read, close. It only
 * ever uses the {@link HostStack} given to it, so it cannot reach anything outside the game. Driven by
 * {@link #tick} on one thread; never blocks.
 */
public final class WebFetch {
    static final int MAX_HEADER = 16 * 1024;
    private static final int RESOLVE_RETRY = 20;
    private static final int RESOLVE_ATTEMPTS = 3;
    private static final int MAX_CNAMES = 8;
    /** How long a page waits for the address of a network which was only just joined. */
    private static final int ADDRESS_WAIT = 100;

    public record Response(int status, Map<String, String> headers, List<String> cookies, byte[] body) {
    }

    /** Handshakes and certificate checks never run on the server thread. */
    private static final ExecutorService HANDSHAKES = Executors.newFixedThreadPool(2, task -> {
        var thread = new Thread(task, "trunkline-phone-tls");
        thread.setDaemon(true);
        return thread;
    });

    /** Set when finished: exactly one of the two. */
    Response response;
    String error;

    private final HostStack host;
    private final WebUrl url;
    private final int maxBody;
    private byte[] request;
    /** Where a header line can still be added: just before the blank line. */
    private final int headEnd;
    private java.util.function.Function<String, String> proven;
    private final Random random;
    private final ByteArrayOutputStream received = new ByteArrayOutputStream();

    private int dns = -1;
    private String name;
    private int cnames;
    /** The name servers a referral sent the question to, else null and the interface's own are asked. */
    private DnsNames.Referral referral;
    private int attempts;
    private long retryAt;
    private long addressBy;
    private long queryId;
    private Ip4 server;
    private int stream = -1;
    private int sent;
    private int headerEnd = -1;
    private int status;
    private long length = -1;
    private Map<String, String> headers;
    private List<String> cookies;
    private final OwnerKeys keys;
    private final String domain;
    private int registry = -1;
    private boolean asked;
    private final ByteArrayOutputStream registryReply = new ByteArrayOutputStream();
    private byte[] owner;
    private boolean cachedOwner;
    private boolean refetched;
    private CompletableFuture<Void> handshake;

    WebFetch(HostStack host, WebUrl url, String method, byte[] body, String cookie, int maxBody, Random random,
            OwnerKeys keys) {
        this(host, url, method, body, "application/x-www-form-urlencoded", cookie, maxBody, random, keys);
    }

    public WebFetch(HostStack host, WebUrl url, String method, byte[] body, String contentType, String cookie,
            int maxBody, Random random, OwnerKeys keys) {
        this.host = host;
        this.keys = keys;
        this.domain = url.secure() ? OwnerKeys.domain(url.host()) : null;
        this.url = url;
        this.maxBody = maxBody;
        this.random = random;
        var head = new StringBuilder().append(method).append(' ').append(url.path());
        if (url.query() != null) head.append('?').append(url.query());
        head.append(" HTTP/1.1\r\nHost: ").append(url.host());
        if (url.port() != (url.secure() ? 443 : 80)) head.append(':').append(url.port());
        head.append("\r\nConnection: close\r\n");
        if (cookie != null) head.append("Cookie: ").append(cookie).append("\r\n");
        if (body != null) {
            head.append("Content-Type: ").append(contentType).append("\r\nContent-Length: ").append(body.length)
                    .append("\r\n");
        }
        var bytes = head.append("\r\n").toString().getBytes(StandardCharsets.UTF_8);
        this.headEnd = bytes.length - 2;
        if (body != null) {
            var all = java.util.Arrays.copyOf(bytes, bytes.length + body.length);
            System.arraycopy(body, 0, all, bytes.length, body.length);
            bytes = all;
        }
        this.request = bytes;
        this.name = url.host();
    }

    /**
     * For a secure URL: asked once, when the certificate has proven the owner key and before anything is sent, with
     * the SHA-256 of that key. It returns the {@code Cookie} header to add, or null, and may refuse the exchange
     * with a {@link NetException}. Set before the first {@link #tick}.
     */
    void onProven(java.util.function.Function<String, String> handler) {
        this.proven = handler;
    }

    /** SHA-256 of the owner key of a secure exchange, or null. */
    String ownerHash() {
        return owner == null ? null : Crypto.toHex(Crypto.sha256(owner));
    }

    private void addCookie() {
        var handler = proven;
        proven = null;
        var cookie = handler.apply(ownerHash());
        if (cookie == null) return;
        var line = ("Cookie: " + cookie + "\r\n").getBytes(StandardCharsets.UTF_8);
        var all = new byte[request.length + line.length];
        System.arraycopy(request, 0, all, 0, headEnd);
        System.arraycopy(line, 0, all, headEnd, line.length);
        System.arraycopy(request, headEnd, all, headEnd + line.length, request.length - headEnd);
        request = all;
    }

    public boolean done() {
        return response != null || error != null;
    }

    public Response response() {
        return response;
    }

    public String error() {
        return error;
    }

    public void tick(long now) {
        if (done()) return;
        try {
            if (url.secure() && domain == null) {
                // There is no such thing as a certificate for a bare address.
                fail("untrusted");
                return;
            }
            if (server == null && !resolve(now)) return;
            if (url.secure() && owner == null && !ownerKey()) return;
            if (stream < 0) stream = host.connect(server, url.port());
            if (url.secure() && !secured()) return;
            if (url.secure() && proven != null) addCookie();
            exchange();
        } catch (NetException e) {
            fail(e.code);
        }
    }

    /** Whether the owner key of the domain is known: from the cache, else asked of the registry. */
    private boolean ownerKey() {
        long time = System.currentTimeMillis();
        if (!refetched) {
            owner = keys.get(domain, time);
            if (owner != null) {
                cachedOwner = true;
                return true;
            }
        }
        if (registry < 0) registry = host.connect(Ip4.REGISTRY, RegistryService.REGISTRY_PORT);
        var state = host.socket(registry).state();
        if (state.equals("connecting")) return false;
        if (!asked) {
            var query = new LinkedHashMap<String, Object>();
            query.put("op", "info");
            query.put("domain", domain);
            var line = (new String(Json.writeBytes(query), StandardCharsets.UTF_8) + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            if (host.send(registry, line) == 0) return false;
            asked = true;
        }
        for (var data = host.receive(registry, 4096); data != null; data = host.receive(registry, 4096)) {
            registryReply.writeBytes(data);
            if (registryReply.size() > 8192) {
                fail("untrusted");
                return false;
            }
            var bytes = registryReply.toByteArray();
            if (bytes[bytes.length - 1] == '\n') return ownerReply(bytes, time);
        }
        return false;
    }

    private boolean ownerReply(byte[] line, long time) {
        Object value;
        try {
            value = Json.parse(line, 8192);
        } catch (Json.JsonException | NumberFormatException e) {
            fail("untrusted");
            return false;
        }
        byte[] key = null;
        if (value instanceof Map<?, ?> reply && Boolean.TRUE.equals(reply.get("ok"))
                && reply.get("pub") instanceof String hex && hex.matches("[0-9a-fA-F]{64}")) {
            key = Crypto.fromHex(hex);
        }
        host.close(registry);
        registry = -1;
        if (key == null) {
            // Nobody owns the domain, so nobody can have signed a certificate for it.
            fail("untrusted");
            return false;
        }
        owner = key;
        cachedOwner = false;
        keys.put(domain, key, time);
        return true;
    }

    /** Whether the stream is protected. The handshake is started on a worker and then only watched. */
    private boolean secured() {
        var info = host.socket(stream);
        if (handshake == null) {
            if (info.state().equals("connecting")) return false;
            int sid = stream;
            var key = owner;
            handshake = CompletableFuture.runAsync(() -> host.secureClient(sid, url.host(), key), HANDSHAKES);
            return false;
        }
        if (!handshake.isDone()) return false;
        try {
            handshake.join();
        } catch (CompletionException e) {
            fail(e.getCause() instanceof NetException n ? n.code : "tls_failed");
            return false;
        }
        if ("open".equals(info.secure())) return true;
        if ("handshaking".equals(info.secure())) return false;
        String code = "tls_failed";
        try {
            host.receive(stream, 1);
        } catch (NetException e) {
            code = e.code;
        }
        // The domain may have changed hands since the key was cached.
        if (code.equals("untrusted") && cachedOwner && !refetched) {
            keys.forget(domain);
            refetched = true;
            owner = null;
            asked = false;
            registryReply.reset();
            host.close(stream);
            stream = -1;
            handshake = null;
            return false;
        }
        fail(code);
        return false;
    }

    /** Releases the sockets; safe to call more than once, also after the host stopped. */
    public void close() {
        for (int sid : new int[] { dns, registry, stream }) {
            if (sid < 0) continue;
            try {
                host.close(sid);
            } catch (NetException e) {
                // Already gone with the host.
            }
        }
        dns = registry = stream = -1;
    }

    private void fail(String code) {
        error = code;
        close();
    }

    private InterfaceInfo configured() {
        for (var info : host.interfaces()) {
            if (info.up() && info.address() != null) return info;
        }
        return null;
    }

    /** Whether the address is known. */
    private boolean resolve(long now) {
        if (name.matches("[0-9.]+")) {
            try {
                server = Ip4.parse(name);
                return true;
            } catch (IllegalArgumentException e) {
                fail("invalid");
                return false;
            }
        }
        var info = configured();
        if (info == null) {
            if (addressBy == 0) addressBy = now + ADDRESS_WAIT;
            if (now >= addressBy || host.interfaces().stream().noneMatch(InterfaceInfo::up)) fail("no_address");
            return false;
        }
        if (info.dns().isEmpty()) {
            fail("not_found");
            return false;
        }
        if (dns < 0) dns = host.datagramOpen(0).id();
        for (var datagram = host.datagramReceive(dns); datagram != null; datagram = host.datagramReceive(dns)) {
            if (answer(info, datagram)) return true;
            if (done()) return false;
        }
        var servers = referral == null ? info.dns() : referral.servers();
        if (now >= retryAt) {
            // Without service a router drops questions to a name server it has not freed, and says nothing.
            if (info.restricted() && attempts >= servers.size()) {
                fail("restricted");
                return false;
            }
            if (attempts >= RESOLVE_ATTEMPTS * servers.size()) {
                fail("timeout");
                return false;
            }
            queryId = random.nextInt(Integer.MAX_VALUE);
            var query = new LinkedHashMap<String, Object>();
            query.put("v", 1L);
            query.put("id", queryId);
            query.put("q", name);
            query.put("t", "A");
            query.put("rd", true);
            host.datagramSend(dns, servers.get(attempts % servers.size()), 53, Json.writeBytes(query));
            attempts++;
            retryAt = now + RESOLVE_RETRY;
        }
        return false;
    }

    private boolean answer(InterfaceInfo info, HostStack.Datagram datagram) {
        var servers = referral == null ? info.dns() : referral.servers();
        if (datagram.port() != 53 || !servers.contains(datagram.address())) return false;
        Object value;
        try {
            value = Json.parse(datagram.data(), 8192);
        } catch (Json.JsonException | NumberFormatException e) {
            return false;
        }
        if (!(value instanceof Map<?, ?> reply) || !Long.valueOf(queryId).equals(reply.get("id"))
                || !name.equals(reply.get("q"))) {
            return false;
        }
        if (!"ok".equals(reply.get("rc"))) {
            fail("nxdomain".equals(reply.get("rc")) ? "not_found" : "dns_failure");
            return false;
        }
        var records = new ArrayList<Map<?, ?>>();
        if (reply.get("an") instanceof List<?> list) {
            for (var entry : list) {
                if (entry instanceof Map<?, ?> record && records.size() < 32) records.add(record);
            }
        }
        var current = name;
        for (int hop = 0; hop <= MAX_CNAMES; hop++) {
            String alias = null;
            for (var record : records) {
                if (!current.equals(record.get("n"))) continue;
                if ("A".equals(record.get("t")) && record.get("a") instanceof String a) {
                    try {
                        server = Ip4.parse(a);
                        return true;
                    } catch (IllegalArgumentException e) {
                        fail("dns_failure");
                        return false;
                    }
                }
                if ("CNAME".equals(record.get("t")) && record.get("d") instanceof String d) alias = d;
            }
            if (alias == null) break;
            current = alias;
        }
        var next = current.equals(name)
                ? DnsNames.referral(reply, name, referral == null ? "" : referral.zone()) : null;
        if (next != null) {
            // The registry does not look up for others: the owner's name server is asked itself.
            referral = next;
            attempts = 0;
            retryAt = 0;
        } else if (!current.equals(name) && ++cnames <= MAX_CNAMES && current.matches("[a-z0-9_.-]{1,253}")) {
            name = current;
            referral = null;
            attempts = 0;
            retryAt = 0;
        } else {
            fail("not_found");
        }
        return false;
    }

    private void exchange() {
        var state = host.socket(stream).state();
        if (state.equals("connecting")) return;
        // A connection which failed says why to a sender; a reader only learns that it is closed.
        if (sent < request.length && (url.secure() || state.equals("established") || state.equals("closed"))) {
            sent += host.send(stream, java.util.Arrays.copyOfRange(request, sent, request.length));
        }
        while (!done()) {
            byte[] data;
            try {
                data = host.receive(stream, 4096);
            } catch (NetException e) {
                if (e.code.equals("closed") && headerEnd >= 0 && length < 0) finish();
                else fail(e.code);
                return;
            }
            if (data == null) return;
            received.writeBytes(data);
            parse();
        }
    }

    private void parse() {
        if (headerEnd < 0) {
            var text = received.toString(StandardCharsets.ISO_8859_1);
            int end = text.indexOf("\r\n\r\n");
            if (end < 0 || end > MAX_HEADER) {
                if (received.size() > MAX_HEADER) fail("too_large");
                return;
            }
            var lines = text.substring(0, end).split("\r\n");
            if (!lines[0].matches("HTTP/1\\.[0-9] [0-9]{3}.*")) {
                fail("invalid");
                return;
            }
            status = Integer.parseInt(lines[0].substring(9, 12));
            headers = new LinkedHashMap<>();
            cookies = new ArrayList<>();
            for (int i = 1; i < lines.length && i <= 100; i++) {
                int colon = lines[i].indexOf(':');
                if (colon <= 0) continue;
                var key = lines[i].substring(0, colon).toLowerCase(java.util.Locale.ROOT);
                var value = lines[i].substring(colon + 1).strip();
                if (key.equals("set-cookie")) {
                    if (cookies.size() < CookieJar.MAX_COOKIES) cookies.add(value);
                } else {
                    headers.putIfAbsent(key, value);
                }
            }
            if (headers.containsKey("transfer-encoding")) {
                fail("invalid");
                return;
            }
            var declared = headers.get("content-length");
            if (status == 204 || status == 304) {
                length = 0;
            } else if (declared != null) {
                if (!declared.matches("[0-9]{1,9}")) {
                    fail("invalid");
                    return;
                }
                length = Long.parseLong(declared);
                if (length > maxBody) {
                    fail("too_large");
                    return;
                }
            }
            headerEnd = end + 4;
        }
        long body = received.size() - headerEnd;
        if (body > maxBody) fail("too_large");
        else if (length >= 0 && body >= length) finish();
    }

    private void finish() {
        var all = received.toByteArray();
        int to = length >= 0 ? (int) Math.min(all.length, headerEnd + length) : all.length;
        response = new Response(status, headers, cookies, java.util.Arrays.copyOfRange(all, headerEnd, to));
        close();
    }
}
