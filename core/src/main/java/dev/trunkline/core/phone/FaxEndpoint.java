package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.fax.FaxInbox;
import dev.trunkline.core.fax.FaxResult;
import dev.trunkline.core.fax.ReceivedFax;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.registry.DnsNames;
import dev.trunkline.core.secure.Signed;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * FAX signalling and the page stream of one telephone (docs/protocols/phone.md). Deterministic: time,
 * randomness and the network come from a {@link FaxTransport}. Not thread safe: the owner serialises calls.
 *
 * <p>Signalling: {@code FAX} goes to the sender's exchange, which answers {@code REDIRECT} (with a signed
 * {@code id-token} if it has a certificate); the registered
 * device answers {@code OK {port}} or {@code ERROR}. Stream: one JSON line {@code {id, hash, title, pages}},
 * one line {@code {text}} per page, answered by {@code {ok, receipt?}} or {@code {ok:false, code}}.
 */
public final class FaxEndpoint {
    private static final int MAX_SENDING = 4;
    private static final int MAX_EXPECTED = 8;
    private static final int MAX_STREAMS = 2;
    private static final int MAX_REDIRECTS = 4;
    private static final int MAX_TARGETS = 16;
    private static final int SIGNAL_TICKS = 320;
    private static final int TRANSFER_TICKS = 1200;
    private static final int EXPECT_TICKS = 1200;
    private static final int RECEIPT_TICKS = 60;
    private static final int MAX_LINE = 64 * 1024;
    private static final int TABLE = 64;

    /** One request repeated until it is answered. */
    private static final class Request {
        final String call;
        final long seq;
        final Ip4 address;
        final int port;
        final byte[] data;
        long nextAt;
        int interval = PhoneEndpoint.RETRY_FIRST;
        final long deadline;

        Request(String call, long seq, Ip4 address, int port, byte[] data, long now, int life) {
            this.call = call;
            this.seq = seq;
            this.address = address;
            this.port = port;
            this.data = data;
            this.nextAt = now + PhoneEndpoint.RETRY_FIRST;
            this.deadline = now + life;
        }

        boolean answeredBy(Ip4 from, int fromPort, Map<?, ?> message) {
            return address.equals(from) && port == fromPort && call.equals(message.get("call"))
                    && Long.valueOf(seq).equals(message.get("seq"));
        }
    }

    /** A connection with its bytes to send and the line being read. */
    private static final class Wire {
        final FaxTransport.Stream stream;
        byte[] out = new byte[0];
        int sent;
        final ByteArrayOutputStream line = new ByteArrayOutputStream();
        final ArrayDeque<String> lines = new ArrayDeque<>();

        Wire(FaxTransport.Stream stream) {
            this.stream = stream;
        }

        void write(Map<?, ?> message) {
            var bytes = new ByteArrayOutputStream();
            bytes.write(out, sent, out.length - sent);
            bytes.writeBytes(Json.writeBytes(message));
            bytes.write('\n');
            out = bytes.toByteArray();
            sent = 0;
        }

        boolean flushed() {
            return sent == out.length;
        }

        /** Moves bytes both ways; throws {@link NetException} once the connection is gone and drained. */
        void pump() {
            while (!flushed()) {
                int taken = stream.send(out, sent);
                if (taken <= 0) break;
                sent += taken;
            }
            for (int i = 0; i < 64 && lines.size() <= FaxDocument.MAX_PAGES + 1; i++) {
                var data = stream.receive();
                if (data == null) return;
                for (byte b : data) {
                    if (b == '\n') {
                        lines.add(line.toString(StandardCharsets.UTF_8));
                        line.reset();
                        if (lines.size() > FaxDocument.MAX_PAGES + 2) throw new NetException("too_large", "too many lines");
                    } else {
                        if (line.size() >= MAX_LINE) throw new NetException("too_large", "line too long");
                        line.write(b);
                    }
                }
            }
        }
    }

    private static final class Sending {
        final String id;
        final String to;
        final FaxDocument document;
        final String hash;
        final long sentAt;
        final Consumer<FaxResult> done;
        final ArrayDeque<PhoneNames.Identity> targets = new ArrayDeque<>();
        final Set<String> tried = new HashSet<>();
        int redirects;
        long attempt;
        boolean viaOwn;
        String proof;
        Request request;
        PhoneResolver.Lookup lookup;
        Wire wire;
        long deadline;
        String lastError = "unreachable";
        boolean checking;

        Sending(String id, String to, FaxDocument document, long sentAt, Consumer<FaxResult> done) {
            this.id = id;
            this.to = to;
            this.document = document;
            this.hash = document.hash();
            this.sentAt = sentAt;
            this.done = done;
        }
    }

    /** A fax which was announced and accepted, and whose stream has not finished yet. */
    private record Expected(String id, String from, String to, String title, String hash, int pages, long sentAt,
            boolean verified, long expires) {
    }

    private static final class Receiving {
        final Wire wire;
        final long deadline;
        Map<?, ?> header;
        Expected expected;
        final List<String> pages = new ArrayList<>();
        Request receipt;
        long receiptBy;
        boolean answered;

        Receiving(Wire wire, long deadline) {
            this.wire = wire;
            this.deadline = deadline;
        }
    }

    private final FaxTransport transport;
    private final PhoneResolver resolver;
    private final CallerCheck callers;
    private final Map<String, Sending> sending = new LinkedHashMap<>();
    /** By sender address and id. */
    private final LinkedHashMap<String, Expected> expected = new LinkedHashMap<>();
    private final Set<String> checking = new HashSet<>();
    private final List<Receiving> receiving = new ArrayList<>();
    private final LinkedHashMap<Ip4, ArrayDeque<Long>> rates = new LinkedHashMap<>();
    private FaxInbox inbox;
    private boolean listening;

    public FaxEndpoint(FaxTransport transport) {
        this.transport = transport;
        this.resolver = new PhoneResolver(transport);
        this.callers = new CallerCheck(transport);
    }

    /** Starts (or with null stops) taking faxes. Returns false if the fax port cannot be had. */
    public boolean receiveInto(FaxInbox next) {
        inbox = next;
        if (next != null && !listening) listening = transport.listen();
        return next == null || listening;
    }

    public boolean sending(String id) {
        return sending.containsKey(id);
    }

    /** Sends a fax; {@code done} is called once. Failures known at once throw instead. */
    public void send(String id, String target, FaxDocument document, long sentAt, Consumer<FaxResult> done) {
        var identity = PhoneNames.parse(target);
        if (identity == null) throw new NetException("invalid", "send to number, number@domain or ip:10.0.1.7");
        if (id == null || !id.matches("[0-9a-f-]{8,36}")) throw new NetException("invalid", "bad fax id");
        if (document == null || !document.valid()) throw new NetException("invalid", "not a document that can be sent");
        if (transport.localAddress() == null) throw new NetException("no_address", "no network address");
        if (sending.containsKey(id)) throw new NetException("in_use", "that fax is being sent");
        if (sending.size() >= MAX_SENDING) throw new NetException("limit", "too many faxes are being sent");
        var config = transport.config();
        String to = identity.toString();
        PhoneNames.Identity direct = null;
        String spec = null;
        boolean own = false;
        if (identity.address() != null) {
            direct = identity;
        } else {
            if (identity.domain() == null && config != null && config.domain() != null) to = to + "@" + config.domain();
            if (config != null && config.hasExchange()) {
                spec = config.exchange() != null ? config.exchange() : config.domain();
                own = true;
            } else if (identity.domain() != null) {
                spec = identity.domain();
            } else {
                throw new NetException("invalid", "no exchange is configured: send to number@domain or ip:address");
            }
        }
        var fax = new Sending(id, to, document, sentAt, done);
        fax.deadline = transport.now() + TRANSFER_TICKS;
        sending.put(id, fax);
        if (direct != null) ask(fax, direct.address(), direct.port(), false);
        else locate(fax, spec, own);
    }

    private void locate(Sending fax, String spec, boolean own) {
        var direct = PhoneNames.endpoint(spec);
        if (direct != null) {
            ask(fax, direct.address(), direct.port(), own);
            return;
        }
        var found = resolver.find(spec, (identity, error) -> {
            if (sending.get(fax.id) != fax) return;
            fax.lookup = null;
            if (identity != null) {
                ask(fax, identity.address(), identity.port(), own);
            } else {
                fax.lastError = error;
                next(fax);
            }
        });
        if (sending.get(fax.id) == fax && fax.request == null && fax.wire == null) fax.lookup = found;
    }

    private String identity() {
        var config = transport.config();
        if (config != null) return config.identity();
        var address = transport.localAddress();
        return address == null ? "unknown" : "ip:" + address;
    }

    private void ask(Sending fax, Ip4 address, int port, boolean own) {
        fax.viaOwn = own;
        long seq = ++fax.attempt;
        var data = PhoneWire.encode("FAX", fax.id, seq, "id", fax.id, "from", identity(), "to", fax.to,
                "pages", (long) fax.document.pages().size(), "hash", fax.hash, "title", fax.document.title(),
                "sentAt", fax.sentAt, "id-token", own ? null : fax.proof);
        if (data.length > PhoneWire.MAX_BYTES) {
            finish(fax, "too_large", null);
            return;
        }
        fax.request = new Request(fax.id, seq, address, port, data, transport.now(), SIGNAL_TICKS);
        var error = transport.send(address, port, data);
        if ("no_route".equals(error) || "no_address".equals(error) || "link_down".equals(error)) {
            fax.lastError = error;
            fax.request = null;
            next(fax);
        }
    }

    /** Tries the next place the exchange named, or gives up with the last reason. */
    private void next(Sending fax) {
        while (true) {
            var target = fax.targets.poll();
            if (target == null) {
                finish(fax, fax.lastError, null);
                return;
            }
            if (!fax.tried.add(target.toString())) continue;
            if (target.address() != null) ask(fax, target.address(), target.port(), false);
            else if (target.domain() != null) locate(fax, target.domain(), false);
            else continue;
            return;
        }
    }

    /** {@code token}: the receipt which was checked and holds, or null. */
    private void finish(Sending fax, String error, String token) {
        if (!sending.remove(fax.id, fax)) return;
        if (fax.lookup != null) resolver.cancel(fax.lookup);
        if (fax.wire != null) fax.wire.stream.close();
        fax.done.accept(new FaxResult(fax.id, fax.to, error, token != null, token));
    }

    // ---- signalling ----

    /**
     * A signalling datagram which arrived at the telephone's port. True if it was about faxes (the telephone
     * then has nothing more to do with it).
     */
    public boolean receive(Ip4 from, int port, byte[] data) {
        Object value;
        try {
            value = Json.parse(data, PhoneWire.MAX_BYTES);
        } catch (Json.JsonException | NumberFormatException e) {
            return false;
        }
        if (!(value instanceof Map<?, ?> message) || !Long.valueOf(1).equals(message.get("v"))) return false;
        var method = message.get("m");
        if ("FAX".equals(method)) {
            offered(from, port, message);
            return true;
        }
        return response(from, port, message);
    }

    /** Replies of the registry and name servers to {@link FaxTransport#sendDns}. */
    public void receiveDns(Ip4 from, int port, byte[] data) {
        resolver.receive(from, port, data);
        callers.receive(from, port, data);
    }

    private boolean response(Ip4 from, int port, Map<?, ?> message) {
        for (var incoming : receiving) {
            if (incoming.receipt != null && incoming.receipt.answeredBy(from, port, message)) {
                if ("TRYING".equals(message.get("m"))) return true;
                var token = message.get("receipt");
                answer(incoming, "OK".equals(message.get("m")) && token instanceof String text
                        && text.length() <= Signed.MAX_TOKEN ? text : null);
                return true;
            }
        }
        for (var fax : sending.values()) {
            if (fax.request == null || !fax.request.answeredBy(from, port, message)) continue;
            answered(fax, from, message);
            return true;
        }
        return false;
    }

    private void answered(Sending fax, Ip4 from, Map<?, ?> message) {
        var method = message.get("m");
        if ("TRYING".equals(method)) return;
        fax.request = null;
        if ("OK".equals(method)) {
            if (!(message.get("port") instanceof Long port) || port < 1 || port > 65535) {
                fax.lastError = "invalid";
                next(fax);
                return;
            }
            stream(fax, from, port.intValue());
        } else if ("REDIRECT".equals(method)) {
            var targets = new ArrayList<PhoneNames.Identity>();
            if (message.get("targets") instanceof List<?> list) {
                for (var element : list) {
                    var target = element instanceof String text ? PhoneNames.parse(text) : null;
                    if (target != null && targets.size() < PhoneWire.MAX_TARGETS) targets.add(target);
                }
            }
            // Only our own exchange can speak for us.
            if (fax.viaOwn) {
                if (message.get("id-token") instanceof String token && token.length() <= Signed.MAX_TOKEN) {
                    fax.proof = token;
                }
            }
            if (++fax.redirects > MAX_REDIRECTS || targets.isEmpty()) {
                fax.lastError = targets.isEmpty() ? "no_answer" : "loop";
                next(fax);
                return;
            }
            var config = transport.config();
            for (int i = targets.size() - 1; i >= 0; i--) {
                var target = targets.get(i);
                if (target.address() == null && target.domain() == null) {
                    // A bare number belongs to the exchange that named it.
                    if (config == null || config.domain() == null) continue;
                    target = new PhoneNames.Identity(target.number(), config.domain(), null, 0);
                }
                if (fax.targets.size() < MAX_TARGETS) fax.targets.addFirst(target);
            }
            next(fax);
        } else {
            var code = message.get("code");
            fax.lastError = code instanceof String text && text.matches("[a-z_]{1,32}") ? text
                    : "BUSY".equals(method) ? "busy" : "refused";
            next(fax);
        }
    }

    private void offered(Ip4 from, int port, Map<?, ?> message) {
        var call = message.get("call") instanceof String s && s.matches("[0-9a-f-]{8,36}") ? s : null;
        if (call == null || !(message.get("seq") instanceof Long seq) || seq < 0 || seq > Integer.MAX_VALUE) return;
        var id = message.get("id");
        var sender = message.get("from");
        var to = message.get("to");
        if (!call.equals(id) || !(sender instanceof String claim) || claim.length() > 128
                || PhoneNames.parse(claim) == null || !(to instanceof String recipient) || recipient.length() > 128
                || PhoneNames.parse(recipient) == null
                || !(message.get("pages") instanceof Long pages) || pages < 1 || pages > FaxDocument.MAX_PAGES
                || !(message.get("hash") instanceof String hash) || !hash.matches("[0-9a-f]{64}")
                || !(message.get("title") instanceof String title) || title.length() > FaxDocument.MAX_TITLE
                || !title.equals(FaxDocument.cleanTitle(title))) {
            refuse(from, port, call, seq, "invalid");
            return;
        }
        if (inbox == null || !listening) {
            refuse(from, port, call, seq, "no_fax");
            return;
        }
        var key = from + " " + call;
        var known = expected.get(key);
        if (known != null && known.hash.equals(hash)) {
            accept(from, port, call, seq);
            return;
        }
        if (checking.contains(key)) return;
        var held = inbox.stored(claim, call);
        if (held != null) {
            // An id names one document: another under it would be receipted without ever being kept.
            if (!held.equals(hash)) {
                refuse(from, port, call, seq, "invalid");
                return;
            }
            // Stored already; our answer on the stream was lost. Sending the pages again changes nothing.
            expect(key, new Expected(call, claim, recipient, title, hash, pages.intValue(), 0, false,
                    transport.now() + EXPECT_TICKS));
            accept(from, port, call, seq);
            return;
        }
        if (!allowed(from)) {
            refuse(from, port, call, seq, "busy");
            return;
        }
        long sentAt = message.get("sentAt") instanceof Long at && at > 0 ? at : 0;
        var config = transport.config();
        var token = message.get("id-token") instanceof String s && s.length() <= Signed.MAX_TOKEN ? s : null;
        Consumer<Boolean> decide = verified -> {
            checking.remove(key);
            var refusal = inbox == null ? "no_fax" : expected.size() >= MAX_EXPECTED ? "busy"
                    : inbox.admit(claim, verified);
            if (refusal != null) {
                refuse(from, port, call, seq, refusal);
                return;
            }
            expect(key, new Expected(call, claim, recipient, title, hash, pages.intValue(), sentAt, verified,
                    transport.now() + EXPECT_TICKS));
            accept(from, port, call, seq);
        };
        // Signed for somebody else proves nothing here.
        if (token == null || config == null || !recipient.equals(config.identity())
                || checking.size() >= CallerCheck.MAX_PENDING || callers.full()) {
            decide.accept(false);
            return;
        }
        checking.add(key);
        transport.send(from, port, PhoneWire.encode("TRYING", call, seq, "re", "FAX"));
        var address = from.toString();
        callers.check(token, "fax", claim, signed -> call.equals(signed.get("id")) && claim.equals(signed.get("from"))
                && recipient.equals(signed.get("to")) && hash.equals(signed.get("hash"))
                && (signed.get("ip") == null || address.equals(signed.get("ip"))), decide);
    }

    private void expect(String key, Expected fax) {
        if (expected.size() >= MAX_EXPECTED && !expected.containsKey(key)) {
            expected.remove(expected.keySet().iterator().next());
        }
        expected.put(key, fax);
    }

    private void accept(Ip4 from, int port, String call, long seq) {
        // Behind a home router the sender needs a way in, to a port which may not be ours.
        int open = transport.expose(from, FaxTransport.PORT, EXPECT_TICKS);
        transport.send(from, port, PhoneWire.encode("OK", call, seq, "re", "FAX", "port", (long) open));
    }

    private void refuse(Ip4 from, int port, String call, long seq, String code) {
        transport.send(from, port, PhoneWire.encode("ERROR", call, seq, "re", "FAX", "code", code));
    }

    /** At most {@link FaxTransport#receivePerMinute} new faxes a minute from one address. */
    private boolean allowed(Ip4 from) {
        long now = transport.now();
        var times = rates.get(from);
        if (times == null) {
            if (rates.size() >= TABLE) rates.remove(rates.keySet().iterator().next());
            rates.put(from, times = new ArrayDeque<>());
        }
        while (!times.isEmpty() && now - times.peek() >= 1200) times.poll();
        if (times.size() >= transport.receivePerMinute()) return false;
        times.add(now);
        return true;
    }

    // ---- the stream ----

    private void stream(Sending fax, Ip4 address, int port) {
        try {
            fax.wire = new Wire(transport.connect(address, port));
        } catch (NetException e) {
            fax.lastError = e.code;
            next(fax);
            return;
        }
        fax.deadline = transport.now() + TRANSFER_TICKS;
        fax.wire.write(Map.of("id", fax.id, "hash", fax.hash, "title", fax.document.title(),
                "pages", (long) fax.document.pages().size()));
        for (var page : fax.document.pages()) fax.wire.write(Map.of("text", page));
    }

    private static Map<?, ?> object(String line) {
        try {
            return Json.parse(line.getBytes(StandardCharsets.UTF_8), MAX_LINE) instanceof Map<?, ?> map ? map : Map.of();
        } catch (Json.JsonException | NumberFormatException e) {
            return Map.of();
        }
    }

    private void pumpSending(Sending fax) {
        NetException broken = null;
        try {
            fax.wire.pump();
        } catch (NetException e) {
            broken = e;
        }
        if (fax.checking) return;
        var line = fax.wire.lines.poll();
        if (line == null) {
            if (broken != null) finish(fax, "lost", null);
            return;
        }
        var reply = object(line);
        if (!Boolean.TRUE.equals(reply.get("ok"))) {
            var code = reply.get("code");
            finish(fax, code instanceof String text && text.matches("[a-z_]{1,32}") ? text : "refused", null);
            return;
        }
        var identity = PhoneNames.parse(fax.to);
        if (!(reply.get("receipt") instanceof String token) || token.length() > Signed.MAX_TOKEN
                || identity == null || identity.domain() == null || callers.full()) {
            finish(fax, null, null);
            return;
        }
        fax.checking = true;
        var from = identity();
        callers.check(token, "fax-receipt", fax.to, signed -> fax.id.equals(signed.get("id"))
                && from.equals(signed.get("from")) && fax.to.equals(signed.get("to"))
                && fax.hash.equals(signed.get("hash")), verified -> finish(fax, null, verified ? token : null));
    }

    private void pumpReceiving(Receiving incoming) {
        NetException broken = null;
        try {
            incoming.wire.pump();
        } catch (NetException e) {
            broken = e;
        }
        if (incoming.answered) {
            if (incoming.wire.flushed() || broken != null) drop(incoming);
            return;
        }
        if (incoming.receipt != null || incoming.receiptBy > 0) return;
        String line;
        while ((line = incoming.wire.lines.poll()) != null) {
            if (!take(incoming, object(line))) return;
        }
        if (broken != null) drop(incoming);
    }

    /** One line from the sender; false once there is nothing more to read. */
    private boolean take(Receiving incoming, Map<?, ?> line) {
        if (incoming.expected == null) {
            var key = incoming.wire.stream.peer() + " " + line.get("id");
            var fax = expected.get(key);
            if (fax == null || !fax.hash.equals(line.get("hash"))) {
                drop(incoming);
                return false;
            }
            incoming.expected = fax;
            return true;
        }
        var fax = incoming.expected;
        if (!(line.get("text") instanceof String text) || !FaxDocument.isPage(text)) {
            fail(incoming, "damaged");
            return false;
        }
        incoming.pages.add(text);
        if (incoming.pages.size() < fax.pages) return true;
        var document = new FaxDocument(fax.title, incoming.pages);
        if (!document.valid() || !document.hash().equals(fax.hash)) {
            fail(incoming, "damaged");
            return false;
        }
        var peer = incoming.wire.stream.peer();
        expected.remove(peer + " " + fax.id);
        // The pages are here. The way in closes unless the same sender has another fax coming.
        if (expected.keySet().stream().noneMatch(key -> key.startsWith(peer + " "))) {
            transport.unexpose(peer, FaxTransport.PORT);
        }
        if (inbox == null) {
            fail(incoming, "no_fax");
            return false;
        }
        var held = inbox.stored(fax.from, fax.id);
        if (held != null ? !held.equals(fax.hash) : !inbox.store(new ReceivedFax(fax.id, fax.from, fax.to, document,
                fax.sentAt, transport.epochMillis(), fax.verified))) {
            fail(incoming, held != null ? "invalid" : "full");
            return false;
        }
        askReceipt(incoming, fax);
        return false;
    }

    private void askReceipt(Receiving incoming, Expected fax) {
        var config = transport.config();
        if (config == null || !config.hasExchange() || !transport.registered()) {
            answer(incoming, null);
            return;
        }
        incoming.receiptBy = transport.now() + RECEIPT_TICKS;
        var spec = config.exchange() != null ? config.exchange() : config.domain();
        Consumer<PhoneNames.Identity> ask = exchange -> {
            if (incoming.answered) return;
            var data = PhoneWire.encode("RECEIPT", fax.id, 1, "id", fax.id, "from", fax.from, "to", fax.to,
                    "hash", fax.hash, "at", transport.epochMillis());
            incoming.receipt = new Request(fax.id, 1, exchange.address(), exchange.port(), data, transport.now(),
                    RECEIPT_TICKS);
            transport.send(exchange.address(), exchange.port(), data);
        };
        var direct = PhoneNames.endpoint(spec);
        if (direct != null) {
            ask.accept(direct);
        } else if (DnsNames.isHostName(spec)) {
            resolver.find(spec, (identity, error) -> {
                if (identity != null) ask.accept(identity);
                else answer(incoming, null);
            });
        } else {
            answer(incoming, null);
        }
    }

    private void answer(Receiving incoming, String receipt) {
        if (incoming.answered) return;
        incoming.answered = true;
        incoming.receipt = null;
        var reply = new LinkedHashMap<String, Object>();
        reply.put("ok", true);
        if (receipt != null) reply.put("receipt", receipt);
        incoming.wire.write(reply);
    }

    private void fail(Receiving incoming, String code) {
        incoming.answered = true;
        incoming.wire.write(Map.of("ok", false, "code", code));
    }

    private void drop(Receiving incoming) {
        if (receiving.remove(incoming)) incoming.wire.stream.close();
    }

    // ---- time ----

    public void tick() {
        resolver.tick();
        callers.tick();
        // An idle telephone does nothing more. A stream is only awaited after a fax was accepted, which puts it
        // into {@code expected} before the answer leaves.
        if (sending.isEmpty() && expected.isEmpty() && receiving.isEmpty()) return;
        long now = transport.now();
        for (var fax : new ArrayList<>(sending.values())) {
            if (sending.get(fax.id) != fax) continue;
            if (fax.wire != null) {
                if (now >= fax.deadline) finish(fax, "timeout", null);
                else pumpSending(fax);
            } else if (fax.request != null) {
                var request = fax.request;
                if (now >= request.deadline) {
                    fax.request = null;
                    fax.lastError = "timeout";
                    next(fax);
                } else {
                    repeat(request, now);
                }
            } else if (now >= fax.deadline) {
                finish(fax, "timeout", null);
            }
        }
        expected.values().removeIf(fax -> now >= fax.expires);
        if (listening) {
            var stream = transport.accept();
            if (stream != null) {
                if (receiving.size() >= MAX_STREAMS) stream.close();
                else receiving.add(new Receiving(new Wire(stream), now + TRANSFER_TICKS));
            }
        }
        for (var incoming : new ArrayList<>(receiving)) {
            if (incoming.receipt != null && !incoming.answered) repeat(incoming.receipt, now);
            if (!incoming.answered && incoming.receiptBy > 0 && now >= incoming.receiptBy) answer(incoming, null);
            if (now >= incoming.deadline) drop(incoming);
            else pumpReceiving(incoming);
        }
    }

    private void repeat(Request request, long now) {
        if (now < request.nextAt) return;
        request.interval = Math.min(PhoneEndpoint.RETRY_MAX, request.interval * 2);
        request.nextAt = now + request.interval;
        transport.send(request.address, request.port, request.data);
    }

    /** The telephone is going away: whatever is being sent has failed. */
    public void shutdown() {
        for (var fax : new ArrayList<>(sending.values())) finish(fax, "offline", null);
        for (var incoming : new ArrayList<>(receiving)) drop(incoming);
        expected.clear();
        checking.clear();
        callers.clear();
        resolver.clear();
        inbox = null;
    }
}
