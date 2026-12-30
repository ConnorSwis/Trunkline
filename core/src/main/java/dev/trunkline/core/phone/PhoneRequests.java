package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BiFunction;

/**
 * The outgoing requests of one phone which are not calls (MESSAGE and SIGNUP): find the exchange, send,
 * repeat until a final answer, give up after 16 s. Driven by its {@link PhoneEndpoint}.
 */
final class PhoneRequests {
    static final int MAX_PENDING = 16;

    private static final class Pending {
        final String id;
        final boolean signup;
        /** Encodes the request; the sequence number is always 1. */
        byte[] data;
        PhoneResolver.Lookup lookup;
        Ip4 address;
        int port;
        long nextAt;
        int interval = PhoneEndpoint.RETRY_FIRST;
        long deadline;

        Pending(String id, boolean signup, byte[] data) {
            this.id = id;
            this.signup = signup;
            this.data = data;
        }
    }

    private final PhoneTransport transport;
    private final PhoneResolver resolver;
    private final LinkedHashMap<String, Pending> pending = new LinkedHashMap<>();

    PhoneRequests(PhoneTransport transport, PhoneResolver resolver) {
        this.transport = transport;
        this.resolver = resolver;
    }

    boolean full() {
        return pending.size() >= MAX_PENDING;
    }

    boolean contains(String id) {
        return pending.containsKey(id);
    }

    /** Sends to {@code to} if it has an address, otherwise to the exchange of the name {@code spec}. */
    void start(String id, boolean signup, byte[] data, PhoneNames.Identity to, String spec) {
        var request = new Pending(id, signup, data);
        request.deadline = transport.now() + PhoneEndpoint.RETRY_TOTAL;
        pending.put(id, request);
        if (to != null) {
            send(request, to.address(), to.port());
            return;
        }
        var found = resolver.find(spec, (identity, error) -> {
            if (pending.get(id) != request) return;
            request.lookup = null;
            if (identity != null) send(request, identity.address(), identity.port());
            else finish(PhoneReply.failed(id, error));
        });
        if (pending.get(id) == request && request.address == null) request.lookup = found;
    }

    private void send(Pending request, Ip4 address, int port) {
        request.address = address;
        request.port = port;
        request.nextAt = transport.now() + request.interval;
        var error = transport.send(address, port, request.data);
        if ("no_route".equals(error) || "no_address".equals(error) || "link_down".equals(error)) {
            finish(PhoneReply.failed(request.id, error));
        }
    }

    private void finish(PhoneReply reply) {
        var request = pending.remove(reply.id());
        if (request == null) return;
        if (request.lookup != null) resolver.cancel(request.lookup);
        transport.reply(reply);
    }

    /** True if the response belongs to one of these requests. */
    boolean response(Ip4 from, int port, PhoneWire.Message message) {
        var request = pending.get(message.call());
        if (request == null) return false;
        if (!from.equals(request.address) || port != request.port || message.seq() != 1) return true;
        switch (message.method()) {
            case "OK" -> {
                if (request.signup) {
                    var number = message.text("number", PhoneNames.MAX_NUMBER);
                    var account = message.text("account", PhoneNames.MAX_NUMBER);
                    var domain = message.text("domain", 253);
                    if (domain != null && domain.isEmpty()) domain = null;
                    if (!PhoneNames.isNumber(number) || !PhoneNames.isNumber(account)
                            || domain != null && !dev.trunkline.core.registry.DnsNames.isHostName(domain)) {
                        finish(PhoneReply.failed(request.id, "invalid"));
                    } else {
                        finish(new PhoneReply(request.id, "registered", number, account, domain, null));
                    }
                } else {
                    var state = "stored".equals(message.text("state", 16)) ? "stored" : "delivered";
                    finish(new PhoneReply(request.id, state, null, null, null, null));
                }
            }
            case "ERROR", "BUSY", "DECLINE" -> {
                var code = message.text("code", 32);
                finish(PhoneReply.failed(request.id, code != null && code.matches("[a-z_]+") ? code : "error"));
            }
            default -> {
                // TRYING: keep waiting.
            }
        }
        return true;
    }

    void tick() {
        long now = transport.now();
        if (pending.isEmpty()) return;
        for (var request : new ArrayList<>(pending.values())) {
            if (now >= request.deadline) {
                finish(PhoneReply.failed(request.id, "timeout"));
            } else if (request.address != null && now >= request.nextAt) {
                request.interval = Math.min(PhoneEndpoint.RETRY_MAX, request.interval * 2);
                request.nextAt = now + request.interval;
                transport.send(request.address, request.port, request.data);
            }
        }
    }

    /** The phone is going away: everything still open has failed. */
    void shutdown() {
        for (var id : List.copyOf(pending.keySet())) finish(PhoneReply.failed(id, "offline"));
    }
}
