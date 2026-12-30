package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.registry.DnsNames;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Finds the exchange of a domain: SRV {@code _phone._datagram.<domain>}, else the A record of the name on port
 * 5060. Follows referrals (with glue) and CNAMEs. A reply is accepted only from the queried server with a
 * matching id and question.
 */
final class PhoneResolver {
    private static final int RETRY_TICKS = 30;
    private static final int ATTEMPTS = 4;
    private static final int MAX_DEPTH = 8;
    private static final String SERVICE = "_phone._datagram.";

    static final class Lookup {
        private final String domain;
        /** Called with the address, or with null and an error code. */
        private final BiConsumer<PhoneNames.Identity, String> done;
        private String name;
        private String type = "SRV";
        private int port = PhoneNames.PORT;
        private List<Ip4> servers;
        private Ip4 asked;
        private long id;
        private int attempts;
        private int depth;
        private long retryAt;

        private Lookup(String domain, BiConsumer<PhoneNames.Identity, String> done) {
            this.domain = domain;
            this.done = done;
        }
    }

    private final PhoneTransport transport;
    private final List<Lookup> lookups = new ArrayList<>();

    PhoneResolver(PhoneTransport transport) {
        this.transport = transport;
    }

    Lookup find(String domain, BiConsumer<PhoneNames.Identity, String> done) {
        var lookup = new Lookup(domain, done);
        lookup.name = SERVICE + domain;
        // Bounded by the callers, each of which has at most one: registration, the call and every pending request.
        // None may be dropped, as its owner waits for the callback.
        lookups.add(lookup);
        if (!DnsNames.isRecordName(lookup.name)) finish(lookup, null, "invalid");
        else restart(lookup, servers());
        return lookup;
    }

    void cancel(Lookup lookup) {
        lookups.remove(lookup);
    }

    void clear() {
        lookups.clear();
    }

    private List<Ip4> servers() {
        var configured = transport.dnsServers();
        return configured.isEmpty() ? List.of(Ip4.REGISTRY) : configured;
    }

    private void restart(Lookup lookup, List<Ip4> servers) {
        lookup.servers = servers;
        lookup.attempts = 0;
        lookup.id = 1 + (transport.random().nextInt() >>> 1);
        send(lookup);
    }

    private void send(Lookup lookup) {
        lookup.asked = lookup.servers.get(lookup.attempts % lookup.servers.size());
        lookup.attempts++;
        lookup.retryAt = transport.now() + RETRY_TICKS;
        transport.sendDns(lookup.asked, Json.writeBytes(Map.of("v", 1L, "id", lookup.id, "q", lookup.name,
                "t", lookup.type, "rd", true)));
    }

    private void finish(Lookup lookup, Ip4 address, String error) {
        if (!lookups.remove(lookup)) return;
        lookup.done.accept(address == null ? null : new PhoneNames.Identity(null, null, address, lookup.port), error);
    }

    void tick() {
        if (lookups.isEmpty()) return;
        for (var lookup : new ArrayList<>(lookups)) {
            if (transport.now() < lookup.retryAt) continue;
            if (lookup.attempts >= ATTEMPTS) finish(lookup, null, "timeout");
            else send(lookup);
        }
    }

    void receive(Ip4 from, int port, byte[] data) {
        if (port != 53) return;
        Object value;
        try {
            value = Json.parse(data, PhoneWire.MAX_BYTES);
        } catch (Json.JsonException | NumberFormatException e) {
            return;
        }
        if (!(value instanceof Map<?, ?> reply)) return;
        for (var lookup : new ArrayList<>(lookups)) {
            if (from.equals(lookup.asked) && Long.valueOf(lookup.id).equals(reply.get("id"))
                    && lookup.name.equals(reply.get("q")) && lookup.type.equals(reply.get("t"))) {
                answer(lookup, reply);
                return;
            }
        }
    }

    private static List<Map<?, ?>> records(Object list) {
        var out = new ArrayList<Map<?, ?>>();
        if (list instanceof List<?> entries) {
            for (var entry : entries) {
                if (entry instanceof Map<?, ?> record && out.size() < 64) out.add(record);
            }
        }
        return out;
    }

    private static Ip4 addressOf(List<Map<?, ?>> records, Object name) {
        for (var record : records) {
            if ("A".equals(record.get("t")) && record.get("n") != null && record.get("n").equals(name)
                    && record.get("a") instanceof String a) {
                var parsed = PhoneNames.endpoint(a);
                if (parsed != null) return parsed.address();
            }
        }
        return null;
    }

    private void answer(Lookup lookup, Map<?, ?> reply) {
        var answers = records(reply.get("an"));
        var authority = records(reply.get("ns"));
        var additional = records(reply.get("ar"));
        boolean ok = "ok".equals(reply.get("rc"));
        if (!ok && !"nxdomain".equals(reply.get("rc"))) {
            finish(lookup, null, "unreachable");
            return;
        }
        if (ok) {
            Map<?, ?> best = null;
            for (var record : answers) {
                if (!lookup.type.equals(record.get("t")) || !lookup.name.equals(record.get("n"))) continue;
                if (lookup.type.equals("A")) {
                    var address = addressOf(answers, lookup.name);
                    if (address != null) finish(lookup, address, null);
                    else finish(lookup, null, "not_found");
                    return;
                }
                if (record.get("d") instanceof String && record.get("p") instanceof Long p
                        && record.get("w") instanceof Long w && record.get("port") instanceof Long srvPort
                        && srvPort >= 1 && srvPort <= 65535
                        && (best == null || p < (Long) best.get("p")
                                || p.equals(best.get("p")) && w > (Long) best.get("w"))) {
                    best = record;
                }
            }
            if (best != null) {
                var target = (String) best.get("d");
                lookup.port = Math.toIntExact((Long) best.get("port"));
                var address = addressOf(additional, target);
                if (address == null) address = addressOf(answers, target);
                if (address != null) finish(lookup, address, null);
                else follow(lookup, target, "A", servers());
                return;
            }
            for (var record : answers) {
                if ("CNAME".equals(record.get("t")) && lookup.name.equals(record.get("n"))
                        && record.get("d") instanceof String target) {
                    follow(lookup, target, lookup.type, servers());
                    return;
                }
            }
            var referred = new ArrayList<Ip4>();
            for (var record : authority) {
                if (!"NS".equals(record.get("t"))) continue;
                var address = addressOf(additional, record.get("d"));
                if (address != null) referred.add(address);
            }
            if (!referred.isEmpty()) {
                follow(lookup, lookup.name, lookup.type, referred);
                return;
            }
        }
        // No SRV record: the name itself on the standard port.
        if (lookup.type.equals("SRV") && lookup.name.equals(SERVICE + lookup.domain)) {
            follow(lookup, lookup.domain, "A", servers());
        } else {
            finish(lookup, null, "not_found");
        }
    }

    private void follow(Lookup lookup, String name, String type, List<Ip4> servers) {
        if (++lookup.depth > MAX_DEPTH || !DnsNames.isRecordName(name)) {
            finish(lookup, null, "not_found");
            return;
        }
        lookup.name = name;
        lookup.type = type;
        restart(lookup, servers);
    }
}
